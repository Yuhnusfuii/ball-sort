package vn.ballsortbot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

final class BoardVision {
    static final int WIDTH = 460;
    private static final double[] WALL_PROBES = {1.0, 0.55, 0.40, 0.75};
    /**
     * {@code neon} marks the white-outlined tubes of the dark purple variant.
     * Both styles share the same proportions: wall centers 48 units apart and
     * balls 46 units apart, so only the outline test differs.
     */
    record Tube(double x, int y, double scale, int capacity, boolean neon) {
        Tube(double x, int y, double scale, int capacity) { this(x, y, scale, capacity, false); }

        Tube withScale(double scale) { return new Tube(x, y, scale, capacity, neon); }

        int tapX() { return (int) Math.round(x); }
        int tapY() { return (int) Math.round(y + (43 + 20 * (capacity - 1)) * scale); }
    }
    record Hud(int x, int y, double scale) {
        boolean covers(int px, int py) {
            double dx = (px - x) / scale, dy = (py - y) / scale;
            if (dx < -108 || dx > 15 || dy < -56 || dy > 22) return false;
            boolean counters = dx >= -89 && (Math.abs(dy) <= 12 || Math.abs(dy + 38) <= 12);
            boolean buttons = dx >= -15 && (Math.abs(dy) <= 16 || Math.abs(dy + 38) <= 16);
            double ticketX = dx + 86;
            boolean ticket = Math.abs(ticketX + dy) <= 16 && Math.abs(ticketX - dy) <= 26;
            boolean coin = Math.hypot(dx + 90, dy + 38) <= 16;
            return counters || buttons || ticket || coin;
        }

        int tapY(Tube tube) {
            if (!covers(tube.tapX(), tube.tapY())) return tube.tapY();
            for (int slot = 0; slot < tube.capacity; slot++) {
                int py = at(tube.y + (43 + 46 * (tube.capacity - slot - 1)) * tube.scale);
                if (!covers(tube.tapX(), py)) return py;
            }
            return -1;
        }
    }

    record ColorSample(double red, double green, double blue, boolean peripheral) {
        boolean nearGray() {
            return Math.max(red, Math.max(green, blue)) - Math.min(red, Math.min(green, blue)) < 0.15;
        }

        double distance(ColorSample other) {
            double r = red - other.red, g = green - other.green, b = blue - other.blue;
            if (peripheral || other.peripheral) {
                double light = Math.max(-0.14, Math.min(0.14, (r + g + b) / 3));
                r -= light;
                g -= light;
                b -= light;
            }
            return Math.sqrt(r * r + g * g + b * b);
        }
    }
    record Layout(List<Tube> tubes, List<Tube> locked, List<ColorSample> palette, int height, Solver.Rules rules, Hud hud) {}
    record Reading(Layout layout, int[][] board) {}

    private final int[] pixels;
    private final int height;
    private final Hud hud;

    BoardVision(int[] pixels, int height) {
        this.pixels = pixels;
        this.height = height;
        this.hud = locateHud();
    }

    BoardVision(int[] pixels, int height, Hud hud) {
        this.pixels = pixels;
        this.height = height;
        this.hud = hud;
    }

    private Hud locateHud() {
        int sumX = 0, sumY = 0, hits = 0;
        for (int y = 50; y < height / 2; y++) {
            for (int x = 80; x < 175; x++) {
                if (min(rgb(x, y)) < 225) continue;
                double scale = x / 129.0;
                if (min(rgb(x, y - at(4 * scale))) < 220 || min(rgb(x + at(4 * scale), y)) < 220) continue;
                int left = rgb(x - at(9 * scale), y), right = rgb(x + at(9 * scale), y);
                if (!greenButton(left) || !greenButton(right)) continue;
                int blue = rgb(at(0.32 * x), y + at(5 * scale));
                int gold = rgb(at(0.30 * x), y - at(38 * scale));
                if ((blue & 255) - ((blue >> 16) & 255) < 50
                        || ((gold >> 16) & 255) - (gold & 255) < 80) continue;
                sumX += x;
                sumY += y;
                hits++;
            }
        }
        if (hits == 0) return null;
        int x = at((double) sumX / hits);
        return new Hud(x, at((double) sumY / hits), x / 129.0);
    }

