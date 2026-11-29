package vn.ballsortbot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class Solver {
    record Move(int from, int to) {}

    private final Map<String, Integer> visited = new HashMap<>();
    private final List<Move> path = new ArrayList<>();
    private final long deadline = System.nanoTime() + 2_500_000_000L;
    private final boolean group;

    private Solver(boolean group) {
        this.group = group;
    }

    static List<Move> solve(int[][] board, boolean group) {
        Solver search = new Solver(group);
        return search.visit(board, 0) ? search.path : null;
    }

    static boolean isSolved(int[][] board) {
        for (int[] tube : board) {
            if (tube.length != 0 && !isComplete(tube)) return false;
        }
        return true;
    }

    private static boolean isComplete(int[] tube) {
        return tube.length == 4 && topRun(tube) == 4;
    }

    private static int topRun(int[] tube) {
        int index = tube.length - 1;
        while (index > 0 && tube[index - 1] == tube[tube.length - 1]) index--;
        return tube.length - index;
    }

    static int[][] apply(int[][] board, Move move, boolean group) {
        int[] from = board[move.from], to = board[move.to];
        int count = group ? Math.min(topRun(from), 4 - to.length) : 1;
        int[][] next = board.clone();
        next[move.from] = Arrays.copyOf(from, from.length - count);
        next[move.to] = Arrays.copyOf(to, to.length + count);
        Arrays.fill(next[move.to], to.length, to.length + count, from[from.length - 1]);
        return next;
    }

    private boolean visit(int[][] board, int depth) {
        if (isSolved(board)) return true;
        if (depth == 180 || visited.size() >= 220_000 || System.nanoTime() >= deadline
                || Thread.currentThread().isInterrupted()) return false;
        String key = key(board);
        Integer previous = visited.get(key);
        if (previous != null && previous <= depth) return false;
        visited.put(key, depth);
        return tryMoves(board, depth, false) || tryMoves(board, depth, true);
    }

    private boolean tryMoves(int[][] board, int depth, boolean emptyDestination) {
        for (int from = 0; from < board.length; from++) {
            int[] source = board[from];
            if (source.length == 0 || isComplete(source)) continue;
            for (int to = 0; to < board.length; to++) {
                int[] destination = board[to];
                if (to == from || destination.length == 4 || emptyDestination != (destination.length == 0)) continue;
                if (emptyDestination && topRun(source) == source.length) continue;
                if (!emptyDestination && destination[destination.length - 1] != source[source.length - 1]) continue;
                Move move = new Move(from, to);
                path.add(move);
                if (visit(apply(board, move, group), depth + 1)) return true;
                path.remove(path.size() - 1);
                if (emptyDestination) break;
            }
        }
        return false;
    }

    private static String key(int[][] board) {
        int[] codes = new int[board.length];
        for (int i = 0; i < board.length; i++) {
            for (int color : board[i]) codes[i] = codes[i] * 32 + color + 1;
        }
        Arrays.sort(codes);
        return Arrays.toString(codes);
    }
}
