package vn.ballsortbot;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Arrays;
import java.util.List;
import javax.imageio.ImageIO;

public final class PreviewTest {
    private static final int[][] SAMPLE = {
        {0, 1, 2, 3}, {2, 2, 4, 3}, {1, 0, 4, 0}, {3, 1, 2, 3}, {4, 0, 4, 1}, {}, {}
    };
    private static final int[][] WITH_CORK = {
        {0, 1, 1}, {2, 2, 2, 2}, {1, 0, 4, 0}, {3, 1}, {4, 0, 4, 4}, {3, 3, 3}, {}
    };

    public static void main(String[] args) throws Exception {
        BufferedImage input = ImageIO.read(new File(args[0]));
        int width = BoardVision.WIDTH;
        int height = Math.round(width * input.getHeight() / (float) input.getWidth());
        if (args.length > 7) manyColors(args[7], height, new int[][] {
                {0,1,2,3}, {1,4,4,0}, {5,6,5,5}, {4,1,7,8}, {3,2,3,7}, {5,6,3,7},
                {8,1,4,7}, {8,0,0,6}, {2,2,6,8}, {}, {}
        });
        if (args.length > 8) manyColors(args[8], height, new int[][] {
                {0,1,2,3}, {4,5,3,6}, {7,8,9,2}, {0,10,2,1}, {1,0,6,11},
                {1,11,11,9}, {5,6,2,8}, {4,7,7,4}, {9,7,3,3}, {4,5,9,10},
                {0,5,8,10}, {8,6,10,11}, {}, {}
        });
        for (double scale : new double[]{1, 0.84, 0.7, 1.11}) {
            BufferedImage copy = scaled(input, height, scale);
            BoardVision vision = vision(copy);
            BoardVision.Reading reading = vision.read(null);
            require(reading != null, "Could not recognize screenshot at scale " + scale);
            require(reading.layout().locked().size() == 1, "Locked tube count");
            require(Arrays.deepEquals(SAMPLE, reading.board()), "Tube contents " + Arrays.deepToString(reading.board()));
            require(Arrays.deepEquals(SAMPLE, vision.read(reading.layout()).board()), "Reuse calibrated layout");
            for (boolean group : new boolean[] {false, true}) {
                solve(reading.board(), group, reading.layout().rules());
            }
            if (scale == 1) {
                testMovement(copy, reading);
                Graphics2D painter = copy.createGraphics();
                painter.setColor(Color.BLACK);
                painter.fillRect(0, 230, width, height - 230);
                painter.dispose();
                require(vision(copy).read(reading.layout()) == null, "Reject obscured board");
            }
        }
        ticketOverlay(scaled(input, height, 1));
        if (args.length > 1) {
            BufferedImage cappedInput = ImageIO.read(new File(args[1]));
            for (double scale : new double[]{1, 0.84, 0.7, 1.11}) {
                BoardVision.Layout layout = vision(scaled(input, height, scale)).read(null).layout();
                BoardVision capped = vision(scaled(cappedInput, height, scale));
                BoardVision.Reading continued = capped.read(layout);
                require(continued != null && Arrays.deepEquals(WITH_CORK, continued.board()),
                        "Read capped tube with existing layout at scale " + scale);
                BoardVision.Reading resumed = capped.read(null);
                require(resumed != null && resumed.layout().locked().size() == 1
                        && resumed.board().length == 7 && resumed.layout().rules().complete(resumed.board()[1], 1),
                        "Resume a board with a capped tube at scale " + scale);
                solve(continued.board(), false, continued.layout().rules());
                solve(resumed.board(), true, resumed.layout().rules());
            }
        }
        if (args.length > 6) {
            BufferedImage deep = ImageIO.read(new File(args[6]));
            deepHidden(deep, height);
            denseRows(deep, height, 4);
            denseRows(deep, height, 5);
        }
        if (args.length > 5) {
            tallAndHidden(ImageIO.read(new File(args[4])), ImageIO.read(new File(args[5])), height);
        }
        if (args.length > 3) adventure(ImageIO.read(new File(args[3])), height);
        if (args.length > 9) neon(ImageIO.read(new File(args[9])));
        if (args.length > 2) {
            BufferedImage five = ImageIO.read(new File(args[2]));
            int[][] expected = {{0, 1, 2, 2, 2}, {2, 1, 2, 1, 0}, {1, 0, 1, 0, 0}, {}, {}};
            for (double scale : new double[]{1, 0.84, 0.7}) {
                BoardVision frame = vision(scaled(five, height, scale));
                BoardVision.Reading reading = frame.read(null);
                require(reading != null && reading.layout().tubes().get(0).capacity() == 5 && reading.layout().locked().size() == 1,
                        "Detect five-slot Classic board at " + scale);
                require(Arrays.deepEquals(expected, reading.board()), "Read all five slots");
                require(Arrays.deepEquals(expected, frame.read(reading.layout()).board()), "Reuse five-slot layout");
                solve(reading.board(), false, reading.layout().rules());
                solve(reading.board(), true, reading.layout().rules());
            }
        }
    }