    /**
     * Returns the center of the restart button (blue, with white circular
     * arrows, fourth in the top bar) or null when it cannot be confirmed.
     * Its position is fixed relative to the coin and ticket counters.
     */
    int[] restartButton() {
        if (hud == null) return null;
        double s = hud.scale;
        int cx = at(hud.x + 227 * s), cy = at(hud.y - 111 * s);
        int blue = 0, white = 0, total = 0;
        for (int dy = -20; dy <= 20; dy += 2) {
            for (int dx = -20; dx <= 20; dx += 2) {
                int pixel = rgb(at(cx + dx * s), at(cy + dy * s));
                total++;
                if (blueButton(pixel)) blue++;
                else if (min(pixel) > 200) white++;
            }
        }
        // Neighboring buttons are separated by the dark background.
        for (int side : new int[]{-1, 1}) {
            for (int dy = -12; dy <= 12; dy += 6) {
                if (blueButton(rgb(at(cx + side * 34 * s), at(cy + dy * s)))) return null;
            }
        }
        return blue > total * 0.45 && white >= 8 && white < total * 0.3 ? new int[]{cx, cy} : null;
    }

    private static boolean blueButton(int rgb) {
        int red = (rgb >> 16) & 255, blue = rgb & 255;
        return blue - red > 60 && blue > 150;
    }

    private static boolean greenButton(int rgb) {
        int g = (rgb >> 8) & 255;
        return g > 105 && g - ((rgb >> 16) & 255) > 65 && g - (rgb & 255) > 65;
    }

    private boolean covered(int x, int y) {
        return hud != null && hud.covers(x, y);
    }

    Reading read(Layout known) {
        if (height < WIDTH || (known != null && known.height != height)) return null;
        if (known != null) return read(known, null);
        Reading classic = read(null, findTubes());
        return classic != null ? classic : read(null, findNeonTubes());
    }

