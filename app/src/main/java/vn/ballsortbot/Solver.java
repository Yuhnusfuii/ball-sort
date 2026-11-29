package vn.ballsortbot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class Solver {
    static final int UNKNOWN = -1;
    record Move(int from, int to) {}
    private enum Destination { PURE_MERGE, OTHER_MERGE, ANY_MERGE, EMPTY }

    private final Map<String, Integer> visited = new HashMap<>();
    private final List<Move> path = new ArrayList<>();
    private long deadline = System.nanoTime() + 2_500_000_000L;
    private int depthLimit = 180;
    private final int visitedLimit;
    private final boolean group;
    private final Rules rules;

    private Solver(boolean group, Rules rules) {
        int slots = Arrays.stream(rules.capacities).sum();
        int estimatedBytesPerState = 112 + 2 * (slots + 2 * rules.capacities.length);
        this.visitedLimit = Math.min(220_000, 24_000_000 / estimatedBytesPerState);
        this.group = group;
        this.rules = rules;
    }

    record Rules(int[] capacities, int[] totals, int hidden, boolean[] sealed) {
        boolean complete(int[] tube, int index) {
            if (hidden > 0) return sealed[index];
            if (tube.length == 0 || tube.length != capacities[index] || topRun(tube) != tube.length) return false;
            int total = totals[tube[0]];
            if (total == tube.length) return true;
            if (total % tube.length != 0) return false;
            for (int capacity : capacities) {
                if (capacity != tube.length) return false;
            }
            return true;
        }

        boolean solved(int[][] board) {
            if (hidden > 0) return false;
            for (int i = 0; i < board.length; i++) {
                if (board[i].length != 0 && !complete(board[i], i)) return false;
            }
            return true;
        }
    }

    static List<Move> solve(int[][] board, boolean group, Rules rules) {
        Solver search = new Solver(group, rules);
        search.depthLimit = Math.max(180, Arrays.stream(rules.capacities).sum() * 3);
        if (rules.hidden > 0) {
            Move direct = search.preferredReveal(board);
            if (direct != null) return List.of(direct);
            // Search for the shortest visible sequence that uncovers one ball.
            for (int depth = 1; depth <= 180 && System.nanoTime() < search.deadline; depth++) {
                search.depthLimit = depth;
                search.visited.clear();
                if (search.visit(board, 0)) return search.path;
            }
            return null;
        }
        if (!search.visit(board, 0)) return null;
        List<Move> best = new ArrayList<>(search.path);
        int minimum = search.remainingMoves(board);
        search.deadline = Math.min(search.deadline, System.nanoTime() + 90_000_000L);
        while (best.size() > minimum && System.nanoTime() < search.deadline) {
            search.depthLimit = best.size() - 1;
            search.path.clear();
            search.visited.clear();
            if (!search.visit(board, 0)) break;
            best = new ArrayList<>(search.path);
        }
        return best;
    }

    private Move preferredReveal(int[][] board) {
        int bestScore = Integer.MIN_VALUE;
        Move best = null;
        for (int from = 0; from < board.length; from++) {
            int[] src = board[from];
            if (src.length < 2 || rules.complete(src, from)) continue;
            int run = topRun(src);
            int hiddenIndex = src.length - run - 1;
            if (hiddenIndex < 0 || src[hiddenIndex] != UNKNOWN || (!group && run != 1)) continue;
            int color = src[src.length - 1];
            int matchingTops = 0;
            for (int[] tube : board) {
                if (tube.length > 0 && tube[tube.length - 1] == color) matchingTops++;
            }
            for (int to = 0; to < board.length; to++) {
                int[] dest = board[to];
                if (from == to || rules.capacities[to] - dest.length < run) continue;
                if (dest.length > 0 && dest[dest.length - 1] != color) continue;
                // Keep empty tubes available and avoid stacking onto another
                // unknown when the same color has a clear destination.
                int score = 3 * matchingTops - hiddenIndex;
                if (dest.length > 0) {
                    score += 30;
                    if (topRun(dest) == dest.length) score += 20;
                }
                if (score > bestScore) {
                    bestScore = score;
                    best = new Move(from, to);
                }
            }
        }
        return best;
    }

    private int remainingMoves(int[][] board) {
        int runs = 0, buriedBalls = 0;
        for (int[] tube : board) {
            if (tube.length == 0) continue;
            runs++;
            boolean mixed = false;
            for (int i = 1; i < tube.length; i++) {
                if (tube[i] != tube[i - 1]) {
                    runs++;
                    mixed = true;
                }
                if (mixed) buriedBalls++;
            }
        }
        // Each move merges at most two color runs. In single-ball mode every
        // ball above the bottom run must also move at least once.
        int finalRuns = rules.totals.length;
        for (int total : rules.totals) finalRuns += Math.max(0, total / rules.capacities[0] - 1);
        return Math.max(runs - finalRuns, group ? 0 : buriedBalls);
    }

    private static int topRun(int[] tube) {
        int index = tube.length - 1;
        while (index > 0 && tube[index - 1] == tube[tube.length - 1]) index--;
        return tube.length - index;
    }

    static int[][] apply(int[][] board, Move move, boolean group, int capacity) {
        int[] from = board[move.from], to = board[move.to];
        int count = group ? Math.min(topRun(from), capacity - to.length) : 1;
        int[][] next = board.clone();
        next[move.from] = Arrays.copyOf(from, from.length - count);
        next[move.to] = Arrays.copyOf(to, to.length + count);
        Arrays.fill(next[move.to], to.length, to.length + count, from[from.length - 1]);
        return next;
    }

    private boolean visit(int[][] board, int depth) {
        if (rules.solved(board)) return true;
        if (depth >= depthLimit || visited.size() >= visitedLimit || System.nanoTime() >= deadline
                || Thread.currentThread().isInterrupted()) return false;
        if (rules.hidden == 0 && depthLimit < 180 && depth + remainingMoves(board) > depthLimit) return false;
        String key = key(board);
        Integer previous = visited.get(key);
        if (previous != null && previous <= depth) return false;
        visited.put(key, depth);
        // On large boards finish compatible stacks first, leaving more working
        // space for mixed tubes. Still search all remaining legal moves.
        boolean prioritize = rules.hidden == 0 && board.length >= 12;
        return (prioritize && tryMoves(board, depth, Destination.PURE_MERGE))
                || tryMoves(board, depth, prioritize ? Destination.OTHER_MERGE : Destination.ANY_MERGE)
                || tryMoves(board, depth, Destination.EMPTY);
    }

    private boolean tryMoves(int[][] board, int depth, Destination kind) {
        boolean emptyDestination = kind == Destination.EMPTY;
        for (int from = 0; from < board.length; from++) {
            int[] source = board[from];
            if (source.length == 0 || rules.complete(source, from)) continue;

            BitSet triedEmptySizes = new BitSet();
            for (int to = 0; to < board.length; to++) {
                int[] destination = board[to];
                if (to == from || destination.length == rules.capacities[to] || emptyDestination != (destination.length == 0)) continue;
                if (emptyDestination && topRun(source) == source.length && rules.capacities[from] == rules.capacities[to]) continue;
                if (!emptyDestination && destination[destination.length - 1] != source[source.length - 1]) continue;
                if (kind == Destination.PURE_MERGE || kind == Destination.OTHER_MERGE) {
                    boolean joinsPureStack = topRun(destination) == destination.length
                            && topRun(source) <= rules.capacities[to] - destination.length;
                    if (joinsPureStack != (kind == Destination.PURE_MERGE)) continue;
                }
                if (emptyDestination) {
                    if (triedEmptySizes.get(rules.capacities[to])) continue;
                    triedEmptySizes.set(rules.capacities[to]);
                }
                Move move = new Move(from, to);
                path.add(move);
                int[][] next = apply(board, move, group, rules.capacities[to]);
                if (exposesUnknown(next, from) || visit(next, depth + 1)) return true;
                path.remove(path.size() - 1);
            }
        }
        return false;
    }

    static boolean exposesUnknown(int[][] board, int from) {
        return board != null && board[from].length > 0 && board[from][board[from].length - 1] == UNKNOWN;
    }

    static boolean matchesMove(int[][] expected, int[][] actual, int from) {
        if (expected == null || actual == null || actual.length != expected.length) return false;
        if (!exposesUnknown(expected, from)) return Arrays.deepEquals(expected, actual);
        for (int i = 0; i < expected.length; i++) {
            if (expected[i].length != actual[i].length) return false;
            boolean exposed = i == from;
            for (int j = expected[i].length - 1; j >= 0; j--) {
                if (exposed && expected[i][j] == UNKNOWN && actual[i][j] >= 0) continue;
                if (i == from && j == expected[i].length - 1) return false;
                exposed = false;
                if (actual[i][j] != expected[i][j]) return false;
            }
        }
        return true;
    }

    private String key(int[][] board) {
        String[] codes = new String[board.length];
        for (int i = 0; i < board.length; i++) {
            StringBuilder code = new StringBuilder().append((char) rules.capacities[i]);
            for (int color : board[i]) code.append((char) (color + 2));
            codes[i] = code.toString();
        }
        Arrays.sort(codes);
        return String.join("\0", codes);
    }
}