    private static void manyColors(String path, int height, int[][] expected) throws Exception {
        BufferedImage input = ImageIO.read(new File(path));
        for (double scale : new double[]{1, 0.84, 0.7}) {
            BoardVision frame = vision(scaled(input, height, scale));
            BoardVision.Reading reading = frame.read(null);
            require(reading != null && Arrays.deepEquals(reading.board(), expected),
                    "Read all colors in " + path + " at " + scale + ": "
                            + (reading == null ? "null" : Arrays.deepToString(reading.board())));
            require(reading.layout().locked().size() == 1, "Recognize only the padlock");
            require(Arrays.deepEquals(expected, frame.read(reading.layout()).board()), "Reuse the palette");
            if (scale == 1) {
                solve(expected, false, reading.layout().rules());
                solve(expected, true, reading.layout().rules());
            }
        }
    }

    private static void neon(BufferedImage input) {
        // A different game with the same rules: white tube outlines on a dark purple background.
        int height = Math.round(BoardVision.WIDTH * input.getHeight() / (float) input.getWidth());
        int[][] expected = {{0,1,2,3}, {4,4,0,3}, {1,0,2,2}, {2,1,3,1}, {4,0,4,3}, {}, {}};
        for (double scale : new double[]{1, 0.84, 0.7, 1.11}) {
            BoardVision frame = vision(scaled(input, height, scale));
            BoardVision.Reading reading = frame.read(null);
            require(reading != null && Arrays.deepEquals(expected, reading.board()),
                    "Read white-outlined tubes at " + scale + ": "
                            + (reading == null ? "null" : Arrays.deepToString(reading.board())));
            require(reading.layout().tubes().stream().allMatch(BoardVision.Tube::neon), "Mark white-outlined tubes");
            require(Arrays.deepEquals(expected, frame.read(reading.layout()).board()), "Reuse white-outlined layout");
            solve(expected, false, reading.layout().rules());
            solve(expected, true, reading.layout().rules());
        }
    }

    private static void ticketOverlay(BufferedImage source) {
        for (int centerX : new int[]{43, 85, 126}) {
            for (int rimY : new int[]{88, 142, 148, 155, 185, 193}) {
                checkTicketOverlay(source, centerX, rimY);
            }
        }
    }