    private Reading read(Layout known, List<Tube> found) {
        List<Tube> tubes = new ArrayList<>();
        List<Tube> locked = new ArrayList<>();
        List<ColorSample> palette = known == null ? new ArrayList<>() : new ArrayList<>(known.palette);
        if (known == null) {
            if (found.size() < 3) return null;
            for (Tube tube : found) {
                (hasLock(tube) ? locked : tubes).add(tube);
            }
        } else {
            tubes = known.tubes;
            locked = known.locked;
            for (Tube tube : locked) {
                if (!outline(tube) || !hasLock(tube)) return null;
            }
        }

        int[][] board = new int[tubes.size()][];
        int[] counts = new int[tubes.stream().mapToInt(Tube::capacity).sum()];
        int hidden = 0;
        int blindTube = -1, blindSlot = -1;
        boolean[] sealed = new boolean[tubes.size()];
        for (int i = 0; i < tubes.size(); i++) {
            Tube tube = tubes.get(i);
            int capacity = tube.capacity;
            if (!body(tube) || hasLock(tube)) return null;
            List<Integer> balls = new ArrayList<>(capacity);
            boolean gap = false;
            for (int slot = 0; slot < capacity; slot++) {
                ColorSample color = ball(tube, slot);
                if ((color == null || color.nearGray()) && questionBall(tube, slot)) {
                    if (gap) return null;
                    balls.add(Solver.UNKNOWN);
                    hidden++;
                    continue;
                }
                if (color == null) {
                    if (fullyCovered(tube, slot)) {
                        if (gap || blindTube >= 0) return null;
                        blindTube = i;
                        blindSlot = slot;
                        balls.add(-2);
                        continue;
                    }
                    gap = true;
                    continue;
                }
                if (gap) return null;
                int index = closest(color, palette);
                if (index < 0) {
                    if ((known != null && known.rules.hidden() == 0) || palette.size() == counts.length) return null;
                    index = palette.size();
                    palette.add(color);
                }
                balls.add(index);
                counts[index]++;
            }
            board[i] = balls.stream().mapToInt(Integer::intValue).toArray();
            // A stopper covers the center of the glass lip only after the tube is full.
            if (!balls.isEmpty() && balls.get(balls.size() - 1) == Solver.UNKNOWN) return null;

        }
        if (palette.isEmpty()) return null;
        int[] totals = Arrays.copyOf(counts, palette.size());
        int[] capacities = known == null ? tubes.stream().mapToInt(Tube::capacity).toArray() : known.rules.capacities();
        if (blindTube >= 0) {
            // Resolve a single fully obscured slot only when inventory determines it.
            // A hidden-color game cannot tell us which color is missing yet.
            if (hidden > 0 || (known != null && known.rules.hidden() > 0)) return null;
            int missing = -1;
            for (int c = 0; c < totals.length; c++) {
                int deficit;
                if (known != null) deficit = known.rules.totals()[c] - totals[c];
                else {
                    for (int capacity : capacities) if (capacity != capacities[0]) return null;
                    if (capacities[0] == 1) return null;
                    deficit = (capacities[0] - totals[c] % capacities[0]) % capacities[0];
                }
                if (deficit == 0) continue;
                if (deficit != 1 || missing >= 0) return null;
                missing = c;
            }
            int[] obscured = board[blindTube];
            if (missing >= 0) {
                obscured[blindSlot] = missing;
                totals[missing]++;
            } else if (blindSlot == obscured.length - 1) {
                board[blindTube] = Arrays.copyOf(obscured, blindSlot);
            } else return null;
        }
        for (int i = 0; i < tubes.size(); i++) {
            Tube tube = tubes.get(i);
            int[] balls = board[i];
            sealed[i] = balls.length == tube.capacity && balls.length > 0 && balls[0] >= 0 && cork(tube)
                    && Arrays.stream(balls).allMatch(color -> color == balls[0]);
            if (!rim(tube) && !sealed[i] && !coveredRim(tube)) return null;
        }
        if (known != null) {
            Solver.Rules before = known.rules;
            if (hidden > before.hidden() || Arrays.stream(totals).sum() + hidden
                    != Arrays.stream(before.totals()).sum() + before.hidden()) return null;
            for (int i = 0; i < before.totals().length; i++) {
                if (totals[i] < before.totals()[i]) return null;
            }
        }
        if (capacities.length == 0) return null;
        int[] sizes = capacities.clone(), needs = totals.clone();
        Arrays.sort(sizes);
        Arrays.sort(needs);
        if (sizes[0] == sizes[sizes.length - 1]) {
            int capacity = sizes[0], required = 0;
            for (int need : needs) {
                if (hidden == 0 && need % capacity != 0) return null;
                required += (need + capacity - 1) / capacity;
            }
            if (required > sizes.length) return null;
        } else {
            int j = 0;
            for (int need : needs) {
                // A color remembered from an earlier attempt may not be uncovered yet.
                if (need == 0) continue;
                while (j < sizes.length && (hidden == 0 ? sizes[j] != need : sizes[j] < need)) j++;
                if (j == sizes.length) return null;
                j++;
            }
        }
        Layout layout = new Layout(List.copyOf(tubes), List.copyOf(locked), List.copyOf(palette),
                height, new Solver.Rules(capacities, totals, hidden, sealed), hud);
        return new Reading(layout, board);
    }

    private List<Tube> findTubes() {
        List<Tube> tubes = new ArrayList<>();
        for (int y = height / 16; y < height * 9 / 10; y++) {
            int x = 0;
            while (x < WIDTH) {
                int start = x++;
                boolean capped = !gray(start, y);
                if (capped && !corkPixel(start, y)) continue;
                while (x < WIDTH && (capped ? corkPixel(x, y) : gray(x, y))) x++;
                int length = x - start;
                if (length < 14 || length > 113) continue;
                double center = (start + x - 1) / 2.0;
                if (insideDetectedTube(tubes, center, y)) continue;
                Tube detected = null;
                for (double fraction : WALL_PROBES) {
                    if (detected != null) break;
                    detected = detectTube(center, length, y, y + at(length * fraction), capped);
                }
                if (detected != null) tubes.add(detected);
            }
        }
        return arrange(tubes);
    }

    /**
     * Finds the white-outlined tubes of the dark purple variant: a thin white
     * line across the lip, straight white walls and a rounded white bottom.
     */
    private List<Tube> findNeonTubes() {
        List<Tube> tubes = new ArrayList<>();
        for (int y = height / 16; y < height * 9 / 10; y++) {
            int x = 0;
            while (x < WIDTH) {
                int start = x++;
                if (!neonPixel(start, y)) continue;
                while (x < WIDTH && neonPixel(x, y)) x++;
                int length = x - start;
                if (length < 14 || length > 113) continue;
                double center = (start + x - 1) / 2.0;
                if (insideDetectedTube(tubes, center, y)) continue;
                Tube detected = detectNeonTube(start, x - 1, y);
                if (detected != null) tubes.add(detected);
            }
        }
        return arrange(tubes);
    }

