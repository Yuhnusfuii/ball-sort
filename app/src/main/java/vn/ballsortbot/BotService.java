package vn.ballsortbot;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.Toast;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

public final class BotService extends AccessibilityService {
    private static final long FRAME_DELAY_MS = 160;
    private static final long VERIFY_TIMEOUT_MS = 4500;
    private static final long COMPLETION_TIMEOUT_MS = 8000;
    private static final long STROKE_DURATION_MS = 22;
    private static final long INTER_TAP_DELAY_MS = 30;
    private static final int MIN_MOVE_DELAY_MS = 100;
    private static final int DEFAULT_MOVE_DELAY_MS = 120;
    private static final int MAX_MOVE_DELAY_MS = 260;
    private static final int COMPLETION_DELAY_MS = 240;
    private static final int BURST_LIMIT = 10;
    /**
     * Pacing for the white-outlined game, which ignores taps that arrive while
     * a ball is still flying: wait for each tap and each move to settle.
     */
    private static final long SLOW_STROKE_DURATION_MS = 45;
    private static final long SLOW_INTER_TAP_DELAY_MS = 150;
    private static final int SLOW_MIN_MOVE_DELAY_MS = 300;
    private static final int SLOW_DEFAULT_MOVE_DELAY_MS = 380;
    private static final int SLOW_MAX_MOVE_DELAY_MS = 800;
    private static final int SLOW_COMPLETION_DELAY_MS = 500;
    private static final int SLOW_BURST_LIMIT = 4;
    /** Consecutive problems the bot recovers from by reading the board again before giving up. */
    private static final int MAX_RECOVERIES = 12;
    private static final long RESYNC_TIMEOUT_MS = 12000;
    private static final long START_TIMEOUT_MS = 8000;
    private static final long OVERLAY_RELEASE_MS = 120;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService captureExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService solverExecutor = Executors.newSingleThreadExecutor();
    private volatile Future<?> activeSolve;
    /**
     * Plans computed ahead, while the taps of a burst are still running, for
     * each color a '?' ball about to be uncovered could turn out to be.
     */
    private final ExecutorService speculationExecutor = Executors.newSingleThreadExecutor();
    private final Map<String, List<Solver.Move>> speculated = new ConcurrentHashMap<>();
    private volatile Future<?> speculation;
    private volatile String speculating;
    private WindowManager windows;
    private Button button;
    private Run active;
    /** Colors uncovered under '?' balls, kept across runs of the same level. */
    private HiddenMemory memory;
    private WindowManager.LayoutParams overlayParams;
    private SharedPreferences settings;
    private final SharedPreferences.OnSharedPreferenceChangeListener settingsListener = (preferences, key) -> {
        if (BotSettings.SHOW_OVERLAY.equals(key)) syncOverlay();
    };

    private static final class Run {
        final String target;
        BoardVision.Layout layout;
        int screenWidth;
        int screenHeight;
        Boolean group;
        final long started = SystemClock.uptimeMillis();
        int moves;
        int moveDelayMs = DEFAULT_MOVE_DELAY_MS;
        /** The game reacts slowly to taps (white-outlined tubes): use the slow pacing. */
        boolean slow;
        int burstRetries;
        Solver.Move lastMove;
        String lastCapture = "Chưa đọc màn hình.";
        int[][] lastReadBoard;
        /** Rules for the board with remembered '?' colors filled in. */
        Solver.Rules rules;
        HiddenMemory memory;
        /** The raw board when this run started and how many balls at the bottom of each tube are untouched. */
        int[][] runStart;
        int[] original;

        long strokeMs() { return slow ? SLOW_STROKE_DURATION_MS : STROKE_DURATION_MS; }
        long interTapMs() { return slow ? SLOW_INTER_TAP_DELAY_MS : INTER_TAP_DELAY_MS; }
        int minDelayMs() { return slow ? SLOW_MIN_MOVE_DELAY_MS : MIN_MOVE_DELAY_MS; }
        int maxDelayMs() { return slow ? SLOW_MAX_MOVE_DELAY_MS : MAX_MOVE_DELAY_MS; }
        int completionDelayMs() { return slow ? SLOW_COMPLETION_DELAY_MS : COMPLETION_DELAY_MS; }
        int burstLimit() { return slow ? SLOW_BURST_LIMIT : BURST_LIMIT; }

        /** Slows down by one step after a move that did not land as planned. */
        void slowDown() { moveDelayMs = Math.min(maxDelayMs(), moveDelayMs + (slow ? 60 : 30)); }
        /** How often each board with '?' balls was planned, to notice going in circles. */
        final Map<String, Integer> hiddenPlans = new HashMap<>();
        /** Problems in a row since the last verified move, and the latest one. */
        int failures;
        String lastProblem;

        Run(String target) {
            this.target = target;
        }