    private static void checkTicketOverlay(BufferedImage source, int centerX, int rimY) {
        BufferedImage screen = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = screen.createGraphics();
        g.setColor(new Color(31, 31, 31));
        g.fillRect(0, 0, screen.getWidth(), screen.getHeight());
        g.drawImage(source, centerX - 39, rimY - 9, centerX + 273, rimY + 462, 74, 285, 386, 756, null);
        g.dispose();
        drawCounters(source, screen);
        BoardVision frame = vision(screen);
        BoardVision.Reading read = frame.read(null);
        require(read != null && read.layout().hud() != null && Arrays.deepEquals(read.board(), SAMPLE),
                "Read board under ticket at x=" + centerX + " y=" + rimY + " " + (read == null ? "null" : Arrays.deepToString(read.board())));
        require(Arrays.deepEquals(frame.read(read.layout()).board(), SAMPLE), "Verify under ticket");
        for (BoardVision.Tube tube : read.layout().tubes()) {
            int tap = read.layout().hud().tapY(tube);
            require(tap >= 0 && !read.layout().hud().covers(tube.tapX(), tap), "Tap clear of ticket");
        }
    }

    private static void drawCounters(BufferedImage source, BufferedImage screen) {
        // Composite the game's coin and ticket HUD over the translated tubes.
        for (int y = 136; y < 212; y++) {
            for (int x = 21; x < 146; x++) {
                int px = source.getRGB(x, y);
                if (Math.max((px >> 16) & 255, Math.max((px >> 8) & 255, px & 255)) > 48) screen.setRGB(x, y, px);
            }
        }
    }

    private static void deepHidden(BufferedImage input, int height) {
        for (double scale : new double[]{1, 0.84, 0.7}) {
            BoardVision frame = vision(scaled(input, height, scale));
            BoardVision.Reading reading = frame.read(null);
            require(reading != null, "Read Adventure 2-2-1 at scale " + scale);
            int[][] expected = {{-1,-1,-1,0},{-1,-1,-1,1},{-1,-1,-1,2},{-1,-1,-1,0},
                    {-1,-1,-1,3},{-1,-1,-1,4},{-1,-1,-1,5},{},{}};
            require(Arrays.deepEquals(expected, reading.board()), "Read all layers " + Arrays.deepToString(reading.board()));
            require(reading.layout().locked().size() == 1, "Exclude locked tube");
            require(Solver.solve(expected, true, reading.layout().rules()) != null, "Find first reveal");
            if (scale == 1) {
                for (boolean group : new boolean[]{false,true}) {
                    for (boolean revealRun : new boolean[]{false,true}) {
                        playLayers(expected, reading.layout().rules().capacities(), group, revealRun);
                    }
                }
            }
        }
    }

    private static void playLayers(int[][] initial, int[] capacities, boolean group, boolean revealRun) {
        // One feasible assignment of the 21 colors that cannot be seen in the photo.
        int[][] underneath = {{6,0,0},{1,1,1},{2,2,2},{6,6,6},{3,3,3},{4,4,4},{5,5,5}};
        int[][] board = initial;
        for (int decision = 0; decision < 35; decision++) {
            int hidden = 0;
            int[] totals = new int[7];
            boolean[] sealed = new boolean[board.length];
            for (int i = 0; i < board.length; i++) {
                int[] tube = board[i];
                for (int ball : tube) {
                    if (ball == Solver.UNKNOWN) hidden++;
                    else totals[ball]++;
                }
                sealed[i] = tube.length == capacities[i] && tube[0] >= 0
                        && Arrays.stream(tube).allMatch(ball -> ball == tube[0]);
            }
            Solver.Rules rules = new Solver.Rules(capacities, totals, hidden, sealed);
            if (rules.solved(board)) return;
            List<Solver.Move> plan = Solver.solve(board, group, rules);
            require(plan != null, "Plan through multiple hidden layers");
            for (Solver.Move move : plan) {
                int from = move.from(), to = move.to();
                require(!sealed[from] && board[from].length > 0 && board[to].length < capacities[to]
                        && (board[to].length == 0 || board[from][board[from].length-1] == board[to][board[to].length-1]),
                        "Legal layered move");
                int[][] next = Solver.apply(board, move, group, capacities[to]);
                board = next;
                if (Solver.exposesUnknown(next, from)) {
                    board = next.clone();
                    board[from] = next[from].clone();
                    int j = board[from].length - 1;
                    int revealed = underneath[from][j];
                    board[from][j] = revealed;
                    while (revealRun && j > 0 && board[from][j-1] == Solver.UNKNOWN && underneath[from][j-1] == revealed)
                        board[from][--j] = revealed;
                    require(Solver.matchesMove(next, board, from), "Verify consecutive revealed slots");
                    break;
                }
            }
        }
        throw new AssertionError("Did not finish multi-layer simulation");
    }