    private Tube detectNeonTube(int start, int end, int y) {
        double guess = (end - start) / 48.0;
        double left = 0, right = 0;
        int rows = 0;
        for (int dy = 20; dy <= 60; dy += 10) {
            int row = at(y + dy * guess);
            double l = neonWall(start, row), r = neonWall(end, row);
            if (l < 0 || r < 0) return null;
            left += l;
            right += r;
            rows++;
        }
        left /= rows;
        right /= rows;
        double scale = (right - left) / 48.0;
        if (scale < 0.25 || Math.abs(scale - guess) > guess * 0.2) return null;
        double center = (left + right) / 2.0;
        int maxCapacity = Math.min(12, (int) ((height - y) / (46 * scale)) + 1);
        Tube probe = new Tube(center, y, scale, 1, true);
        int gap = 0;
        for (int dy = 30; dy < 46 * maxCapacity; dy += 4) {
            if (edge(probe, -24, dy, 3, 0) || edge(probe, 24, dy, 3, 0)) gap = 0;
            else if (++gap >= 4) {
                maxCapacity = Math.min(maxCapacity, 1 + dy / 46);
                break;
            }
        }
        for (int capacity = maxCapacity; capacity >= 1; capacity--) {
            Tube tube = new Tube(center, y, scale, capacity, true);
            if (edge(tube, 0, 21 + 46 * capacity, 1, 11) && outline(tube)) return tube;
        }
        return null;
    }

    /** Luminance-weighted center of the white wall near {@code x}, or -1. */
    private double neonWall(int x, int y) {
        double weighted = 0, total = 0;
        for (int px = x - 4; px <= x + 4; px++) {
            if (!neonPixel(px, y)) continue;
            int lum = max(rgb(px, y));
            weighted += px * lum;
            total += lum;
        }
        return total > 0 ? weighted / total : -1;
    }

    private boolean neonPixel(int x, int y) {
        int rgb = rgb(x, y);
        return !covered(x, y) && min(rgb) >= 150 && max(rgb) - min(rgb) <= 45;
    }

    private List<Tube> arrange(List<Tube> tubes) {
        if (tubes.size() >= 3) {
            double[] widths = tubes.stream().mapToDouble(Tube::scale).sorted().toArray();
            double median = widths[widths.length / 2];
            tubes.removeIf(tube -> Math.abs(tube.scale - median) > median * 0.15);
            if (tubes.size() >= 3) {
                double[] cleanWidths = tubes.stream().mapToDouble(Tube::scale).sorted().toArray();
                double boardScale = cleanWidths[cleanWidths.length / 2];
                for (int i = 0; i < tubes.size(); i++) {
                    Tube t = tubes.get(i);
                    if (Math.abs(t.scale - boardScale) <= boardScale * 0.05) {
                        tubes.set(i, t.withScale(boardScale));
                    }
                }
            }
        }
        recoverCoveredRims(tubes);
        tubes.sort(Comparator.comparingInt(Tube::y));
        for (int start = 0; start < tubes.size();) {
            Tube first = tubes.get(start);
            double rowBottom = first.y + (21 + 46 * first.capacity) * first.scale;
            int end = start + 1;
            while (end < tubes.size()) {
                Tube next = tubes.get(end);
                double nextBottom = next.y + (21 + 46 * next.capacity) * next.scale;
                if (next.y >= rowBottom - 8 * first.scale) break;
                if (nextBottom > rowBottom) rowBottom = nextBottom;
                end++;
            }
            tubes.subList(start, end).sort(Comparator.comparingDouble(Tube::x));
            start = end;
        }
        return tubes;
    }

    private boolean coveredRim(Tube tube) {
        for (int dx = -32; dx <= 32; dx += 4) {
            if (covered(at(tube.x + dx * tube.scale), tube.y)) return true;
        }
        return false;
    }