        /**
         * A new run that carries on with everything learned so far. Replacing
         * the active run makes callbacks still pending for this one stop.
         */
        Run continued() {
            Run next = new Run(target);
            next.layout = layout;
            next.screenWidth = screenWidth;
            next.screenHeight = screenHeight;
            next.group = group;
            next.moves = moves;
            next.moveDelayMs = moveDelayMs;
            next.slow = slow;
            next.lastMove = lastMove;
            next.lastCapture = lastCapture;
            next.lastReadBoard = lastReadBoard;
            next.rules = rules;
            next.memory = memory;
            next.runStart = runStart;
            next.original = original;
            next.hiddenPlans.putAll(hiddenPlans);
            next.failures = failures;
            next.lastProblem = lastProblem;
            return next;
        }
    }

    /**
     * A captured screen. {@code board} and {@code rules} include colors
     * remembered for '?' balls; {@code reading} is what the vision saw.
     */
    private record Frame(BoardVision.Reading reading, int width, int height, int[][] board, Solver.Rules rules) {
        Frame(BoardVision.Reading reading, int width, int height) {
            this(reading, width, height, reading == null ? null : reading.board(),
                    reading == null ? null : reading.layout().rules());
        }

        /** The frame as the vision read it, without remembered colors. */
        Frame raw() {
            return new Frame(reading, width, height);
        }
    }

    private static Solver.Rules rules(Run run) {
        return run.rules != null ? run.rules : run.layout.rules();
    }

    /** Fills remembered '?' colors into a captured frame. */
    private static Frame remembered(Run run, Frame frame) {
        if (frame == null || run.memory == null) return frame;
        HiddenMemory.View view = run.memory.apply(frame.reading);
        return new Frame(new BoardVision.Reading(view.layout(), frame.reading.board()), frame.width, frame.height,
                view.board(), view.rules());
    }

    /** Learns from a verified frame. Returns the frame to continue with. */
    private Frame learn(Run run, Frame frame) {
        if (run.memory == null) return frame;
        BoardVision.Reading reading = frame.reading;
        if (run.memory.learn(reading.board(), reading.layout().palette(), run.original, run.runStart)) {
            return remembered(run, frame.raw());
        }
        // A remembered color disagrees with the screen: the memory is from another level.
        if (memory == run.memory) memory = null;
        run.memory = null;
        return frame.raw();
    }

    @Override protected void onServiceConnected() {
        windows = getSystemService(WindowManager.class);
        if (settings == null) {
            settings = BotSettings.preferences(this);
            settings.registerOnSharedPreferenceChangeListener(settingsListener);
        }
        syncOverlay();
    }