    private static void denseRows(BufferedImage input, int height, int rows) {
        BufferedImage img = new BufferedImage(BoardVision.WIDTH, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(31, 31, 31));
        g.fillRect(0, 0, img.getWidth(), height);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        int columns = 7, count = rows * columns;
        // Compose a dense board using full-resolution glass and ball crops from the device.
        for (int i = 0; i < count; i++) {
            int type = i >= count - 3 ? 7 + i - (count - 3) : i % 7;
            int sx = 148 + (type % 5) * 156, sy = type < 5 ? 589 : 1082;
            int x = 17 + i % columns * 61, y = 137 + i / columns * 145;
            g.drawImage(input, x, y, x + 44, y + 126, sx - 74, sy - 2, sx + 74, sy + 418, null);
            if (type < 7) {
                for (int slot = 0; slot < 4; slot++) {
                    int color = type;
                    if (slot < 2) color = ((i + 1) % (count - 3)) % 7;
                    int bx = 148 + color % 5 * 156, by = (color < 5 ? 589 : 1082) + 84;
                    int cy = y + 26 + slot * 28;
                    g.drawImage(input, x + 10, cy - 12, x + 34, cy + 12,
                            bx - 40, by - 40, bx + 40, by + 40, null);
                    if (rows == 5) {
                        // Give each stack a distinct color while preserving the same solvable shuffle.
                        int id = slot < 2 ? (i + 1) % (count - 3) : i;
                        g.setColor(id == 31 ? Color.WHITE : new Color(88 + 50 * (id % 4),
                                88 + 50 * (id / 4 % 4), 88 + 100 * (id / 16)));
                        g.fillOval(x + 10, cy - 12, 24, 24);
                    }
                }
            }
        }
        g.dispose();
        BoardVision frame = vision(img);
        BoardVision.Reading r = frame.read(null);
        require(r != null && r.board().length == count-1 && r.layout().locked().size() == 1,
                "Read " + rows + " rows including the locked tube");
        require(r.layout().rules().hidden() == 0 && Arrays.stream(r.layout().rules().totals()).sum() == 4*(count-3),
                "Count every ball on the dense board");
        if (rows == 5) {
            require(r.layout().palette().size() == count - 3
                    && Arrays.stream(r.layout().rules().totals()).allMatch(n -> n == 4),
                    "Keep all 32 generated colors distinct");
        }
        require(Arrays.deepEquals(r.board(), frame.read(r.layout()).board()), "Verify dense board");
        solve(r.board(), true, r.layout().rules());
        solve(r.board(), false, r.layout().rules());
    }

    private static void adventure(BufferedImage input, int height) {
        for (double scale : new double[]{1, 0.84, 0.7}) {
            BoardVision frame = vision(scaled(input, height, scale));
            BoardVision.Reading reading = frame.read(null);
            require(reading != null, "Read Adventure at scale " + scale);
            Solver.Rules rules = reading.layout().rules();
            require(Arrays.equals(rules.capacities(), new int[]{4,4,4,3,2,1}), "Adventure capacities "
                    + Arrays.toString(rules.capacities()));
            int[][] expected = {{0,1,0,2},{},{},{0,0,2},{1,3},{2}};
            require(Arrays.deepEquals(expected, reading.board()), "Adventure colors " + Arrays.deepToString(reading.board()));
            require(reading.layout().locked().size() == 1, "Skip locked Adventure tube");
            require(Arrays.deepEquals(expected, frame.read(reading.layout()).board()), "Verify Adventure frame");
            solve(expected, true, rules);
            solve(expected, false, rules);
        }
    }

