package vn.ballsortbot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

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
    private long salt;

    private Solver(boolean group, Rules rules) {
        this(group, rules, Integer.MAX_VALUE, System.nanoTime() + SOLVE_DEADLINE_NS);
    }

    private Solver(boolean group, Rules rules, int nodeCap, long deadline) {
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
        this.maxNodes = Math.min(nodeCap, Math.min(160_000, Math.max(4_096, 28_000_000 / estBytesPerNode)));
        this.depthLimit = Math.max(180, totalSlots * 4);
        this.deadline = deadline;
        this.tubeBuf = new long[n];
    }

    static List<Move> solve(int[][] board, boolean group, Rules rules) {
        return solve(board, group, rules, 0);
    }

    /**
     * @param salt varies the sampled '?' colors so a retried attempt with the
     *             same knowledge does not repeat the exact same plan.
     */
    static List<Move> solve(int[][] board, boolean group, Rules rules, long salt) {
        if (rules.solved(board)) return List.of();
        Solver solver = new Solver(group, rules);
        solver.salt = salt;
        if (rules.hidden > 0) {
            List<Move> hiddenPlan = solver.solveHidden(board);
            if (hiddenPlan != null) return hiddenPlan;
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

    private record HiddenNode(int[][] board, int parent, short from, short to, short depth,
                              short revealedTube, boolean gainedEmpty, int penalty) {}

    /**
     * Plans reveal or buffer-freeing sequences for boards with '?' balls where
     * unseen colors may appear, avoiding empty-tube waste and dead-end fills.
     */
    private List<Move> solveHidden(int[][] start) {
        int n = start.length;
        int startEmpty = countEmpty(start);
        int[] caps = rules.capacities;
        int[] totals = rules.totals;
        long hiddenDeadline = System.nanoTime() + 150_000_000L;

        // Consolidate a pure stack onto another pure tube immediately to free workspace cleanly.
        for (int from = 0; from < n; from++) {
            int[] src = start[from];
            if (src.length == 0 || rules.complete(src, from) || !isPure(src)) continue;
            int color = src[0];
            int moved = group ? src.length : 1;
            if (moved != src.length) continue;
            for (int to = 0; to < n; to++) {
                if (to == from) continue;
                int[] dst = start[to];
                if (dst.length == 0 || caps[to] - dst.length < moved) continue;
                if (dst[dst.length - 1] != color || !isPure(dst)) continue;
                if (caps[from] == caps[to] && (src.length > dst.length || (src.length == dst.length && from > to))) {
                    continue;
                }
                if (caps[from] < caps[to] && (color >= totals.length || totals[color] <= caps[from])) continue;
                if (caps[from] > caps[to] && color < totals.length && totals[color] > caps[to]) continue;
                return List.of(new Move(from, to));
            }
        }

        boolean[] hasPureTube = new boolean[totals.length + 4];
        for (int i = 0; i < n; i++) {
            if (!rules.complete(start[i], i) && isPure(start[i]) && start[i][0] < hasPureTube.length) {
                hasPureTube[start[i][0]] = true;
            }
        }

        List<HiddenNode> nodes = new ArrayList<>(2048);
        nodes.add(new HiddenNode(start, -1, (short) -1, (short) -1, (short) 0, (short) -1, false, 0));
        FastBoardSet seen = new FastBoardSet(13);
        hashBoard(start);
        seen.visit(hashPair[0], hashPair[1], 0);

        List<Integer> candidates = new ArrayList<>();
        BitSet triedEmpty = new BitSet();
        int head = 0;

        while (head < nodes.size() && nodes.size() < 10000 && candidates.size() < 450
                && System.nanoTime() < hiddenDeadline && !Thread.currentThread().isInterrupted()) {
            HiddenNode cur = nodes.get(head++);
            if (cur.revealedTube >= 0 || cur.gainedEmpty || cur.depth >= 9) continue;

            int[][] b = cur.board;
            for (int from = 0; from < n; from++) {
                int[] src = b[from];
                if (src.length == 0 || rules.complete(src, from)) continue;
                int top = src[src.length - 1];
                if (top < 0) continue;
                int run = topRun(src);
                boolean srcPure = run == src.length;
                int movedMax = group ? run : 1;
                triedEmpty.clear();

                for (int to = 0; to < n; to++) {
                    if (to == from) continue;
                    int[] dst = b[to];
                    int capTo = caps[to];
                    if (dst.length == capTo) continue;

                    int stepPenalty = 0;
                    boolean dstHasUnknown = false;
                    if (dst.length == 0) {
                        if (srcPure && caps[from] == capTo) continue;
                        if (triedEmpty.get(capTo)) continue;
                        triedEmpty.set(capTo);
                        boolean pureHasSpace = false;
                        for (int k = 0; k < n; k++) {
                            if (k != from && b[k].length > 0 && isPure(b[k]) && b[k][0] == top
                                    && caps[k] - b[k].length >= Math.min(movedMax, capTo)) {
                                pureHasSpace = true;
                                break;
                            }
                        }
                        if (pureHasSpace) continue;
                        if (top < hasPureTube.length && hasPureTube[top]) stepPenalty += 600;
                        if (movedMax >= capTo) stepPenalty += 900;
                    } else {
                        if (dst[dst.length - 1] != top) continue;
                        if (srcPure && isPure(dst) && caps[from] == capTo) {
                            if (src.length > dst.length || (src.length == dst.length && from > to)) continue;
                        }
                        int actualMoved = Math.min(movedMax, capTo - dst.length);
                        if (hasUnknown(dst)) {
                            dstHasUnknown = true;
                            if (srcPure && startEmpty > 0 && movedMax == src.length) continue;
                            stepPenalty += 220;
                            if (dst.length + actualMoved == capTo) stepPenalty += 450;
                        } else if (isPure(dst) && dst.length + actualMoved == capTo
                                && top < totals.length && totals[top] > capTo) {
                            stepPenalty += 800;
                        }
                    }

                    int[][] next = apply(b, new Move(from, to), group, capTo);
                    boolean exposed = exposesUnknown(next, from);
                    boolean gained = countEmpty(next) > startEmpty && !dstHasUnknown;
                    if (exposed || gained) {
                        int idx = nodes.size();
                        nodes.add(new HiddenNode(next, head - 1, (short) from, (short) to, (short) (cur.depth + 1),
                                (short) (exposed ? from : -1), gained, cur.penalty + stepPenalty));
                        candidates.add(idx);
                        continue;
                    }
                    hashBoard(next);
                    if (seen.visit(hashPair[0], hashPair[1], cur.depth + 1)) {
                        nodes.add(new HiddenNode(next, head - 1, (short) from, (short) to, (short) (cur.depth + 1),
                                (short) -1, false, cur.penalty + stepPenalty));
                    }
                }
            }
        }

        List<Candidate> pool = new ArrayList<>();
        for (int idx : candidates) {
            HiddenNode node = nodes.get(idx);
            int score = scoreHiddenPlan(node.board, node.revealedTube, node.gainedEmpty, node.depth) - node.penalty;
            ArrayList<Move> plan = new ArrayList<>();
            for (int cur = idx; nodes.get(cur).parent != -1; cur = nodes.get(cur).parent) {
                plan.add(new Move(nodes.get(cur).from, nodes.get(cur).to));
            }
            Collections.reverse(plan);
            pool.add(new Candidate(plan, node.board, score));
        }
        pool.sort((a, b) -> Integer.compare(b.heuristic, a.heuristic));
        List<Move> sampled = chooseBySampling(start, pool);
        if (sampled != null) return sampled;
        return pool.isEmpty() ? null : pool.get(0).moves;
    }

    private static final class Candidate {
        final List<Move> moves;
        final int[][] board;
        final int heuristic;
        int wins;
        int trials;

        Candidate(List<Move> moves, int[][] board, int heuristic) {
            this.moves = moves;
            this.board = board;
            this.heuristic = heuristic;
        }
    }

    private static final int SAMPLE_POOL = 24;
    private static final int SAMPLE_COUNT = 16;
    private static final int SAMPLE_NODES = 6_000;
    private static final long SAMPLE_BUDGET_NS = 300_000_000L;

    /**
     * Chooses the next reveal plan by sampling colors for the '?' balls that are
     * consistent with the visible counts and tube sizes, then keeping the plan
     * after which the most sampled boards remain solvable. A greedy reveal can
     * otherwise bury both spare tubes and leave every later board stuck.
     */
    private List<Move> chooseBySampling(int[][] start, List<Candidate> heuristicPool) {
        long budgetEnd = Math.min(deadline, System.nanoTime() + SAMPLE_BUDGET_NS);
        List<int[]> countSets = colorCountModels(start);
        if (countSets.isEmpty()) return null;
        Random random = new Random(Arrays.deepHashCode(start) * 0x9e3779b97f4a7c15L + salt);
        List<int[][]> samples = new ArrayList<>();
        for (int attempt = 0; samples.size() < SAMPLE_COUNT && attempt < SAMPLE_COUNT * 4; attempt++) {
            int[][] sample = sampleHidden(start, countSets.get(random.nextInt(countSets.size())), random);
            if (sample != null) samples.add(sample);
        }
        if (samples.isEmpty()) return null;

        List<Candidate> pool = new ArrayList<>(heuristicPool.subList(0, Math.min(SAMPLE_POOL, heuristicPool.size())));
        // Each sampled world also proposes the opening of its own full solution.
        for (int s = 0; s < Math.min(8, samples.size()) && System.nanoTime() < budgetEnd; s++) {
            List<Move> full = quickSolve(samples.get(s), budgetEnd, true);
            if (full == null) continue;
            List<Move> prefix = new ArrayList<>();
            int[][] view = start;
            boolean revealed = false;
            for (Move move : full) {
                int[] src = view[move.from], dst = view[move.to];
                if (src.length == 0 || src[src.length - 1] < 0 || dst.length >= rules.capacities[move.to]
                        || (dst.length > 0 && dst[dst.length - 1] != src[src.length - 1])) break;
                view = apply(view, move, group, rules.capacities[move.to]);
                prefix.add(move);
                if (exposesUnknown(view, move.from)) {
                    revealed = true;
                    break;
                }
                if (prefix.size() >= 14) break;
            }
            if (!revealed || prefix.isEmpty()) continue;
            boolean duplicate = false;
            for (Candidate c : pool) duplicate |= c.moves.equals(prefix);
            if (!duplicate) pool.add(new Candidate(prefix, view, Integer.MIN_VALUE / 2));
        }
        if (pool.isEmpty()) return null;

        // Evaluate sample by sample so the result stays useful when time runs out,
        // and spend later samples on the plans that look strongest so far.
        List<Candidate> alive = pool;
        for (int s = 0; s < samples.size(); s++) {
            if (System.nanoTime() >= budgetEnd || Thread.currentThread().isInterrupted()) break;
            for (Candidate candidate : alive) {
                if (System.nanoTime() >= budgetEnd) break;
                candidate.trials++;
                if (quickSolve(fill(candidate.board, start, samples.get(s)), budgetEnd, false) != null) candidate.wins++;
            }
            if (s + 1 >= 8 && unbeaten(alive)) break;
            if ((s + 1) % 8 == 0 && alive.size() > 6) {
                alive = new ArrayList<>(alive);
                alive.sort((x, y) -> compareCandidates(y, x));
                alive = alive.subList(0, Math.max(6, alive.size() / 2));
            }
        }
        Candidate best = null;
        for (Candidate candidate : alive) {
            if (candidate.trials == 0) continue;
            if (best == null || compareCandidates(candidate, best) > 0) best = candidate;
        }
        return best == null || best.wins == 0 ? null : best.moves;
    }

    /**
     * Whether the leading plan has solved every sampled world so far. Ties are
     * already broken by the heuristic, and more samples rarely change the choice.
     */
    private static boolean unbeaten(List<Candidate> alive) {
        Candidate best = null;
        for (Candidate c : alive) {
            if (c.trials > 0 && (best == null || compareCandidates(c, best) > 0)) best = c;
        }
        return best != null && best.wins == best.trials;
    }

    private static int compareCandidates(Candidate a, Candidate b) {
        // Compare success rates without division: a.wins/a.trials vs b.wins/b.trials.
        long left = (long) a.wins * b.trials, right = (long) b.wins * a.trials;
        if (left != right) return Long.compare(left, right);
        if (a.heuristic != b.heuristic) return Integer.compare(a.heuristic, b.heuristic);
        return Integer.compare(b.moves.size(), a.moves.size());
    }

    /** Replaces each '?' that has not moved since {@code start} with the sampled color. */
    private static int[][] fill(int[][] board, int[][] start, int[][] sample) {
        int[][] filled = board.clone();
        for (int i = 0; i < board.length; i++) {
            int[] tube = board[i];
            for (int j = 0; j < tube.length; j++) {
                if (tube[j] != UNKNOWN) continue;
                if (filled[i] == tube) filled[i] = tube.clone();
                filled[i][j] = j < start[i].length && start[i][j] == UNKNOWN ? sample[i][j] : UNKNOWN;
            }
        }
        return filled;
    }

    /**
     * Solves a fully colored board with a small node budget. Tubes that are
     * already full of one color are treated as corked and left out.
     */
    private List<Move> quickSolve(int[][] board, long budgetEnd, boolean needMoves) {
        int n = board.length;
        int[] index = new int[n];
        int kept = 0, colors = 0;
        for (int i = 0; i < n; i++) {
            int[] tube = board[i];
            for (int c : tube) {
                if (c < 0) return null;
                colors = Math.max(colors, c + 1);
            }
            boolean corked = tube.length == rules.capacities[i] && tube.length > 0 && topRun(tube) == tube.length;
            if (!corked) index[kept++] = i;
        }
        int[][] sub = new int[kept][];
        int[] caps = new int[kept];
        int[] totals = new int[colors];
        for (int k = 0; k < kept; k++) {
            sub[k] = board[index[k]];
            caps[k] = rules.capacities[index[k]];
            for (int c : sub[k]) totals[c]++;
        }
        Rules full = new Rules(caps, totals, 0, new boolean[kept]);
        if (full.solved(sub)) return List.of();
        Solver solver = new Solver(group, full, SAMPLE_NODES, budgetEnd);
        List<Move> moves = solver.searchBestFirst(sub);
        if (moves == null || !needMoves) return moves;
        List<Move> mapped = new ArrayList<>(moves.size());
        for (Move move : moves) mapped.add(new Move(index[move.from], index[move.to]));
        return mapped;
    }

    /**
     * Lists possible multisets of per-color ball counts. Each color fills one
     * tube in the solved board, so the counts are the capacities left after
     * removing the fewest spare tubes that account for the unused space.
     */
    private List<int[]> colorCountModels(int[][] board) {
        int[] caps = rules.capacities;
        int balls = 0, space = 0;
        for (int i = 0; i < board.length; i++) {
            balls += board[i].length;
            space += caps[i];
        }
        int slack = space - balls;
        List<int[]> models = new ArrayList<>();
        if (slack < 0) return models;
        Set<String> seen = new HashSet<>();
        for (int spare = 0; spare <= Math.min(5, caps.length) && models.isEmpty(); spare++) {
            collectSpares(caps, 0, spare, slack, new boolean[caps.length], seen, models);
        }
        return models;
    }

    private void collectSpares(int[] caps, int from, int left, int slack, boolean[] spare,
                               Set<String> seen, List<int[]> models) {
        if (models.size() >= 32) return;
        if (left == 0) {
            if (slack != 0) return;
            int[] counts = new int[caps.length];
            int k = 0;
            for (int i = 0; i < caps.length; i++) if (!spare[i]) counts[k++] = caps[i];
            counts = Arrays.copyOf(counts, k);
            Arrays.sort(counts);
            if (seen.add(Arrays.toString(counts)) && fitsVisible(counts)) models.add(counts);
            return;
        }
        for (int i = from; i < caps.length; i++) {
            if (caps[i] > slack) continue;
            spare[i] = true;
            collectSpares(caps, i + 1, left - 1, slack - caps[i], spare, seen, models);
            spare[i] = false;
        }
    }

    private boolean fitsVisible(int[] counts) {
        int[] needs = Arrays.stream(rules.totals).filter(t -> t > 0).sorted().toArray();
        if (needs.length > counts.length) return false;
        // Match the largest visible groups with the largest counts.
        for (int i = 1; i <= needs.length; i++) {
            if (needs[needs.length - i] > counts[counts.length - i]) return false;
        }
        return true;
    }

    /** Assigns counts to colors and deals the remaining balls into the '?' slots. */
    private int[][] sampleHidden(int[][] board, int[] counts, Random random) {
        int[] totals = rules.totals;
        List<Integer> free = new ArrayList<>();
        for (int c : counts) free.add(c);
        Collections.shuffle(free, random);
        Integer[] order = new Integer[totals.length];
        for (int c = 0; c < totals.length; c++) order[c] = c;
        Arrays.sort(order, (a, b) -> Integer.compare(totals[b], totals[a]));
        int[] assigned = new int[totals.length];
        for (int c : order) {
            if (totals[c] == 0) continue;
            int pick = -1;
            for (int k = 0; k < free.size(); k++) {
                if (free.get(k) >= totals[c]) {
                    pick = k;
                    break;
                }
            }
            if (pick < 0) return null;
            assigned[c] = free.remove(pick);
        }
        List<Integer> deck = new ArrayList<>();
        for (int c = 0; c < totals.length; c++) {
            for (int k = totals[c]; k < assigned[c]; k++) deck.add(c);
        }
        int next = totals.length;
        for (int count : free) {
            for (int k = 0; k < count; k++) deck.add(next);
            next++;
        }
        if (deck.size() != rules.hidden) return null;
        Collections.shuffle(deck, random);
        int[][] sample = new int[board.length][];
        int d = 0;
        for (int i = 0; i < board.length; i++) {
            sample[i] = board[i].clone();
            for (int j = 0; j < sample[i].length; j++) {
                if (sample[i][j] == UNKNOWN) sample[i][j] = deck.get(d++);
            }
        }
        return sample;
    }

    private int scoreHiddenPlan(int[][] board, int revealedTube, boolean gainedEmpty, int depth) {
        int[] caps = rules.capacities;
        int[] totals = rules.totals;
        int[][] sim = board.clone();
        if (revealedTube >= 0) {
            sim[revealedTube] = board[revealedTube].clone();
            sim[revealedTube][sim[revealedTube].length - 1] = 9999;
        }

        int[][] roll = sim;
        int rollReveals = 0;
        for (int r = 0; r < 8; r++) {
            int bestF = -1, bestT = -1, bestS = Integer.MIN_VALUE;
            for (int f = 0; f < roll.length; f++) {
                int[] src = roll[f];
                if (src.length == 0 || rules.complete(src, f)) continue;
                int top = src[src.length - 1];
                if (top < 0) continue;
                int run = topRun(src);
                int moved = group ? run : 1;
                boolean srcPure = run == src.length;
                for (int t = 0; t < roll.length; t++) {
                    if (t == f) continue;
                    int[] dst = roll[t];
                    int space = caps[t] - dst.length;
                    if (space <= 0 || dst.length == 0 || dst[dst.length - 1] != top) continue;
                    int sc = 0;
                    if (srcPure && moved == src.length && space >= moved && isPure(dst)) sc += 500;
                    else if (srcPure && moved == src.length && space >= moved) sc += 260;
                    if (src.length - moved > 0 && src[src.length - moved - 1] == UNKNOWN && space >= moved) {
                        sc += isPure(dst) ? 350 : 120;
                    }
                    if (isPure(dst)) sc += 110;
                    if (hasUnknown(dst)) sc -= 140;
                    if (dst.length + Math.min(moved, space) == caps[t]) {
                        sc += (isPure(dst) && top < totals.length && totals[top] <= caps[t]) ? 140 : -280;
                    }
                    if (sc > bestS) {
                        bestS = sc;
                        bestF = f;
                        bestT = t;
                    }
                }
            }
            if (bestF < 0) break;
            roll = apply(roll, new Move(bestF, bestT), group, caps[bestT]);
            if (exposesUnknown(roll, bestF)) {
                rollReveals++;
                roll = roll.clone();
                roll[bestF] = roll[bestF].clone();
                roll[bestF][roll[bestF].length - 1] = 10000 + r;
            }
        }

        int emptyTubes = 0, emptySpace = 0, maxEmptyCap = 0, partialPure = 0, sealableFull = 0, overfull = 0;
        int buriedMixed = 0, partialSpace = 0;
        for (int i = 0; i < roll.length; i++) {
            int[] t = roll[i];
            int cap = caps[i];
            if (t.length == 0) {
                emptyTubes++;
                emptySpace += cap;
                if (cap > maxEmptyCap) maxEmptyCap = cap;
            } else if (isPure(t)) {
                int c = t[0];
                if (t.length == cap) {
                    if (c < totals.length && totals[c] <= cap) sealableFull++;
                    else overfull++;
                } else {
                    partialPure++;
                    partialSpace += cap - t.length;
                }
            } else {
                partialSpace += cap - t.length;
                int lastU = -1;
                for (int k = t.length - 1; k >= 0; k--) {
                    if (t[k] < 0) {
                        lastU = k;
                        break;
                    }
                }
                if (lastU >= 0) buriedMixed += Math.max(0, t.length - 1 - lastU - topRun(t));
            }
        }

        int score = 0;
        if (gainedEmpty) score += 3000;
        if (emptyTubes == 0) score -= 25000;
        score += emptyTubes * 1400 + maxEmptyCap * 90 + emptySpace * 25 + partialSpace * 35;
        score += rollReveals * 300 + sealableFull * 220;
        score -= partialPure * 120 + overfull * 450 + buriedMixed * 150;
        score -= depth * 28;
        if (revealedTube >= 0) {
            int rem = sim[revealedTube].length;
            score += Math.max(0, 8 - rem) * 45;
            score += Math.max(0, 7 - caps[revealedTube]) * 18;
        }
        return score;
    }

    private static boolean isPure(int[] tube) {
        return tube.length > 0 && tube[0] >= 0 && topRun(tube) == tube.length;
    }

    private static boolean hasUnknown(int[] tube) {
        for (int c : tube) if (c < 0) return true;
        return false;
    }

    private static int countEmpty(int[][] board) {
        int e = 0;
        for (int[] t : board) if (t.length == 0) e++;
        return e;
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