    private void recoverCoveredRims(List<Tube> tubes) {
        if (hud == null) return;
        for (Tube row : List.copyOf(tubes)) {
            if (Math.abs(row.y - hud.y) > 60 * hud.scale) continue;
            for (int x = 0; x <= hud.x + 16 * hud.scale + 34 * row.scale; x++) {
                Tube candidate = new Tube(x, row.y, row.scale, row.capacity);
                if (!coveredRim(candidate) || insideDetectedTube(tubes, x, row.y)) continue;
                // Measure the walls below the counters and verify the curved bottom.
                int y = at(row.y + (43 + 46 * (row.capacity - 1) - 10) * row.scale);
                int span = at(63 * row.scale);
                double left = locateWall(x, span, y, -1), right = locateWall(x, span, y, 1);
                if (left < 0 || right < 0) continue;
                double width = (right - left) / 48.0;
                Tube tube = new Tube((left + right) / 2.0, row.y, width, row.capacity);
                if (Math.abs(width - row.scale) <= row.scale * 0.09 && coveredRim(tube)
                        && !insideDetectedTube(tubes, tube.x, tube.y) && body(tube)) tubes.add(tube);
            }
        }
    }

    private boolean insideDetectedTube(List<Tube> tubes, double x, int y) {
        for (Tube tube : tubes) {
            if (Math.abs(x - tube.x) < 24 * tube.scale && y >= tube.y - 16 * tube.scale
                    && y < tube.y + (12 + 46 * tube.capacity) * tube.scale) return true;
        }
        return false;
    }

    private Tube detectTube(double center, int length, int y, int sideY, boolean capped) {
        double left = locateWall(center, length, sideY, -1);
        double right = locateWall(center, length, sideY, 1);
        if (left < 0 || right < 0) return null;
        double scale = (right - left) / 48.0;
        if (capped && (length < 53 * scale || length > 65 * scale)) return null;
        int maxCapacity = (int) ((height - y) / (46 * scale)) + 1;
        // Stop at the first gap in both glass walls, before a tube in the next row.
        int gap = 0;
        int leftX = at(left), rightX = at(right);
        Tube probe = new Tube((left + right) / 2.0, capped ? y + at(10 * scale) : y, scale, 1);
        for (int dy = 30; dy < 46 * maxCapacity; dy += 4) {
            int probeY = at(probe.y + dy * scale);
            if (covered(leftX, probeY) || covered(rightX, probeY)) { gap = 0; continue; }
            if (edge(probe, -24, dy, 3, 0) || edge(probe, 24, dy, 3, 0)) gap = 0;
            else if (++gap >= 4) {
                maxCapacity = Math.min(maxCapacity, 1 + dy / 46);
                break;
            }
        }
        for (int capacity = maxCapacity; capacity >= 1; capacity--) {
            Tube tube = new Tube((left + right) / 2.0, capped ? y + at(10 * scale) : y, scale, capacity);
            if (edge(tube, 0, 21 + 46 * capacity, 1, 11)
                    && (capped ? cork(tube) && body(tube) : outline(tube))) return tube;
        }
        return null;
    }

    private double locateWall(double center, int length, int y, int sign) {
        int boundary = at(center + sign * length * 0.51);
        int inner = at(center + sign * length * 0.31);
        for (int x = boundary; x != inner; x -= sign) {
            if (gray(x, y) && gray(x, y + 3) && gray(x, y + 6)) {
                double weighted = 0, total = 0;
                for (int row : new int[]{y, y + 3, y + 6}) {
                    int end = x;
                    while (end != inner && gray(end - sign, row)) end -= sign;
                    int lo = Math.min(x, end), hi = Math.max(x, end);
                    for (int px = lo; px <= hi; px++) {
                        int lum = max(rgb(px, row));
                        weighted += px * lum;
                        total += lum;
                    }
                }
                return total > 0 ? weighted / total : x;
            }
        }
        return -1;
    }

    private boolean outline(Tube tube) {
        return body(tube) && rim(tube);
    }