    private static void tallAndHidden(BufferedImage tall, BufferedImage hidden, int height) {
        for (double scale : new double[]{1, 0.84, 0.7}) {
            BoardVision frame = vision(scaled(tall, height, scale));
            BoardVision.Reading reading = frame.read(null);
            require(reading != null, "Read tall tubes at " + scale);
            int[][] expected = {{0,0,0,0,0,0},{1,1,1,1,1,1,1,1},{0,2},{0,2},{3,3,3,3,3,3,3,3},{2,2,2,2,2,2}};
            if (scale == 1) {
                BufferedImage source = scaled(tall, height, 1);
                BufferedImage overlap = new BufferedImage(source.getWidth(), height, BufferedImage.TYPE_INT_RGB);
                Graphics2D g = overlap.createGraphics();
                g.drawImage(source, 0, 62, 460, 416, 0, 338, 460, 692, null);
                g.dispose();
                drawCounters(source, overlap);
                BoardVision view = vision(overlap);
                BoardVision.Reading withTicket = view.read(null);
                require(withTicket != null && Arrays.deepEquals(expected, withTicket.board()),
                        "Eight-slot tube with top purple ball behind ticket");
                require(Arrays.deepEquals(expected, view.read(withTicket.layout()).board()), "Verify tall board under ticket");
                solve(withTicket.board(), true, withTicket.layout().rules());
            }
            require(Arrays.deepEquals(expected, reading.board()), "All eight slots " + Arrays.deepToString(reading.board()));
            require(reading.layout().locked().size() == 1, "Tall locked tube");
            solve(expected, true, reading.layout().rules());
            solve(expected, false, reading.layout().rules());

            frame = vision(scaled(hidden, height, scale));
            reading = frame.read(null);
            require(reading != null, "Read hidden board at " + scale);
            int[][] mystery = {{-1,0},{-1,1},{-1,2},{-1,3},{-1,4},{}};
            require(Arrays.deepEquals(mystery, reading.board()), "Hidden colors " + Arrays.deepToString(reading.board()));
            require(Arrays.deepEquals(mystery, frame.read(reading.layout()).board()), "Verify hidden frame");
            if (scale == 1) {
                permutations(mystery, new int[]{0,1,2,3,4}, 0, reading.layout().rules().capacities());
                BufferedImage original = scaled(hidden, height, scale);
                BufferedImage revealed = scaled(hidden, height, scale);
                Graphics2D g = revealed.createGraphics();
                // Transfer the red top to the one-slot buffer and uncover purple below it.
                g.drawImage(original, 344, 529, 379, 564, 15, 489, 50, 524, null);
                g.drawImage(original, 15, 529, 50, 564, 81, 489, 116, 524, null);
                g.setColor(new Color(31, 31, 31));
                g.fillRect(15, 489, 35, 35);
                g.dispose();
                BoardVision.Reading next = vision(revealed).read(reading.layout());
                int[][] expectedMove = Solver.apply(mystery, new Solver.Move(0, 5), true, 1);
                require(next != null && next.layout().rules().hidden() == 4
                        && next.board()[0][0] == 1 && Solver.matchesMove(expectedMove, next.board(), 0),
                        "Read the newly exposed color and verify the transfer");
            }
        }
    }

