package vn.ballsortbot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

final class BoardVision {
    static final int WIDTH = 460;
    private static final double[] WALL_PROBES = {1.0, 0.55, 0.40, 0.75};
    record Tube(double x, int y, double scale, int capacity) {
        int tapX() { return (int) Math.round(x); }
        int tapY() { return (int) Math.round(y + (43 + 20 * (capacity - 1)) * scale); }
    }
    record ColorSample(double red, double green, double blue) {
        double distance(ColorSample other) {
            double r = red - other.red, g = green - other.green, b = blue - other.blue;
            return Math.sqrt(r * r + g * g + b * b);
        }
    }
    record Layout(List<Tube> tubes, List<Tube> locked, List<ColorSample> palette, int height, Solver.Rules rules) {}
    record Reading(Layout layout, int[][] board) {}

    private final int[] pixels;
    private final int height;

    BoardVision(int[] pixels, int height) {
        this.pixels = pixels;
        this.height = height;
    }

    Reading read(Layout known) {
        if (height < WIDTH || (known != null && known.height != height)) return null;
        List<Tube> tubes = new ArrayList<>();
        List<Tube> locked = new ArrayList<>();
        List<ColorSample> palette = known == null ? new ArrayList<>() : new ArrayList<>(known.palette);
        if (known == null) {
            List<Tube> found = findTubes();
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
        boolean[] sealed = new boolean[tubes.size()];
        for (int i = 0; i < tubes.size(); i++) {
            Tube tube = tubes.get(i);
            int capacity = tube.capacity;
            if (!body(tube) || hasLock(tube)) return null;
            List<Integer> balls = new ArrayList<>(capacity);
            boolean gap = false;
            for (int slot = 0; slot < capacity; slot++) {
                ColorSample color = ball(tube, slot);
                if (color == null) {
                    if (questionBall(tube, slot)) {
                        if (gap) return null;
                        balls.add(Solver.UNKNOWN);
                        hidden++;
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
            sealed[i] = balls.size() == capacity && balls.stream().distinct().count() == 1 && cork(tube);
            if (!rim(tube) && !sealed[i]) return null;
        }
        if (palette.isEmpty()) return null;
        int[] totals = Arrays.copyOf(counts, palette.size());
        int[] capacities = known == null ? tubes.stream().mapToInt(Tube::capacity).toArray() : known.rules.capacities();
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
                while (j < sizes.length && (hidden == 0 ? sizes[j] != need : sizes[j] < need)) j++;
                if (j == sizes.length) return null;
                j++;
            }
        }
        Layout layout = new Layout(List.copyOf(tubes), List.copyOf(locked), List.copyOf(palette),
                height, new Solver.Rules(capacities, totals, hidden, sealed));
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
        if (tubes.size() >= 3) {
            double[] widths = tubes.stream().mapToDouble(Tube::scale).sorted().toArray();
            double median = widths[widths.length / 2];
            tubes.removeIf(tube -> Math.abs(tube.scale - median) > median * 0.15);
        }
        tubes.sort(Comparator.comparingInt(Tube::y));
        for (int start = 0; start < tubes.size();) {
            Tube first = tubes.get(start);
            int end = start + 1;
            while (end < tubes.size() && tubes.get(end).y - first.y <= 5 * first.scale) end++;
            tubes.subList(start, end).sort(Comparator.comparingDouble(Tube::x));
            start = end;
        }
        return tubes;
    }

    private boolean insideDetectedTube(List<Tube> tubes, double x, int y) {
        for (Tube tube : tubes) {
            if (Math.abs(x - tube.x) < 24 * tube.scale && y >= tube.y - 16 * tube.scale
                    && y < tube.y + (21 + 46 * tube.capacity) * tube.scale) return true;
        }
        return false;
    }

    private Tube detectTube(double center, int length, int y, int sideY, boolean capped) {
        int left = locateWall(center, length, sideY, -1);
        int right = locateWall(center, length, sideY, 1);
        if (left < 0 || right < 0) return null;
        double scale = (right - left) / 48.0;
        if (capped && (length < 53 * scale || length > 65 * scale)) return null;
        int maxCapacity = (int) ((height - y) / (46 * scale)) + 1;
        // Stop at the first gap in both glass walls, before a tube in the next row.
        int gap = 0;
        Tube probe = new Tube((left + right) / 2.0, capped ? y + at(10 * scale) : y, scale, 1);
        for (int dy = 30; dy < 46 * maxCapacity; dy += 4) {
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

    private int locateWall(double center, int length, int y, int sign) {
        int boundary = at(center + sign * length * 0.51);
        int inner = at(center + sign * length * 0.31);
        for (int x = boundary; x != inner; x -= sign) {
            if (gray(x, y) && gray(x, y + 3) && gray(x, y + 6)) {
                int end = x;
                while (end != inner && gray(end - sign, y)) end -= sign;
                return (x + end) / 2;
            }
        }
        return -1;
    }

    private boolean outline(Tube tube) {
        return body(tube) && rim(tube);
    }

    private boolean rim(Tube tube) {
        int clear = 0;
        for (int dx = -16; dx <= 16; dx += 8) {
            int pixel = rgb(at(tube.x + dx * tube.scale), at(tube.y + 10 * tube.scale));
            if (max(pixel) < 70) clear++;
        }
        return clear >= 3 && edge(tube, 0, 1, 0, 4) && edge(tube, -15, 1, 0, 4) && edge(tube, 15, 1, 0, 4);
    }

    private boolean body(Tube tube) {
        int extension = 46 * (tube.capacity - 4);
        int sidePairs = 0;
        for (int dy = 30; dy <= 180 + extension; dy += 15) {
            if (edge(tube, -24, dy, 2, 3) && edge(tube, 24, dy, 2, 3)) sidePairs++;
        }
        return sidePairs >= Math.max(1, 9 + extension / 15)
                && edge(tube, -24, 162 + extension, 3, 3) && edge(tube, 24, 162 + extension, 3, 3)
                && edge(tube, 0, 205 + extension, 1, 11)
                && edge(tube, -17, 197 + extension, 3, 10) && edge(tube, 17, 197 + extension, 3, 10);
    }

    private boolean cork(Tube tube) {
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
        return red >= 150 && red - green >= 30 && red - green <= 100 && green - blue >= 28 && blue >= 42;
    }

    private boolean edge(Tube tube, int dx, int dy, int toleranceX, int toleranceY) {
        int x = at(tube.x + dx * tube.scale), y = at(tube.y + dy * tube.scale);
        int tx = (int) Math.ceil(toleranceX * tube.scale);
        int ty = (int) Math.ceil(toleranceY * tube.scale);
        for (int ay = y - ty; ay <= y + ty; ay++) {
            for (int ax = x - tx; ax <= x + tx; ax++) {
                if (gray(ax, ay)) return true;
            }
        }
        return false;
    }

    private boolean hasLock(Tube tube) {
        int white = 0;
        int total = 0;
        int offset = 23 * (tube.capacity - 4);
        for (int dy = 82 + offset; dy <= 120 + offset; dy += 2) {
            for (int dx = -13; dx <= 13; dx += 2) {
                int rgb = rgb(at(tube.x + dx * tube.scale), at(tube.y + dy * tube.scale));
                if (min(rgb) >= 190 && max(rgb) - min(rgb) < 30) white++;
                total++;
            }
        }
        return white > total * 0.25;
    }

    private boolean questionBall(Tube tube, int slot) {
        int center = 43 + 46 * (tube.capacity - 1 - slot);
        int neutral = 0, white = 0, samples = 0;
        for (int dy = -12; dy <= 12; dy += 2) {
            for (int dx = -12; dx <= 12; dx += 2) {
                int pixel = rgb(at(tube.x + dx * tube.scale), at(tube.y + (center + dy) * tube.scale));
                samples++;
                if (max(pixel) - min(pixel) > 22) continue;
                if (min(pixel) >= 70 && max(pixel) < 205) neutral++;
                if (min(pixel) >= 205 && Math.abs(dx) <= 9) white++;
            }
        }
        return neutral > samples * 0.60 && white >= 4;
    }

    private ColorSample ball(Tube tube, int slot) {
        int colored = 0, total = 0;
        double red = 0, green = 0, blue = 0;
        for (int dy = -5; dy <= 5; dy += 2) {
            for (int dx = -8; dx <= 8; dx += 2) {
                int y = at(tube.y + (43 + 46 * (tube.capacity - 1 - slot) + dy) * tube.scale);
                int rgb = rgb(at(tube.x + dx * tube.scale), y);
                total++;
                int min = min(rgb), max = max(rgb);
                if (max < 74 || max - min < 34 || (max - min) * 3 < max) continue;
                colored++;
                // Normalize most of the brightness variation from the ball's shading.
                double divisor = 156 + max * 0.4;
                red += ((rgb >> 16) & 255) / divisor;
                green += ((rgb >> 8) & 255) / divisor;
                blue += (rgb & 255) / divisor;
            }
        }
        if (colored * 5 < total * 4) return null;
        return new ColorSample(red / colored, green / colored, blue / colored);
    }

    private static int closest(ColorSample sample, List<ColorSample> palette) {
        int match = -1;
        double limit = 0.16;
        for (int i = 0; i < palette.size(); i++) {
            double distance = sample.distance(palette.get(i));
            if (distance < limit) {
                match = i;
                limit = distance;
            }
        }
        return match;
    }

    private boolean gray(int x, int y) {
        int rgb = rgb(x, y);
        return min(rgb) >= 55 && max(rgb) <= 189 && max(rgb) - min(rgb) <= 18;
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