    private boolean rim(Tube tube) {
        if (tube.neon) {
            // The white lip line must span the opening between both walls.
            for (int dx = -18; dx <= 18; dx += 6) {
                if (!edge(tube, dx, 0, 0, 3)) return false;
            }
            return true;
        }
        int clear = 0;
        for (int dx = -16; dx <= 16; dx += 8) {
            int pixel = rgb(at(tube.x + dx * tube.scale), at(tube.y + 10 * tube.scale));
            if (max(pixel) < 70) clear++;
        }
        return clear >= 3 && edge(tube, 0, 1, 0, 4) && edge(tube, -15, 1, 0, 4) && edge(tube, 15, 1, 0, 4);
    }

    private boolean body(Tube tube) {
        int extension = 46 * (tube.capacity - 4);
        int sidePairs = 0, obscured = 0;
        for (int dy = 30; dy <= 180 + extension; dy += 15) {
            int y = at(tube.y + dy * tube.scale);
            if (covered(at(tube.x - 24 * tube.scale), y) || covered(at(tube.x + 24 * tube.scale), y)) {
                obscured++;
                continue;
            }
            if (edge(tube, -24, dy, 2, 3) && edge(tube, 24, dy, 2, 3)) sidePairs++;
        }
        return sidePairs >= Math.max(1, 9 + extension / 15 - obscured)
                && edge(tube, -24, 162 + extension, 3, 3) && edge(tube, 24, 162 + extension, 3, 3)
                && edge(tube, 0, 205 + extension, 1, 11)
                && edge(tube, -17, 197 + extension, 3, 10) && edge(tube, 17, 197 + extension, 3, 10);
    }

    private boolean cork(Tube tube) {
        if (tube.neon) return false;
        for (int dy : new int[]{-4, 6, 13}) {
            int y = at(tube.y + dy * tube.scale);
            int matches = 0;
            for (int dx = -18; dx <= 18; dx += 6) {
                if (corkPixel(at(tube.x + dx * tube.scale), y)) matches++;
            }
            if (matches < 6) return false;
        }
        return true;
    }

    private boolean corkPixel(int x, int y) {
        int rgb = rgb(x, y);
        int red = (rgb >> 16) & 255, green = (rgb >> 8) & 255, blue = rgb & 255;
        return !covered(x, y) && red >= 150 && red - green >= 30 && red - green <= 100 && green - blue >= 28 && blue >= 42;
    }

    private boolean edge(Tube tube, int dx, int dy, int toleranceX, int toleranceY) {
        int x = at(tube.x + dx * tube.scale), y = at(tube.y + dy * tube.scale);
        int tx = (int) Math.ceil(toleranceX * tube.scale);
        int ty = (int) Math.ceil(toleranceY * tube.scale);
        for (int ay = y - ty; ay <= y + ty; ay++) {
            for (int ax = x - tx; ax <= x + tx; ax++) {
                if (tube.neon ? neonPixel(ax, ay) : gray(ax, ay)) return true;
            }
        }
        return false;
    }

    private boolean hasLock(Tube tube) {
        if (tube.neon) return false;
        int white = 0;
        int total = 0;
        int openRows = 0;
        int offset = 23 * (tube.capacity - 4);
        for (int dy = 82 + offset; dy <= 120 + offset; dy += 2) {
            boolean left = false, right = false, darkCenter = false;
            for (int dx = -13; dx <= 13; dx += 2) {
                int x = at(tube.x + dx * tube.scale), y = at(tube.y + dy * tube.scale);
                if (covered(x, y)) continue;
                int rgb = rgb(x, y);
                if (min(rgb) >= 235 && max(rgb) - min(rgb) < 16) {
                    white++;
                    if (dx <= -5) left = true;
                    if (dx >= 5) right = true;
                } else if (Math.abs(dx) <= 3 && max(rgb) < 90) {
                    darkCenter = true;
                }
                total++;
            }
            if (left && right && darkCenter) openRows++;
        }
        // The shackle encloses a dark gap even when the neighboring balls are pure white.
        return total >= 12 && white > total * 0.25 && openRows >= 2;
    }