    private static void permutations(int[][] start, int[] colors, int index, int[] capacities) {
        if (index < colors.length) {
            for (int j = index; j < colors.length; j++) {
                int tmp = colors[index]; colors[index] = colors[j]; colors[j] = tmp;
                permutations(start, colors, index + 1, capacities);
                colors[j] = colors[index]; colors[index] = tmp;
            }
            return;
        }
        for (boolean group : new boolean[]{true,false}) {
            int[][] board = start;
            boolean finished = false;
            for (int reveal = 0; reveal <= 5; reveal++) {
                int[] counts = new int[5];
                int remaining = 0;
                boolean[] sealed = new boolean[board.length];
                for (int i = 0; i < board.length; i++) {
                    for (int color : board[i]) {
                        if (color < 0) remaining++;
                        else counts[color]++;
                    }
                    sealed[i] = board[i].length == 2 && board[i][0] >= 0 && board[i][0] == board[i][1];
                }
                Solver.Rules rules = new Solver.Rules(capacities, counts, remaining, sealed);
                if (remaining == 0 && rules.solved(board)) {
                    finished = true;
                    break;
                }
                List<Solver.Move> path = Solver.solve(board, group, rules);
                require(path != null, "Reveal plan " + Arrays.toString(colors));
                for (Solver.Move move : path) {
                    int from = move.from(), to = move.to();
                    require(board[from].length > 0 && board[from][board[from].length-1] >= 0
                            && board[to].length < capacities[to] && (board[to].length == 0
                            || board[to][board[to].length-1] == board[from][board[from].length-1]), "Legal reveal move");
                    board = Solver.apply(board, move, group, capacities[to]);
                    if (Solver.exposesUnknown(board, from)) {
                        int[][] actual = board.clone();
                        actual[from] = board[from].clone();
                        actual[from][0] = colors[from];
                        require(Solver.matchesMove(board, actual, from), "Accept observed reveal");
                        board = actual;
                    }
                }
                if (remaining == 0) finished = rules.solved(board);
            }
            require(finished, "Finish after last reveal");
        }
    }

    private static BufferedImage scaled(BufferedImage input, int height, double scale) {
        int width = BoardVision.WIDTH;
        BufferedImage copy = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D painter = copy.createGraphics();
        painter.setColor(new Color(31, 31, 31));
        painter.fillRect(0, 0, width, height);
        painter.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        int w = (int) Math.round(scale * width);
        int h = (int) Math.round(scale * height);
        painter.drawImage(input, (width - w) / 2, (height - h) / 2, w, h, null);
        painter.dispose();
        return copy;
    }

    private static BoardVision vision(BufferedImage image) {
        return new BoardVision(image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth()),
                image.getHeight());
    }

    private static void testMovement(BufferedImage image, BoardVision.Reading initial) {
        int[][] next = Solver.apply(initial.board(), new Solver.Move(0, 5), false, 4);
        BoardVision.Tube source = initial.layout().tubes().get(0);
        BoardVision.Tube destination = initial.layout().tubes().get(5);
        BoardVision.Tube empty = initial.layout().tubes().get(6);
        int sourceY = (int) Math.round(source.y() + 43 * source.scale());
        int destinationY = (int) Math.round(destination.y() + 181 * destination.scale());
        int emptyY = (int) Math.round(empty.y() + 43 * empty.scale());
        BufferedImage orange = image.getSubimage(source.tapX() - 13, sourceY - 12, 26, 24);
        BufferedImage blank = image.getSubimage(empty.tapX() - 13, emptyY - 12, 26, 24);
        Graphics2D painter = image.createGraphics();
        painter.drawImage(orange, destination.tapX() - 13, destinationY - 12, null);
        painter.drawImage(blank, source.tapX() - 13, sourceY - 12, null);
        painter.dispose();
        BoardVision.Reading moved = vision(image).read(initial.layout());
        require(moved != null && Arrays.deepEquals(next, moved.board()), "Verify a changed board using the same palette");
    }

    private static void solve(int[][] initial, boolean group, Solver.Rules rules) {
        List<Solver.Move> moves = Solver.solve(initial, group, rules);
        require(moves != null && !moves.isEmpty(), "Find solution");
        int[][] board = initial;
        for (Solver.Move move : moves) {
            int capacity = rules.capacities()[move.to()];
            int[] source = board[move.from()];
            int[] destination = board[move.to()];
            require(source.length > 0 && destination.length < capacity
                    && (destination.length == 0 || destination[destination.length - 1] == source[source.length - 1]),
                    "Legal move");
            board = Solver.apply(board, move, group, capacity);
        }
        require(rules.solved(board), "Solve board");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