    private void syncOverlay() {
        if (!settings.getBoolean(BotSettings.SHOW_OVERLAY, true)) {
            if (active != null) stop("Đã dừng bot.");
            removeOverlay();
            return;
        }
        if (button != null) return;
        int width = dp(76);
        int height = dp(43);
        button = new Button(this);
        button.setAllCaps(false);
        button.setTextSize(14);
        button.setTextColor(Color.WHITE);
        button.setElevation(dp(5));
        button.setOnClickListener(view -> {
            if (active == null) start();
            else stop("Đã dừng bot.");
        });
        updateButton();
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(width, height,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        Rect bounds = overlayBounds();
        int defaultX = Math.max(0, bounds.width() - width - dp(8));
        int defaultY = dp(43);
        params.x = clamp(settings.getInt(BotSettings.OVERLAY_X, defaultX), 0, Math.max(0, bounds.width() - width));
        params.y = clamp(settings.getInt(BotSettings.OVERLAY_Y, defaultY), 0, Math.max(0, bounds.height() - height));
        button.setOnTouchListener(createOverlayDragListener(params, width, height));
        windows.addView(button, params);
        overlayParams = params;
    }

    private View.OnTouchListener createOverlayDragListener(WindowManager.LayoutParams params, int width, int height) {
        int touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        return new View.OnTouchListener() {
            private int startX;
            private int startY;
            private float downRawX;
            private float downRawY;
            private boolean dragging;

            @Override
            public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        startX = params.x;
                        startY = params.y;
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        dragging = false;
                        view.setPressed(true);
                        return true;
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        float dx = event.getRawX() - downRawX;
                        float dy = event.getRawY() - downRawY;
                        if (!dragging && (dx * dx + dy * dy) > touchSlop * touchSlop) {
                            dragging = true;
                            view.setPressed(false);
                        }
                        if (dragging && button != null) {
                            Rect bounds = overlayBounds();
                            params.x = clamp(Math.round(startX + dx), 0, Math.max(0, bounds.width() - width));
                            params.y = clamp(Math.round(startY + dy), 0, Math.max(0, bounds.height() - height));
                            windows.updateViewLayout(button, params);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP -> {
                        view.setPressed(false);
                        if (dragging) {
                            saveOverlayPosition(params.x, params.y);
                        } else {
                            view.performClick();
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_CANCEL -> {
                        view.setPressed(false);
                        if (dragging) saveOverlayPosition(params.x, params.y);
                        return true;
                    }
                    default -> {
                        return false;
                    }
                }
            }
        };
    }

    private Rect overlayBounds() {
        return windows.getCurrentWindowMetrics().getBounds();
    }

    private void saveOverlayPosition(int x, int y) {
        settings.edit()
                .putInt(BotSettings.OVERLAY_X, x)
                .putInt(BotSettings.OVERLAY_Y, y)
                .apply();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private void removeOverlay() {
        if (button == null) return;
        windows.removeView(button);
        button = null;
        overlayParams = null;
    }

    /** Lets taps fall through the Run/Stop button, in case it sits over a game button. */
    private void setOverlayTouchable(boolean touchable) {
        if (button == null || overlayParams == null) return;
        int flags = touchable ? overlayParams.flags & ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                : overlayParams.flags | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        if (flags == overlayParams.flags) return;
        overlayParams.flags = flags;
        windows.updateViewLayout(button, overlayParams);
    }

    private void updateButton() {
        if (button == null) return;
        GradientDrawable background = new GradientDrawable();
        background.setColor(active == null ? 0xff176c64 : 0xffa22e38);
        background.setCornerRadius(dp(18));
        button.setBackground(background);
        button.setText(active == null ? "Chạy" : "Dừng");
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private String foreground() {
        if (!getSystemService(PowerManager.class).isInteractive()) return null;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        return root == null || root.getPackageName() == null ? null : root.getPackageName().toString();
    }

    private void start() {
        String target = foreground();
        if (target == null) {
            active = new Run(null);
            reportAndStop(active, "WINDOW_UNAVAILABLE", "Android chưa nhận diện được cửa sổ game.");
            return;
        }
        if (target.equals(getPackageName()) || target.equals("com.android.settings")) {
            show("Hãy mở màn chơi trong game trước.");
            return;
        }
        Run run = new Run(target);
        active = run;
        updateButton();
        long deadline = SystemClock.uptimeMillis() + START_TIMEOUT_MS;
        main.postDelayed(() -> readStart(run, deadline, null), 100);
    }

    private void readStart(Run run, long deadline, Frame previous) {
        capture(run, previous == null ? null : previous.reading.layout(), frame -> {
            if (frame != null && previous != null && frame.width == previous.width
                    && frame.height == previous.height
                    && Arrays.deepEquals(frame.reading.board(), previous.reading.board())) {
                memory = HiddenMemory.begin(memory, frame.reading);
                run.memory = memory;
                if (memory != null) memory.beginRun(frame.reading);
                int[][] raw = frame.reading.board();
                run.runStart = raw;
                run.original = Arrays.stream(raw).mapToInt(tube -> tube.length).toArray();
                Frame start = learn(run, remembered(run, frame));
                run.layout = start.reading.layout();
                run.rules = start.rules;
                run.screenWidth = frame.width;
                run.screenHeight = frame.height;
                run.slow = run.layout.tubes().stream().anyMatch(BoardVision.Tube::neon);
                if (run.slow) run.moveDelayMs = SLOW_DEFAULT_MOVE_DELAY_MS;
                plan(run, start.board);
            } else if (SystemClock.uptimeMillis() < deadline) {
                main.postDelayed(() -> readStart(run, deadline, frame), FRAME_DELAY_MS);
            } else {
                reportAndStop(run, "BOARD_NOT_RECOGNIZED", "Chưa nhận ra bàn chơi ổn định.");
            }
        });
    }

    private void plan(Run run, int[][] board) {
        long confirmedAt = SystemClock.uptimeMillis();
        Solver.Rules rules = rules(run);
        if (rules.solved(board)) {
            finish(run);
            return;
        }
        if (rules.hidden() > 0 && run.hiddenPlans.merge(Arrays.deepToString(board), 1, Integer::sum) > 2) {
            // Going in circles without uncovering anything new counts as stuck.
            stuck(run);
            return;
        }
        long salt = run.memory == null ? 0 : run.memory.attempts();
        String key = planKey(board, rules, !Boolean.FALSE.equals(run.group), salt);
        if (speculated.containsKey(key) || (key.equals(speculating) && speculation != null && !speculation.isDone())) {
            awaitSpeculation(run, board, key, confirmedAt);
            return;
        }
        solve(run, board, rules, salt, confirmedAt);
    }

    private static String planKey(int[][] board, Solver.Rules rules, boolean group, long salt) {
        return Arrays.deepToString(board) + Arrays.toString(rules.capacities()) + Arrays.toString(rules.totals())
                + rules.hidden() + Arrays.toString(rules.sealed()) + group + salt;
    }

    /** Uses a plan computed ahead, waiting briefly when it is still being computed. */
    private void awaitSpeculation(Run run, int[][] board, String key, long confirmedAt) {
        if (active != run) return;
        List<Solver.Move> moves = speculated.get(key);
        if (moves != null) {
            cancelSpeculation();
            play(run, board, moves, 0, !Boolean.FALSE.equals(run.group));
        } else if (key.equals(speculating) && speculation != null && !speculation.isDone()
                && SystemClock.uptimeMillis() - confirmedAt < 2500) {
            main.postDelayed(() -> awaitSpeculation(run, board, key, confirmedAt), 15);
        } else {
            solve(run, board, rules(run), run.memory == null ? 0 : run.memory.attempts(), confirmedAt);
        }
    }

    /**
     * Starts planning for the board after the burst ends by uncovering a '?'
     * at the top of {@code tube}, once for each color it may turn out to be,
     * most likely first. The real reading then usually finds its plan ready.
     */
    private void speculate(Run run, int[][] expected, int tube, boolean group) {
        cancelSpeculation();
        Solver.Rules rules = rules(run);
        if (rules.hidden() == 0) return;
        long salt = run.memory == null ? 0 : run.memory.attempts();
        int[] totals = rules.totals();
        int largest = Arrays.stream(rules.capacities()).max().orElse(0);
        List<Integer> colors = new ArrayList<>();
        for (int c = 0; c < totals.length; c++) if (totals[c] < largest) colors.add(c);
        colors.sort((a, b) -> Integer.compare(totals[a], totals[b]));
        colors.add(totals.length);
        int top = expected[tube].length - 1;
        speculation = speculationExecutor.submit(() -> {
            for (int color : colors) {
                if (active != run || Thread.currentThread().isInterrupted()) return;
                int[][] board = expected.clone();
                board[tube] = expected[tube].clone();
                board[tube][top] = color;
                int[] counts = Arrays.copyOf(totals, Math.max(totals.length, color + 1));
                counts[color]++;
                Solver.Rules next = new Solver.Rules(rules.capacities(), counts, rules.hidden() - 1, rules.sealed());
                String key = planKey(board, next, group, salt);
                speculating = key;
                try {
                    List<Solver.Move> moves = Solver.solve(board, group, next, salt);
                    if (moves != null && !moves.isEmpty() && !Thread.currentThread().isInterrupted()) {
                        speculated.put(key, moves);
                    }
                } catch (RuntimeException ignored) {
                    // The real reading is planned normally instead.
                }
            }
            speculating = null;
        });
    }

    private void cancelSpeculation() {
        Future<?> task = speculation;
        if (task != null) task.cancel(true);
        speculation = null;
        speculating = null;
        speculated.clear();
    }

    private void solve(Run run, int[][] board, Solver.Rules rules, long salt, long confirmedAt) {
        cancelSpeculation();
        cancelSolve();
        activeSolve = solverExecutor.submit(() -> {
            boolean plannedGroup = !Boolean.FALSE.equals(run.group);
            List<Solver.Move> solution;
            try {
                solution = Solver.solve(board, plannedGroup, rules, salt);
                if (solution == null && run.group == null && active == run && !Thread.currentThread().isInterrupted()) {
                    plannedGroup = false;
                    solution = Solver.solve(board, false, rules, salt);
                }
            } catch (RuntimeException error) {
                main.post(() -> recover(run, "SOLVER_ERROR",
                        "Bộ giải gặp lỗi (" + error.getClass().getSimpleName() + ")."));
                return;
            }
            if (active != run || Thread.currentThread().isInterrupted()) return;
            List<Solver.Move> moves = solution;
            boolean group = plannedGroup;
            main.post(() -> {
                if (active != run) return;
                if (moves == null) {
                    if (run.memory != null) stuck(run);
                    else recover(run, "NO_SOLUTION", "Chưa tìm được lời giải trong giới hạn tìm kiếm.");
                    return;
                }
                long frameAge = SystemClock.uptimeMillis() - confirmedAt;
                if (frameAge <= 1500) {
                    play(run, board, moves, 0, group);
                } else {
                    main.postDelayed(() -> confirmPlan(run, board, moves, group,
                            SystemClock.uptimeMillis() + VERIFY_TIMEOUT_MS), Math.max(0, FRAME_DELAY_MS - frameAge));
                }
            });
        });
    }

    private void cancelSolve() {
        Future<?> task = activeSolve;
        if (task != null) {
            task.cancel(true);
            activeSolve = null;
        }
    }

    /**
     * Handles a level with '?' balls that cannot be finished from here: stops
     * so the player can add a tube in the game, then press Run to continue.
     */
    private void stuck(Run run) {
        if (run.memory == null) {
            recover(run, "NO_SOLUTION", "Chưa tìm được lời giải trong giới hạn tìm kiếm.");
            return;
        }
        reportAndStop(run, "HIDDEN_STUCK", "Bot bị kẹt vì bi dấu hỏi. Hãy thêm ống trong game rồi bấm Chạy để giải tiếp.");
    }

    private void confirmPlan(Run run, int[][] board, List<Solver.Move> moves, boolean group, long deadline) {
        capture(run, run.layout, frame -> {
            if (frame == null && SystemClock.uptimeMillis() < deadline) {
                main.postDelayed(() -> confirmPlan(run, board, moves, group, deadline), FRAME_DELAY_MS);
            } else if (!sameDisplay(run, frame) || !Arrays.deepEquals(board, frame.board)) {
                recover(run, "BOARD_CHANGED", "Không xác nhận được bàn chơi trước khi chạm.");
            } else {
                play(run, board, moves, 0, group);
            }
        });
    }

    private void play(Run run, int[][] board, List<Solver.Move> solution, int index, boolean plannedGroup) {
        if (active != run) return;
        int burstEnd = index;
        int[][] expected = null;
        int[][] single;
        int[][] group;
        if (run.group == null) {
            Solver.Move first = solution.get(index);
            int capTo = run.layout.tubes().get(first.to()).capacity();
            single = Solver.apply(board, first, false, capTo);
            group = Solver.apply(board, first, true, capTo);
        } else {
            int maxEnd = Math.min(solution.size() - 1, index + run.burstLimit() - 1);
            int[][] cur = board;
            boolean hasHidden = rules(run).hidden() > 0;
            for (int k = index; k <= maxEnd; k++) {
                Solver.Move move = solution.get(k);
                int capTo = run.layout.tubes().get(move.to()).capacity();
                cur = Solver.apply(cur, move, plannedGroup, capTo);
                burstEnd = k;
                if (Solver.exposesUnknown(cur, move.from())) {
                    speculate(run, cur, move.from(), plannedGroup);
                    break;
                }
                if ((hasHidden && isMonoFull(cur[move.to()], capTo)) || rules(run).solved(cur)) break;
            }
            expected = cur;
            single = Boolean.TRUE.equals(run.group) ? null : expected;
            group = Boolean.FALSE.equals(run.group) ? null : expected;
        }
        playStep(run, board, solution, index, index, burstEnd, plannedGroup, single, group);
    }

    private static boolean isMonoFull(int[] tube, int capacity) {
        if (tube.length != capacity || tube.length == 0 || tube[0] < 0) return false;
        for (int i = 1; i < tube.length; i++) {
            if (tube[i] != tube[0]) return false;
        }
        return true;
    }

    private void playStep(Run run, int[][] curBoard, List<Solver.Move> solution, int burstStart, int step, int burstEnd,
                          boolean plannedGroup, int[][] single, int[][] group) {
        if (active != run) return;
        int balls = Arrays.stream(rules(run).totals()).sum() + rules(run).hidden();
        int moveLimit = Math.max(400, 12 * balls);
        if (run.moves >= moveLimit || SystemClock.uptimeMillis() - run.started > Math.max(900_000L, 2500L * moveLimit)) {
            reportAndStop(run, "RUN_LIMIT", "Đã đạt giới hạn thời gian hoặc số lượt chạm.");
            return;
        }
        Solver.Move move = solution.get(step);
        int capTo = run.layout.tubes().get(move.to()).capacity();
        int[][] nextBoard = run.group == null ? null : Solver.apply(curBoard, move, plannedGroup, capTo);
        run.moves++;
        run.lastMove = move;
        if (run.original != null) {
            // Balls lifted from this tube are no longer in their starting slots.
            int left = nextBoard != null ? nextBoard[move.from()].length
                    : Math.min(single == null ? Integer.MAX_VALUE : single[move.from()].length,
                    group == null ? Integer.MAX_VALUE : group[move.from()].length);
            run.original[move.from()] = Math.min(run.original[move.from()], Math.max(0, left));
        }
        boolean finalStep = step == burstEnd;
        boolean completesTube = nextBoard != null
                ? rules(run).complete(nextBoard[move.to()], move.to())
                : ((single != null && rules(run).complete(single[move.to()], move.to()))
                || (group != null && rules(run).complete(group[move.to()], move.to())));
        long afterDelay;
        if (finalStep) {
            afterDelay = completesTube ? run.completionDelayMs() : run.moveDelayMs + 25L;
        } else {
            Solver.Move nextMove = solution.get(step + 1);
            boolean sharedTube = nextMove.from() == move.from() || nextMove.from() == move.to()
                    || nextMove.to() == move.from() || nextMove.to() == move.to();
            if (completesTube) {
                afterDelay = Math.max(run.completionDelayMs() - 40L, run.moveDelayMs + 85L);
            } else {
                afterDelay = sharedTube ? run.moveDelayMs + 25L : run.moveDelayMs;
            }
        }
        tap(run, move.from(), () -> main.postDelayed(() -> tap(run, move.to(), () ->
                main.postDelayed(() -> {
                    if (finalStep) {
                        long timeout = completesTube ? COMPLETION_TIMEOUT_MS : VERIFY_TIMEOUT_MS;
                        observe(run, solution, burstEnd, burstEnd > burstStart, plannedGroup,
                                single, group, SystemClock.uptimeMillis() + timeout, null, null, !completesTube);
                    } else {
                        playStep(run, nextBoard, solution, burstStart, step + 1, burstEnd, plannedGroup, single, group);
                    }
                }, afterDelay)), run.interTapMs()));
    }

    private void observe(Run run, List<Solver.Move> solution, int index, boolean wasBurst, boolean plannedGroup,
                         int[][] single, int[][] group, long deadline, int[][] previous, int[][] mismatchBoard,
                         boolean tuneDelay) {
        capture(run, run.layout, frame -> {
            int[][] actual = sameDisplay(run, frame) ? frame.board : null;
            int from = solution.get(index).from();
            boolean singleMatch = Solver.matchesMove(single, actual, from);
            boolean groupMatch = Solver.matchesMove(group, actual, from);
            boolean revealed = (singleMatch && Solver.exposesUnknown(single, from))
                    || (groupMatch && Solver.exposesUnknown(group, from));
            boolean matches = singleMatch || groupMatch;
            if (tuneDelay) {
                if (matches) run.moveDelayMs = Math.max(run.minDelayMs(), run.moveDelayMs - 5);
                else run.slowDown();
            }
            // A single-ball reading may be an intermediate frame of a group transfer,
            // and a newly filled tube under '?' may take an extra frame to show its cork
            // (the white-outlined game has no corks). A revealed ball is read again only
            // when its color is new: a mid-flip frame rarely matches a known color, and
            // a wrong reading is corrected by the next verification anyway.
            int destIdx = solution.get(index).to();
            boolean monoFullHidden = !run.slow && rules(run).hidden() > 0
                    && isMonoFull(actual != null ? actual[destIdx] : new int[0],
                    run.layout.tubes().get(destIdx).capacity());
            boolean newColor = revealed && frame.reading.layout().palette().size() > run.layout.palette().size();
            boolean needsRepeat = matches && (newColor || monoFullHidden
                    || (singleMatch && !groupMatch && group != null));
            if (matches && (!needsRepeat || Arrays.deepEquals(previous, actual))) {
                run.burstRetries = 0;
                run.failures = 0;
                boolean newSeal = rules(run).hidden() > 0 && !Arrays.equals(rules(run).sealed(), frame.rules.sealed());
                HiddenMemory before = run.memory;
                Frame verified = learn(run, frame);
                run.layout = verified.reading.layout();
                run.rules = verified.rules;
                if (before != run.memory) {
                    // The remembered colors were wrong; plan again from what is on screen.
                    plan(run, verified.board);
                    return;
                }
                if (rules(run).solved(verified.board)) {
                    finish(run);
                    return;
                }
                if (singleMatch != groupMatch) run.group = groupMatch;
                if (revealed || newSeal || !(plannedGroup ? groupMatch : singleMatch) || index + 1 == solution.size()) {
                    plan(run, verified.board);
                } else {
                    play(run, verified.board, solution, index + 1, plannedGroup);
                }
                return;
            }
            if (!matches && wasBurst && actual != null && mismatchBoard != null
                    && Arrays.deepEquals(mismatchBoard, actual) && run.burstRetries < 3) {
                run.burstRetries++;
                run.slowDown();
                run.layout = frame.reading.layout();
                run.rules = frame.rules;
                plan(run, actual);
                return;
            }
            if (SystemClock.uptimeMillis() < deadline) {
                int[][] observed = matches ? actual : null;
                int[][] nextMismatch = !matches && actual != null ? actual : null;
                main.postDelayed(() -> observe(run, solution, index, wasBurst, plannedGroup, single, group,
                                deadline, observed, nextMismatch, false),
                        FRAME_DELAY_MS);
            } else if (wasBurst && actual != null && run.burstRetries < 3) {
                run.burstRetries++;
                run.slowDown();
                run.layout = frame.reading.layout();
                run.rules = frame.rules;
                plan(run, actual);
            } else if (actual == null && (single == null || rules(run).solved(single))
                    && (group == null || rules(run).solved(group))) {
                stop("Đã chạm nước cuối. Xem kết quả trong game.");
            } else {
                recover(run, "MOVE_NOT_VERIFIED", "Bàn chơi không khớp sau lượt chạm.");
            }
        });
    }

    /**
     * Handles a problem that is usually temporary (an animation, a misread
     * frame, a cancelled touch, a popup): waits, reads the board again and
     * plans from what is on screen. Gives up only after many problems in a row.
     */
    private void recover(Run run, String code, String message) {
        if (active != run) return;
        if (run.layout == null || run.failures >= MAX_RECOVERIES) {
            reportAndStop(run, code, run.failures > 0 ? message + " Đã thử lại " + run.failures + " lần." : message);
            return;
        }
        Run next = run.continued();
        next.failures++;
        next.lastProblem = code + ": " + message;
        next.burstRetries = 0;
        next.slowDown();
        active = next;
        cancelSolve();
        cancelSpeculation();
        setOverlayTouchable(true);
        main.postDelayed(() -> resync(next, SystemClock.uptimeMillis() + RESYNC_TIMEOUT_MS, null),
                Math.min(2500L, 300L * next.failures));
    }

    /** Waits for two identical readings of the same level, then plans again. */
    private void resync(Run run, long deadline, Frame previous) {
        // Read with the known layout first; later also try from scratch in case it moved.
        BoardVision.Layout layout = SystemClock.uptimeMillis() > deadline - RESYNC_TIMEOUT_MS / 2 ? null : run.layout;
        capture(run, layout, frame -> {
            if (frame != null && previous != null && frame.width == previous.width && frame.height == previous.height
                    && Arrays.deepEquals(frame.reading.board(), previous.reading.board())) {
                if (!sameLevel(run, frame.reading)) {
                    stop("Màn chơi đã thay đổi (có thể đã xếp xong). Bot đã dừng.");
                    return;
                }
                Frame current = learn(run, frame);
                run.layout = current.reading.layout();
                run.rules = current.rules;
                run.screenWidth = frame.width;
                run.screenHeight = frame.height;
                plan(run, current.board);
            } else if (SystemClock.uptimeMillis() < deadline) {
                main.postDelayed(() -> resync(run, deadline, frame), FRAME_DELAY_MS);
            } else {
                recover(run, "BOARD_NOT_RECOGNIZED", "Chưa đọc lại được bàn chơi.");
            }
        });
    }

    /** Whether a reading shows the level being played: same tubes and number of balls. */
    private static boolean sameLevel(Run run, BoardVision.Reading reading) {
        List<BoardVision.Tube> before = run.layout.tubes(), after = reading.layout().tubes();
        if (before.size() != after.size()) return false;
        for (int i = 0; i < before.size(); i++) {
            if (before.get(i).capacity() != after.get(i).capacity()) return false;
        }
        Solver.Rules known = rules(run), seen = reading.layout().rules();
        return Arrays.stream(known.totals()).sum() + known.hidden() == Arrays.stream(seen.totals()).sum() + seen.hidden();
    }

    private boolean sameDisplay(Run run, Frame frame) {
        return frame != null && frame.width == run.screenWidth && frame.height == run.screenHeight;
    }

    private boolean stillInGame(Run run) {
        if (active != run) return false;
        String current = foreground();
        if (run.target.equals(current)) return true;
        // A notification, popup or ad can cover the game briefly: wait and read again.
        if (current == null) {
            recover(run, "WINDOW_LOST", "Android không còn nhận diện được cửa sổ game.");
        } else {
            recover(run, "LEFT_GAME", "Cửa sổ game không còn ở phía trước (" + current + ").");
        }
        return false;
    }

    private void tap(Run run, int index, Runnable next) {
        if (!stillInGame(run)) return;
        BoardVision.Tube tube = run.layout.tubes().get(index);
        BoardVision.Hud hud = run.layout.hud();
        int tapY = hud == null ? tube.tapY() : hud.tapY(tube);
        if (tapY < 0) {
            reportAndStop(run, "TUBE_OBSCURED", "Thanh vé đang che điểm chạm của ống.");
            return;
        }
        dispatchTap(run, tube.tapX(), tapY, "ống " + (index + 1), false, next);
    }

    /**
     * Taps a point given in vision coordinates. With {@code passThrough} the
     * Run/Stop button briefly ignores touches so the tap reaches the game.
     */
    private void dispatchTap(Run run, int x, int y, String target, boolean passThrough, Runnable next) {
        if (!stillInGame(run)) return;
        Path path = new Path();
        path.moveTo(x * run.screenWidth / (float) BoardVision.WIDTH,
                y * run.screenHeight / (float) run.layout.height());
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, run.strokeMs())).build();
        GestureResultCallback callback = new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription description) {
                if (passThrough) setOverlayTouchable(true);
                if (active == run) next.run();
            }

            @Override public void onCancelled(GestureDescription description) {
                if (passThrough) setOverlayTouchable(true);
                recover(run, "TOUCH_CANCELLED", "Lượt chạm " + target + " bị gián đoạn.");
            }
        };
        Runnable send = () -> {
            if (active != run) return;
            try {
                if (!dispatchGesture(gesture, callback, main)) {
                    if (passThrough) setOverlayTouchable(true);
                    recover(run, "TOUCH_REJECTED", "Android từ chối chạm " + target + ".");
                }
            } catch (RuntimeException error) {
                if (passThrough) setOverlayTouchable(true);
                recover(run, "TOUCH_ERROR", "Android gặp lỗi khi chạm (" + error.getClass().getSimpleName() + ").");
            }
        };
        if (passThrough) {
            setOverlayTouchable(false);
            main.postDelayed(send, OVERLAY_RELEASE_MS);
        } else {
            send.run();
        }
    }

