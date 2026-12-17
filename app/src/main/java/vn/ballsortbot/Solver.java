package vn.ballsortbot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

final class Solver {
    static final int UNKNOWN = -1;
    private static final long SOLVE_DEADLINE_NS = 2_200_000_000L;
    private static final int MAX_TABLE_POW2 = 18;

    record Move(int from, int to) {}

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

    /** Open-addressed 128-bit board-hash transposition table to avoid per-state String/HashMap allocation. */
    private static final class FastBoardSet {
        private long[] k1;
        private long[] k2;
        private int[] depths;
        private int mask;
        private int size;

        FastBoardSet(int initialPow2) {
            int cap = 1 << initialPow2;
            k1 = new long[cap];
            k2 = new long[cap];
            depths = new int[cap];
            Arrays.fill(depths, -1);
            mask = cap - 1;
        }

        boolean visit(long h1, long h2, int depth) {
            if ((size + 1) * 10 >= k1.length * 7) {
                if (k1.length >= (1 << MAX_TABLE_POW2)) return false;
                rehash();
            }
            int idx = (int) (h1 ^ (h1 >>> 32)) & mask;
            while (depths[idx] != -1) {
                if (k1[idx] == h1 && k2[idx] == h2) {
                    if (depths[idx] <= depth) return false;
                    depths[idx] = depth;
                    return true;
                }
                idx = (idx + 1) & mask;
            }
            k1[idx] = h1;
            k2[idx] = h2;
            depths[idx] = depth;
            size++;
            return true;
        }

        private void rehash() {
            int newCap = k1.length << 1;
            long[] nk1 = new long[newCap];
            long[] nk2 = new long[newCap];
            int[] nd = new int[newCap];
            Arrays.fill(nd, -1);
            int nMask = newCap - 1;
            for (int i = 0; i < k1.length; i++) {
                if (depths[i] == -1) continue;
                int idx = (int) (k1[i] ^ (k1[i] >>> 32)) & nMask;
                while (nd[idx] != -1) idx = (idx + 1) & nMask;
                nk1[idx] = k1[i];
                nk2[idx] = k2[i];
                nd[idx] = depths[i];
            }
            k1 = nk1;
            k2 = nk2;
            depths = nd;
            mask = nMask;
        }
    }

    private final boolean group;
    private final Rules rules;
    private final boolean uniformCaps;
    private final int finalRuns;
    private final int maxNodes;
    private final int depthLimit;
    private final long deadline;
    private final long[] tubeBuf;
    private final long[] hashPair = new long[2];

    private Solver(boolean group, Rules rules) {
        this.group = group;
        this.rules = rules;
        int n = rules.capacities.length;
        int cap0 = n > 0 ? rules.capacities[0] : 4;
        boolean sameCap = true;
        int minCap = Integer.MAX_VALUE;
        int totalSlots = 0;
        for (int c : rules.capacities) {
            totalSlots += c;
            if (c != cap0) sameCap = false;
            if (c < minCap) minCap = c;
        }
        this.uniformCaps = sameCap;
        if (minCap <= 0) minCap = 4;
        int idealRuns = rules.totals.length;
        for (int total : rules.totals) {
            idealRuns += Math.max(0, (total + minCap - 1) / minCap - 1);
        }
        this.finalRuns = idealRuns;
        int estBytesPerNode = 120 + 6 * n + 4 * cap0;
        this.maxNodes = Math.min(160_000, Math.max(4_096, 28_000_000 / estBytesPerNode));
        this.depthLimit = Math.max(180, totalSlots * 4);
        this.deadline = System.nanoTime() + SOLVE_DEADLINE_NS;
        this.tubeBuf = new long[n];
    }

    static List<Move> solve(int[][] board, boolean group, Rules rules) {
        if (rules.solved(board)) return List.of();
        Solver solver = new Solver(group, rules);
        if (rules.hidden > 0) {
            Move direct = solver.preferredReveal(board);
            if (direct != null) return List.of(direct);
        }
        return solver.searchBestFirst(board);
    }