    private boolean questionBall(Tube tube, int slot) {
        int center = 43 + 46 * (tube.capacity - 1 - slot);
        int neutral = 0, white = 0, samples = 0;
        for (int dy = -12; dy <= 12; dy++) {
            for (int dx = -12; dx <= 12; dx++) {
                int x = at(tube.x + dx * tube.scale), y = at(tube.y + (center + dy) * tube.scale);
                if (covered(x, y)) continue;
                int pixel = rgb(x, y);
                samples++;
                if (max(pixel) - min(pixel) > 22) continue;
                if (min(pixel) >= 70 && max(pixel) < 205) neutral++;
                if (min(pixel) >= 205 && Math.abs(dx) <= 9 && dy >= 0
                        && min(pixel) - max(rgb(at(tube.x - 11 * tube.scale), y)) > 50
                        && min(pixel) - max(rgb(at(tube.x + 11 * tube.scale), y)) > 50) white++;
            }
        }
        return samples > 0 && neutral > samples * 0.60 && white >= 10;
    }

    private boolean fullyCovered(Tube tube, int slot) {
        int center = 43 + 46 * (tube.capacity - 1 - slot);
        if (!covered(tube.tapX(), at(tube.y + center * tube.scale))) return false;
        int visible = 0;
        for (int dy = -18; dy <= 18; dy += 2) {
            for (int dx = -18; dx <= 18; dx += 2) {
                if (dx * dx + dy * dy <= 18 * 18
                        && !covered(at(tube.x + dx * tube.scale), at(tube.y + (center + dy) * tube.scale))
                        && ++visible >= 4) return false;
            }
        }
        return true;
    }

    private ColorSample ball(Tube tube, int slot) {
        int center = at(tube.y + (43 + 46 * (tube.capacity - 1 - slot)) * tube.scale);
        boolean overlap = false;
        if (hud != null && Math.abs(center - hud.y) < 60 * hud.scale + 8 * tube.scale) {
            for (int dy = -5; dy <= 5 && !overlap; dy += 5) {
                for (int dx = -8; dx <= 8 && !overlap; dx += 4) {
                    overlap = covered(at(tube.x + dx * tube.scale), at(center + dy * tube.scale));
                }
            }
        }
        int radiusX = overlap ? 18 : 8, radiusY = overlap ? 18 : 5;
        int colored = 0, total = 0;
        double red = 0, green = 0, blue = 0;
        for (int dy = -radiusY; dy <= radiusY; dy += 2) {
            for (int dx = -radiusX; dx <= radiusX; dx += 2) {
                int y = at(tube.y + (43 + 46 * (tube.capacity - 1 - slot) + dy) * tube.scale);
                int x = at(tube.x + dx * tube.scale);
                if (overlap && (dx * dx + dy * dy > 18 * 18 || covered(x, y))) continue;
                int rgb = rgb(x, y);
                total++;
                int min = min(rgb), max = max(rgb);
                // White, pastel and shaded balls also stand out against the dark glass.
                if (max < 64 || (max < 82 && max - min < 18)) continue;
                colored++;
                // Normalize most of the brightness variation from the ball's shading.
                double divisor = 156 + max * 0.4;
                red += ((rgb >> 16) & 255) / divisor;
                green += ((rgb >> 8) & 255) / divisor;
                blue += (rgb & 255) / divisor;
            }
        }
        if (colored < 4 || colored * 5 < total * 4) return null;
        return new ColorSample(red / colored, green / colored, blue / colored, overlap);
    }

    static int closest(ColorSample sample, List<ColorSample> palette) {
        int match = -1;
        double limit = Double.POSITIVE_INFINITY;
        for (int i = 0; i < palette.size(); i++) {
            double distance = sample.distance(palette.get(i));
            double tolerance = sample.peripheral || palette.get(i).peripheral ? 0.16 : 0.10;
            if (distance < tolerance && distance < limit) {
                match = i;
                limit = distance;
            }
        }
        return match;
    }

    private boolean gray(int x, int y) {
        int rgb = rgb(x, y);
        return !covered(x, y) && min(rgb) >= 55 && max(rgb) <= 189 && max(rgb) - min(rgb) <= 18;
    }

    private int rgb(int x, int y) {
        return x < 0 || x >= WIDTH || y < 0 || y >= height ? 0 : pixels[y * WIDTH + x];
    }

    private static int min(int rgb) {
        return Math.min((rgb >> 16) & 255, Math.min((rgb >> 8) & 255, rgb & 255));
    }

    private static int max(int rgb) {
        return Math.max((rgb >> 16) & 255, Math.max((rgb >> 8) & 255, rgb & 255));
    }

    private static int at(double value) {
        return (int) Math.round(value);
    }
}