    private void capture(Run run, BoardVision.Layout layout, Consumer<Frame> next) {
        if (!stillInGame(run)) return;
        Runnable timeout = () -> recover(run, "CAPTURE_TIMEOUT", "Android phản hồi quá chậm khi đọc màn hình.");
        main.postDelayed(timeout, 2500);
        TakeScreenshotCallback callback = new TakeScreenshotCallback() {
            @Override public void onSuccess(ScreenshotResult screenshot) {
                Frame frame = null;
                String detail = "Android trả về ảnh trống.";
                try (HardwareBuffer buffer = screenshot.getHardwareBuffer()) {
                    Bitmap hardware = Bitmap.wrapHardwareBuffer(buffer, screenshot.getColorSpace());
                    if (hardware != null) {
                        frame = decode(hardware, layout);
                        detail = frame.width + " × " + frame.height + (frame.reading == null
                                ? " — chưa đọc được bàn." : " — đã đọc được bàn.");
                    }
                } catch (RuntimeException error) {
                    detail = "Lỗi xử lý ảnh (" + error.getClass().getSimpleName() + ").";
                }
                Frame captured = frame != null && frame.reading != null ? frame : null;
                String observation = detail;
                main.post(() -> {
                    main.removeCallbacks(timeout);
                    if (!stillInGame(run)) return;
                    run.lastCapture = observation;
                    Frame result = remembered(run, captured);
                    if (result != null) run.lastReadBoard = result.board;
                    next.accept(result);
                });
            }

            @Override public void onFailure(int error) {
                main.post(() -> {
                    main.removeCallbacks(timeout);
                    if (!stillInGame(run)) return;
                    run.lastCapture = "Mã phản hồi Android " + error + ".";
                    if (error == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) next.accept(null);
                    else recover(run, "CAPTURE_FAILED", "Android không chụp được màn hình game (mã " + error + ").");
                });
            }
        };
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, captureExecutor, callback);
        } catch (RuntimeException error) {
            main.removeCallbacks(timeout);
            recover(run, "CAPTURE_ERROR", "Android gặp lỗi khi chụp (" + error.getClass().getSimpleName() + ").");
        }
    }

    private Frame decode(Bitmap hardware, BoardVision.Layout layout) {
        int width = hardware.getWidth(), height = hardware.getHeight();
        try {
            if (height <= width) return new Frame(null, width, height);
            int scaledHeight = Math.round(height * BoardVision.WIDTH / (float) width);
            Bitmap readable = hardware.copy(Bitmap.Config.ARGB_8888, false);
            if (readable == null) return new Frame(null, width, height);
            try {
                Bitmap resized = Bitmap.createScaledBitmap(readable, BoardVision.WIDTH, scaledHeight, true);
                try {
                    int[] pixels = new int[BoardVision.WIDTH * scaledHeight];
                    resized.getPixels(pixels, 0, BoardVision.WIDTH, 0, 0, BoardVision.WIDTH, scaledHeight);
                    BoardVision vision = layout == null
                            ? new BoardVision(pixels, scaledHeight)
                            : new BoardVision(pixels, scaledHeight, layout.hud());
                    BoardVision.Reading reading = vision.read(layout);
                    return new Frame(reading, width, height);
                } finally {
                    if (resized != readable) resized.recycle();
                }
            } finally {
                readable.recycle();
            }
        } finally {
            hardware.recycle();
        }
    }

    private void finish(Run run) {
        if (memory == run.memory) memory = null;
        stop("Đã xếp xong màn này.");
    }

    private void stop(String message) {
        active = null;
        setOverlayTouchable(true);
        cancelSolve();
        cancelSpeculation();
        main.removeCallbacksAndMessages(null);
        updateButton();
        show(message);
    }

    private void reportAndStop(Run run, String code, String message) {
        if (active != run) return;
        String time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy"));
        String mode = run.group == null ? "chưa xác định" : run.group ? "nhiều viên" : "một viên";
        StringBuilder report = new StringBuilder()
                .append(code).append('\n').append(message).append("\n\n")
                .append(time).append(" · Android ").append(Build.VERSION.RELEASE).append('\n')
                .append("Lượt ").append(run.moves).append(" · ").append(mode).append('\n')
                .append("Ảnh gần nhất: ").append(run.lastCapture);
        if (run.lastMove != null) {
            report.append("\nỐng nguồn → đích: ").append(run.lastMove.from() + 1)
                    .append(" → ").append(run.lastMove.to() + 1);
        }
        if (run.lastReadBoard != null) {
            report.append("\nBàn đọc được gần nhất: ").append(Arrays.deepToString(run.lastReadBoard));
        }
        if (run.lastProblem != null) {
            report.append("\nSự cố trước đó: ").append(run.lastProblem);
        }
        if (run.memory != null) {
            report.append("\nBi ẩn đã nhớ: ").append(run.memory.knownCount()).append('/')
                    .append(run.memory.hiddenCount()).append(" · lần thử ").append(run.memory.attempts());
        }
        LastReport.save(this, report.toString());
        stop(message + " Đã lưu báo lỗi trong app.");
    }

    private void show(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override public void onInterrupt() {
        if (active != null) reportAndStop(active, "SERVICE_INTERRUPTED", "Android đã tạm ngắt bot.");
    }

    @Override public void onDestroy() {
        active = null;
        cancelSolve();
        main.removeCallbacksAndMessages(null);
        captureExecutor.shutdownNow();
        solverExecutor.shutdownNow();
        speculationExecutor.shutdownNow();
        if (settings != null) settings.unregisterOnSharedPreferenceChangeListener(settingsListener);
        removeOverlay();
        super.onDestroy();
    }
}