    private List<Move> searchBestFirst(int[][] start) {
        boolean revealMode = rules.hidden > 0;
        int n = start.length;
        FastBoardSet visited = new FastBoardSet(14);
        ArrayList<int[][]> boards = new ArrayList<>(1024);
        int[] parent = new int[maxNodes];
        short[] moveFrom = new short[maxNodes];
        short[] moveTo = new short[maxNodes];
        int[] nodeDepth = new int[maxNodes];
        int[] nodeScore = new int[maxNodes];
        int[] heap = new int[maxNodes];
        int heapSize = 0;

        boards.add(start);
        parent[0] = -1;
        nodeDepth[0] = 0;
        nodeScore[0] = score(start, 0, revealMode);
        heap[heapSize++] = 0;
        hashBoard(start);
        visited.visit(hashPair[0], hashPair[1], 0);

        BitSet triedEmpty = new BitSet();
        int expansions = 0;

        while (heapSize > 0 && boards.size() < maxNodes - 2) {
            if ((expansions++ & 127) == 0 && (System.nanoTime() >= deadline || Thread.currentThread().isInterrupted())) {
                return null;
            }
            int curIdx = heap[0];
            heap[0] = heap[--heapSize];
            siftDown(heap, heapSize, nodeScore, 0);

            int[][] board = boards.get(curIdx);
            int depth = nodeDepth[curIdx];
            if (!revealMode && rules.solved(board)) {
                return reconstruct(curIdx, parent, moveFrom, moveTo);
            }
            if (depth >= depthLimit) continue;

            if (!revealMode && uniformCaps) {
                Move dominant = findDominantMove(board);
                if (dominant != null) {
                    int nextDepth = depth + 1;
                    int[][] next = apply(board, dominant, group, rules.capacities[dominant.to]);
                    int childIdx = boards.size();
                    boards.add(next);
                    parent[childIdx] = curIdx;
                    moveFrom[childIdx] = (short) dominant.from;
                    moveTo[childIdx] = (short) dominant.to;
                    if (rules.solved(next)) {
                        return reconstruct(childIdx, parent, moveFrom, moveTo);
                    }
                    hashBoard(next);
                    if (visited.visit(hashPair[0], hashPair[1], nextDepth)) {
                        nodeDepth[childIdx] = nextDepth;
                        nodeScore[childIdx] = score(next, nextDepth, false);
                        heap[heapSize] = childIdx;
                        siftUp(heap, nodeScore, heapSize++);
                    }
                    continue;
                }
            }

            for (int from = 0; from < n; from++) {
                int[] src = board[from];
                if (src.length == 0 || rules.complete(src, from)) continue;
                int srcTop = src[src.length - 1];
                if (srcTop < 0) continue;
                int srcRun = topRun(src);
                boolean srcPure = srcRun == src.length;
                triedEmpty.clear();

                for (int to = 0; to < n; to++) {
                    if (to == from) continue;
                    int[] dst = board[to];
                    int capTo = rules.capacities[to];
                    if (dst.length == capTo) continue;
                    if (dst.length == 0) {
                        if (srcPure && rules.capacities[from] == capTo) continue;
                        if (triedEmpty.get(capTo)) continue;
                        triedEmpty.set(capTo);
                    } else {
                        if (dst[dst.length - 1] != srcTop) continue;
                        if (!revealMode && srcPure && topRun(dst) == dst.length && rules.capacities[from] == capTo) {
                            if (src.length > dst.length || (src.length == dst.length && from > to)) continue;
                        }
                    }

                    int nextDepth = depth + 1;
                    int[][] next = apply(board, new Move(from, to), group, capTo);
                    boolean goal = revealMode ? exposesUnknown(next, from) : rules.solved(next);
                    if (goal) {
                        int winIdx = boards.size();
                        boards.add(next);
                        parent[winIdx] = curIdx;
                        moveFrom[winIdx] = (short) from;
                        moveTo[winIdx] = (short) to;
                        return reconstruct(winIdx, parent, moveFrom, moveTo);
                    }

                    hashBoard(next);
                    if (!visited.visit(hashPair[0], hashPair[1], nextDepth)) continue;

                    int childIdx = boards.size();
                    boards.add(next);
                    parent[childIdx] = curIdx;
                    moveFrom[childIdx] = (short) from;
                    moveTo[childIdx] = (short) to;
                    nodeDepth[childIdx] = nextDepth;
                    nodeScore[childIdx] = score(next, nextDepth, revealMode);
                    heap[heapSize] = childIdx;
                    siftUp(heap, nodeScore, heapSize++);
                    if (boards.size() >= maxNodes - 2) return null;
                }
            }
        }
        return null;
    }

    /** Returns a strictly dominant merge on uniform-capacity full-info boards to skip redundant branching. */
    private Move findDominantMove(int[][] board) {
        for (int from = 0; from < board.length; from++) {
            int[] src = board[from];
            if (src.length == 0 || rules.complete(src, from)) continue;
            int srcTop = src[src.length - 1];
            int srcRun = topRun(src);
            boolean srcPure = srcRun == src.length;
            int moved = group ? srcRun : 1;
            for (int to = 0; to < board.length; to++) {
                if (to == from) continue;
                int[] dst = board[to];
                int capTo = rules.capacities[to];
                int space = capTo - dst.length;
                if (space <= 0 || dst.length == 0 || dst[dst.length - 1] != srcTop) continue;
                if (topRun(dst) != dst.length) continue;
                if (srcPure && moved <= space && (src.length < dst.length || (src.length == dst.length && from < to))) {
                    return new Move(from, to);
                }
                if (dst.length + Math.min(moved, space) == capTo) {
                    return new Move(from, to);
                }
            }
        }
        return null;
    }

