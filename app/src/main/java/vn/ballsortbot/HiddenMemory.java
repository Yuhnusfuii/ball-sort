package vn.ballsortbot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Remembers the colors uncovered under '?' balls of one level, keyed by the
 * slot they started in. A '?' ball never moves until it is uncovered, so after
 * the level is restarted every remembered color is still in the same slot and
 * the next attempt can plan with it. Colors are stored as samples rather than
 * palette indices because each run builds its own palette.
 */
final class HiddenMemory {
    /** A reading with remembered colors written into the '?' slots. */
    record View(BoardVision.Layout layout, int[][] board, Solver.Rules rules) {}

    private final int height;
    private final List<BoardVision.Tube> tubes;
    private final boolean[][] hidden;
    private final BoardVision.ColorSample[][] firstVisible;
    private final BoardVision.ColorSample[][] known;
    /** Slots whose remembered color is filled in during the current run. */
    private boolean[][] filled;
    private int attempts = 1;

    private HiddenMemory(BoardVision.Reading reading) {
        BoardVision.Layout layout = reading.layout();
        int[][] board = reading.board();
        height = layout.height();
        tubes = layout.tubes();
        hidden = new boolean[board.length][];
        firstVisible = new BoardVision.ColorSample[board.length][];
        known = new BoardVision.ColorSample[board.length][];
        for (int i = 0; i < board.length; i++) {
            int capacity = tubes.get(i).capacity();
            hidden[i] = new boolean[capacity];
            firstVisible[i] = new BoardVision.ColorSample[capacity];
            known[i] = new BoardVision.ColorSample[capacity];
            for (int j = 0; j < board[i].length; j++) {
                if (board[i][j] == Solver.UNKNOWN) hidden[i][j] = true;
                else firstVisible[i][j] = layout.palette().get(board[i][j]);
            }
        }
    }

    /**
     * Returns the memory to use for a run that starts with {@code reading}:
     * the previous memory when the board is the same level (restarted or
     * resumed), otherwise a fresh one. Boards without '?' balls need none.
     */
    static HiddenMemory begin(HiddenMemory previous, BoardVision.Reading reading) {
        if (reading.layout().rules().hidden() == 0) return null;
        if (previous != null && previous.continues(reading)) {
            previous.attempts++;
            return previous;
        }
        return new HiddenMemory(reading);
    }

    int attempts() {
        return attempts;
    }

    int knownCount() {
        int count = 0;
        for (BoardVision.ColorSample[] tube : known) {
            for (BoardVision.ColorSample color : tube) if (color != null) count++;
        }
        return count;
    }

    int hiddenCount() {
        int count = 0;
        for (boolean[] tube : hidden) {
            for (boolean slot : tube) if (slot) count++;
        }
        return count;
    }

    /**
     * Whether a reading shows this level back at its start: the same tubes
     * with '?' balls in exactly the remembered slots. Used after the bot taps
     * the restart button itself, so the visible colors are not compared here;
     * if the game reshuffled them, learning finds a contradiction instead.
     */
    boolean isRestart(BoardVision.Reading reading) {
        if (!sameTubes(reading.layout())) return false;
        int[][] board = reading.board();
        for (int i = 0; i < board.length; i++) {
            if (board[i].length != countSlots(i)) return false;
            for (int j = 0; j < hidden[i].length; j++) {
                boolean unknown = j < board[i].length && board[i][j] == Solver.UNKNOWN;
                if (unknown != hidden[i][j]) return false;
            }
        }
        return true;
    }

    private boolean sameTubes(BoardVision.Layout layout) {
        if (layout.height() != height || layout.tubes().size() != tubes.size()) return false;
        for (int i = 0; i < tubes.size(); i++) {
            BoardVision.Tube a = tubes.get(i), b = layout.tubes().get(i);
            if (a.capacity() != b.capacity() || Math.abs(a.x() - b.x()) > 4 * a.scale()
                    || Math.abs(a.y() - b.y()) > 4 * a.scale()) return false;
        }
        return true;
    }

    private boolean continues(BoardVision.Reading reading) {
        BoardVision.Layout layout = reading.layout();
        int[][] board = reading.board();
        if (!sameTubes(layout)) return false;
        boolean fresh = true;
        for (int i = 0; i < board.length; i++) {
            for (int j = 0; j < hidden[i].length; j++) {
                boolean unknown = j < board[i].length && board[i][j] == Solver.UNKNOWN;
                if (unknown && !hidden[i][j]) return false;
                if (unknown != hidden[i][j]) fresh = false;
            }
        }
        if (!fresh) return true;
        // A restarted level shows the same uncovered balls; a new level with
        // the same tube layout almost never does.
        for (int i = 0; i < board.length; i++) {
            if (board[i].length != countSlots(i)) return false;
            for (int j = 0; j < board[i].length; j++) {
                if (board[i][j] == Solver.UNKNOWN) continue;
                BoardVision.ColorSample first = firstVisible[i][j];
                if (first == null || !same(first, layout.palette().get(board[i][j]))) return false;
            }
        }
        return true;
    }

