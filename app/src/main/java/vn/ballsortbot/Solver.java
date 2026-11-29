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

    private final Map<String, Integer> visited = new HashMap<>();
    private final List<Move> path = new ArrayList<>();
    private long deadline = System.nanoTime() + 2_500_000_000L;
    private int depthLimit = 180;
    private final boolean group;
    private final Rules rules;

    private Solver(boolean group, Rules rules) {
        this.group = group;
        this.rules = rules;
    }

    record Rules(int[] capacities, int[] totals, int hidden, boolean[] sealed) {
        boolean complete(int[] tube, int index) {
            if (hidden > 0) return sealed[index];
            return tube.length > 0 && tube.length == capacities[index]
                    && tube.length == totals[tube[0]] && topRun(tube) == tube.length;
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
        if (rules.hidden > 0) {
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
            if (rules.hidden > 0) {
            // Search for the shortest visible sequence that uncovers one ball.
            for (int depth = 1; depth <= 180 && System.nanoTime() < search.deadline; depth++) {
                search.depthLimit = depth;
                search.visited.clear();
                if (search.visit(board, 0)) return search.path;
            }
            return null;
        }
        if (!search.visit(board, 0)) break;
            best = new ArrayList<>(search.path);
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
        return Math.max(runs - rules.totals.length, group ? 0 : buriedBalls);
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
        if (depth >= depthLimit || visited.size() >= 220_000 || System.nanoTime() >= deadline
                || Thread.currentThread().isInterrupted()) return false;
        if (rules.hidden == 0 && depthLimit < 180 && depth + remainingMoves(board) > depthLimit) return false;
        String key = key(board);
        Integer previous = visited.get(key);
        if (previous != null && previous <= depth) return false;
        visited.put(key, depth);
        return tryMoves(board, depth, false) || tryMoves(board, depth, true);
    }

    private boolean tryMoves(int[][] board, int depth, boolean emptyDestination) {
        for (int from = 0; from < board.length; from++) {
            int[] source = board[from];
            if (source.length == 0 || rules.complete(source, from)) continue;

            BitSet triedEmptySizes = new BitSet();
            for (int to = 0; to < board.length; to++) {
                int[] destination = board[to];
                if (to == from || destination.length == rules.capacities[to] || emptyDestination != (destination.length == 0)) continue;
                if (emptyDestination && topRun(source) == source.length && rules.capacities[from] == rules.capacities[to]) continue;
                if (!emptyDestination && destination[destination.length - 1] != source[source.length - 1]) continue;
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
            for (int j = 0; j < expected[i].length; j++) {
                if (i == from && j == expected[i].length - 1) {
                    if (actual[i][j] == UNKNOWN) return false;
                } else if (actual[i][j] != expected[i][j]) return false;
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
        return String.join("|", codes);
    }
}