    private int score(int[][] board, int depth, boolean revealMode) {
        return revealMode ? scoreHidden(board, depth) : scoreFull(board, depth);
    }

    private int scoreFull(int[][] board, int depth) {
        int runs = 0, mixed = 0, pureStacks = 0, empty = 0, complete = 0;
        int totalBalls = 0, bottomSum = 0, buried = 0;
        for (int i = 0; i < board.length; i++) {
            int[] tube = board[i];
            if (tube.length == 0) {
                empty++;
                continue;
            }
            totalBalls += tube.length;
            if (rules.complete(tube, i)) {
                complete++;
                runs++;
                bottomSum += tube.length;
                continue;
            }
            runs++;
            int bottom = 1;
            boolean isMixed = false;
            for (int j = 1; j < tube.length; j++) {
                if (tube[j] != tube[j - 1]) {
                    runs++;
                    isMixed = true;
                } else if (!isMixed) {
                    bottom++;
                }
                if (isMixed) buried++;
            }
            if (isMixed) mixed++;
            else pureStacks++;
            bottomSum += bottom;
        }
        int remainingToPlace = totalBalls - bottomSum;
        int h = Math.max(runs - finalRuns, group ? 0 : buried) * 16
                + remainingToPlace * 8
                + mixed * 10
                + pureStacks * 4
                - complete * 20
                - empty * 14;
        return depth + h * 16;
    }

    private int scoreHidden(int[][] board, int depth) {
        int minAbove = Integer.MAX_VALUE;
        int empty = 0, pure = 0, runs = 0;
        for (int[] tube : board) {
            if (tube.length == 0) {
                empty++;
                continue;
            }
            int lastUnknown = -1;
            for (int j = tube.length - 1; j >= 0; j--) {
                if (tube[j] == UNKNOWN) {
                    lastUnknown = j;
                    break;
                }
            }
            if (lastUnknown >= 0) {
                int aboveRuns = 0;
                for (int j = lastUnknown + 1; j < tube.length; j++) {
                    if (j == lastUnknown + 1 || tube[j] != tube[j - 1]) aboveRuns++;
                }
                int cost = aboveRuns * 4 + (tube.length - 1 - lastUnknown);
                if (cost < minAbove) minAbove = cost;
            } else if (topRun(tube) == tube.length) {
                pure++;
            }
            for (int j = 0; j < tube.length; j++) {
                if (tube[j] != UNKNOWN && (j == 0 || tube[j] != tube[j - 1])) runs++;
            }
        }
        int h = (minAbove == Integer.MAX_VALUE ? 0 : minAbove * 8) + runs * 2 - pure * 2 - empty * 4;
        return depth * 4 + h;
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

    private void hashBoard(int[][] board) {
        long h2 = 0x123456789abcdef0L;
        for (int i = 0; i < board.length; i++) {
            int[] tube = board[i];
            long th = mix64(((long) rules.capacities[i] << 16) ^ tube.length);
            for (int color : tube) th = mix64(th ^ (color + 0x517cc1b727220a95L));
            tubeBuf[i] = th;
            h2 += mix64(th ^ 0x9e3779b97f4a7c15L);
        }
        Arrays.sort(tubeBuf, 0, board.length);
        long h1 = 0x76543210fedcba98L;
        for (int i = 0; i < board.length; i++) {
            h1 = mix64(h1 ^ tubeBuf[i] ^ (i * 0x9e3779b97f4a7c15L));
            h2 = mix64(h2 ^ (tubeBuf[i] >>> 1));
        }
        hashPair[0] = h1;
        hashPair[1] = h2;
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }

    private static void siftUp(int[] heap, int[] score, int idx) {
        int node = heap[idx], s = score[node];
        while (idx > 0) {
            int p = (idx - 1) >>> 1;
            int pn = heap[p];
            if (score[pn] <= s) break;
            heap[idx] = pn;
            idx = p;
        }
        heap[idx] = node;
    }

    private static void siftDown(int[] heap, int size, int[] score, int idx) {
        int node = heap[idx], s = score[node], half = size >>> 1;
        while (idx < half) {
            int left = (idx << 1) + 1;
            int right = left + 1;
            int best = (right < size && score[heap[right]] < score[heap[left]]) ? right : left;
            if (s <= score[heap[best]]) break;
            heap[idx] = heap[best];
            idx = best;
        }
        heap[idx] = node;
    }

    private static List<Move> reconstruct(int idx, int[] parent, short[] from, short[] to) {
        ArrayList<Move> moves = new ArrayList<>();
        while (parent[idx] != -1) {
            moves.add(new Move(from[idx], to[idx]));
            idx = parent[idx];
        }
        Collections.reverse(moves);
        return moves;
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
}