    private int countSlots(int tube) {
        int count = 0;
        for (int j = 0; j < hidden[tube].length; j++) {
            if (hidden[tube][j] || firstVisible[tube][j] != null) count = j + 1;
        }
        return count;
    }

    private static boolean same(BoardVision.ColorSample a, BoardVision.ColorSample b) {
        return BoardVision.closest(a, List.of(b)) >= 0;
    }

    /**
     * Chooses, once per run, which '?' slots get their remembered color. The
     * choice must not change during the run, or a board predicted before a
     * move would differ from the board read after it. A slot is skipped when
     * the ball right above it has the same color, because the game may move
     * or uncover such a ball together with the one above it.
     */
    void beginRun(BoardVision.Reading reading) {
        int[][] raw = reading.board();
        List<BoardVision.ColorSample> palette = reading.layout().palette();
        filled = new boolean[known.length][];
        for (int i = 0; i < known.length; i++) {
            filled[i] = new boolean[known[i].length];
            if (i >= raw.length) continue;
            BoardVision.ColorSample above = null;
            for (int j = raw[i].length - 1; j >= 0; j--) {
                BoardVision.ColorSample color = raw[i][j] == Solver.UNKNOWN
                        ? (j < known[i].length ? known[i][j] : null) : palette.get(raw[i][j]);
                if (raw[i][j] == Solver.UNKNOWN && color != null) {
                    filled[i][j] = above == null || !same(color, above);
                }
                above = color;
            }
        }
    }

    /**
     * Records colors that are now visible in slots that were '?' when this run
     * started and whose balls have not moved since ({@code original[i]} is the
     * number of untouched balls at the bottom of tube i).
     *
     * @return false when a color contradicts what was remembered, meaning this
     *         memory belongs to another level and must be dropped
     */
    boolean learn(int[][] raw, List<BoardVision.ColorSample> palette, int[] original, int[][] runStart) {
        for (int i = 0; i < raw.length && i < original.length; i++) {
            original[i] = Math.min(original[i], raw[i].length);
            for (int j = 0; j < original[i]; j++) {
                if (j >= runStart[i].length || runStart[i][j] != Solver.UNKNOWN || raw[i][j] < 0) continue;
                BoardVision.ColorSample color = palette.get(raw[i][j]);
                if (known[i][j] == null) known[i][j] = color;
                else if (!same(known[i][j], color)) return false;
            }
        }
        return true;
    }

    /**
     * Writes remembered colors into the '?' slots of a reading. The palette is
     * extended with remembered colors not seen in this run yet, so the vision
     * assigns the same index once that color is uncovered.
     */
    View apply(BoardVision.Reading reading) {
        BoardVision.Layout layout = reading.layout();
        int[][] raw = reading.board();
        List<BoardVision.ColorSample> palette = new ArrayList<>(layout.palette());
        int[][] board = raw.clone();
        for (int i = 0; i < raw.length && filled != null && i < filled.length; i++) {
            int[] tube = raw[i];
            for (int j = 0; j < tube.length && j < filled[i].length; j++) {
                if (tube[j] != Solver.UNKNOWN || !filled[i][j]) continue;
                int color = BoardVision.closest(known[i][j], palette);
                if (color < 0) {
                    color = palette.size();
                    palette.add(known[i][j]);
                }
                if (board[i] == tube) board[i] = tube.clone();
                board[i][j] = color;
            }
        }
        Solver.Rules before = layout.rules();
        int[] rawTotals = Arrays.copyOf(before.totals(), palette.size());
        int[] totals = new int[palette.size()];
        int unknown = 0;
        for (int[] tube : board) {
            for (int color : tube) {
                if (color == Solver.UNKNOWN) unknown++;
                else totals[color]++;
            }
        }
        BoardVision.Layout extended = palette.size() == layout.palette().size() ? layout
                : new BoardVision.Layout(layout.tubes(), layout.locked(), List.copyOf(palette), layout.height(),
                new Solver.Rules(before.capacities(), rawTotals, before.hidden(), before.sealed()), layout.hud());
        return new View(extended, board, new Solver.Rules(before.capacities(), totals, unknown, before.sealed()));
    }
}
