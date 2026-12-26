package blendermine.core.physics;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * A cloth, or hair: particles held together, that fall, that the wind takes, and that what is around stops. Places are in the
 * axes of the world, from an origin of its own. Nothing of the game is known here: who calls says what stands in the way.
 */
public final class Cloth {
    /** What stands in the way of a place: puts it back outside, in p (x, y, z), and says whether it did. */
    public interface Obstacle {
        boolean push(float[] p, int at);
    }

    /** The wind at a place and a time: adds it to out. */
    public interface Wind {
        void at(float x, float y, float z, double time, float[] out);
    }

    /** What is around, and how much the cloth minds: see {@code cloth.py}. */
    public record Fabric(float wind, float weight, float stiff, float keep, float damp) {}

    private static final float STEP = 1 / 60F, GRAVITY = 9.8F * 1.4F;
    /** Many small steps hold a cloth better than many turns in a large one. */
    private static final int MAX_STEPS = 4, PARTS = 6, TURNS = 2;
    private static final float SMALL = STEP / PARTS;

    public final int count;
    /** Where each is at rest, in the axes of the object; how much it is held. */
    private final float[] rest, held;
    private final int[] triangles, links, bends;
    private final float[] linkLengths, bendLengths;
    /** Where they are, and where they were a step ago. */
    public final float[] now, before;
    private final float[] target, last, pushes, area;
    /** What holds each particle, the nearest along the cloth, and how far it is there: it never goes farther. */
    private final int[] ties;
    private final float[] tieLengths;
    private boolean started;
    private double time = -1, left;
    private boolean backwards;

    /** @param triangles three vertices each, or none for strands: then points in a row, so many for each strand */
    public Cloth(float[] rest, float[] held, int[] triangles, int points) {
        count = rest.length / 3;
        this.rest = rest;
        this.held = held;
        this.triangles = triangles;
        now = new float[count * 3];
        before = new float[count * 3];
        target = new float[count * 3];
        last = new float[count * 3];
        pushes = new float[count * 3];
        area = new float[count];
        int[] links, bends;
        if (points > 0) {
            links = new int[count / points * (points - 1) * 2];
            bends = new int[count / points * Math.max(0, points - 2) * 2];
            for (int s = 0, l = 0, b = 0; s < count / points; s++) {
                for (int i = 0; i + 1 < points; i++) {
                    links[l++] = s * points + i;
                    links[l++] = s * points + i + 1;
                    if (i + 2 < points) {
                        bends[b++] = s * points + i;
                        bends[b++] = s * points + i + 2;
                    }
                }
            }
        } else {
            Map<Long, Integer> opposite = new HashMap<>();
            int[] l = new int[triangles.length * 2], b = new int[triangles.length * 2];
            int nl = 0, nb = 0;
            for (int t = 0; t + 2 < triangles.length; t += 3) {
                for (int k = 0; k < 3; k++) {
                    int p = triangles[t + k], q = triangles[t + (k + 1) % 3], r = triangles[t + (k + 2) % 3];
                    long key = (long) Math.min(p, q) << 32 | Math.max(p, q);
                    Integer other = opposite.putIfAbsent(key, r);
                    if (other == null) {
                        l[nl++] = p;
                        l[nl++] = q;
                    } else if (other != r) {
                        b[nb++] = other;
                        b[nb++] = r;
                    }
                }
            }
            links = Arrays.copyOf(l, nl);
            bends = Arrays.copyOf(b, nb);
        }
        this.links = links;
        this.bends = bends;
        linkLengths = lengths(links);
        bendLengths = lengths(bends);
        ties = new int[count];
        tieLengths = new float[count];
        tie();
    }

    private void tie() {
        int[] starts = new int[count + 1];
        for (int v : links) {
            starts[v + 1]++;
        }
        for (int i = 0; i < count; i++) {
            starts[i + 1] += starts[i];
        }
        int[] fill = Arrays.copyOf(starts, count), others = new int[links.length], which = new int[links.length];
        for (int i = 0; i < linkLengths.length; i++) {
            int a = links[i * 2], b = links[i * 2 + 1];
            others[fill[a]] = b;
            which[fill[a]++] = i;
            others[fill[b]] = a;
            which[fill[b]++] = i;
        }
        Arrays.fill(ties, -1);
        Arrays.fill(tieLengths, Float.MAX_VALUE);
        record Reached(int at, float far) {}
        java.util.PriorityQueue<Reached> next = new java.util.PriorityQueue<>(java.util.Comparator.comparingDouble(Reached::far));
        for (int i = 0; i < count; i++) {
            if (held[i] > 0.999F) {
                ties[i] = i;
                tieLengths[i] = 0;
                next.add(new Reached(i, 0));
            }
        }
        while (!next.isEmpty()) {
            Reached one = next.poll();
            if (one.far > tieLengths[one.at]) {
                continue;
            }
            for (int k = starts[one.at]; k < starts[one.at + 1]; k++) {
                float far = one.far + linkLengths[which[k]];
                if (far < tieLengths[others[k]] - 1e-7F) {
                    tieLengths[others[k]] = far;
                    ties[others[k]] = ties[one.at];
                    next.add(new Reached(others[k], far));
                }
            }
        }
    }

    /** Nobody is farther from what holds it than the cloth is long: a few turns are enough, even for a large one. */
    private void stay(float scale) {
        for (int i = 0; i < count; i++) {
            if (ties[i] < 0 || ties[i] == i) {
                continue;
            }
            int a = ties[i] * 3, o = i * 3;
            float x = now[o] - now[a], y = now[o + 1] - now[a + 1], z = now[o + 2] - now[a + 2], length = (float) Math.sqrt(x * x + y * y + z * z), most = tieLengths[i] * scale;
            if (length > most) {
                float by = most / length;
                now[o] = now[a] + x * by;
                now[o + 1] = now[a + 1] + y * by;
                now[o + 2] = now[a + 2] + z * by;
            }
        }
    }

    private float[] lengths(int[] pairs) {
        float[] out = new float[pairs.length / 2];
        for (int i = 0; i < out.length; i++) {
            int a = pairs[i * 2] * 3, b = pairs[i * 2 + 1] * 3;
            float x = rest[a] - rest[b], y = rest[a + 1] - rest[b + 1], z = rest[a + 2] - rest[b + 2];
            out[i] = (float) Math.sqrt(x * x + y * y + z * z);
        }
        return out;
    }

    /** It is somewhere else at once: it begins again there. */
    public void reset() {
        started = false;
    }

    /** Everything moved by so much: another origin. */
    public void shift(float x, float y, float z) {
        for (float[] places : new float[][] {now, before, last}) {
            for (int i = 0; i < places.length; i += 3) {
                places[i] += x;
                places[i + 1] += y;
                places[i + 2] += z;
            }
        }
    }

    /**
     * On to a time, in seconds.
     *
     * @param place from the axes of the object to those of the world: 3 rows of 4
     * @param scale how much larger than at rest it is there
     */
    public void move(double to, float[] place, float scale, Fabric fabric, Wind wind, Obstacle obstacle) {
        for (int i = 0; i < count; i++) {
            float x = rest[i * 3], y = rest[i * 3 + 1], z = rest[i * 3 + 2];
            for (int k = 0; k < 3; k++) {
                target[i * 3 + k] = place[k * 4] * x + place[k * 4 + 1] * y + place[k * 4 + 2] * z + place[k * 4 + 3];
            }
        }
        if (!started || to < time - 0.5 || to - time > 3) {
            started = true;
            System.arraycopy(target, 0, now, 0, now.length);
            System.arraycopy(target, 0, before, 0, now.length);
            System.arraycopy(target, 0, last, 0, now.length);
            time = to;
            left = 0;
            for (int i = 0; i < 60; i++) { // it hangs already when it is first seen
                step(to, 1, scale, fabric, wind, obstacle);
            }
            return;
        }
        left = Math.min(left + Math.max(0, to - time), MAX_STEPS * STEP);
        time = Math.max(time, to);
        int steps = (int) (left / STEP);
        for (int i = 1; i <= steps; i++) {
            step(time, (float) i / steps, scale, fabric, wind, obstacle);
        }
        left -= steps * STEP;
        if (steps > 0) {
            System.arraycopy(target, 0, last, 0, last.length);
        }
    }

    private void step(double time, float part, float scale, Fabric fabric, Wind wind, Obstacle obstacle) {
        Arrays.fill(pushes, 0);
        Arrays.fill(area, 0);
        float[] blows = new float[3];
        float grip = 5.5F * fabric.wind / fabric.weight;
        for (int t = 0; t + 2 < triangles.length; t += 3) {
            int a = triangles[t] * 3, b = triangles[t + 1] * 3, c = triangles[t + 2] * 3;
            float ux = now[b] - now[a], uy = now[b + 1] - now[a + 1], uz = now[b + 2] - now[a + 2], vx = now[c] - now[a], vy = now[c + 1] - now[a + 1], vz = now[c + 2] - now[a + 2];
            float nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx, size = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (size < 1e-9F) {
                continue;
            }
            nx /= size;
            ny /= size;
            nz /= size;
            Arrays.fill(blows, 0);
            wind.at((now[a] + now[b] + now[c]) / 3, (now[a + 1] + now[b + 1] + now[c + 1]) / 3, (now[a + 2] + now[b + 2] + now[c + 2]) / 3, time, blows);
            float rx = blows[0] - speed(a, b, c, 0), ry = blows[1] - speed(a, b, c, 1), rz = blows[2] - speed(a, b, c, 2);
            float much = Math.clamp(rx * nx + ry * ny + rz * nz, -40, 40) * size;
            for (int v : new int[] {a, b, c}) {
                // across it, and a little along it
                pushes[v] += nx * much + rx * 0.06F * size;
                pushes[v + 1] += ny * much + ry * 0.06F * size;
                pushes[v + 2] += nz * much + rz * 0.06F * size;
                area[v / 3] += size;
            }
        }
        float slow = (float) Math.pow(1 - fabric.damp * 0.9, SMALL * 4);
        for (int i = 0; i < count; i++) {
            int o = i * 3;
            if (triangles.length == 0) {
                Arrays.fill(blows, 0);
                wind.at(now[o], now[o + 1], now[o + 2], time, blows);
                for (int k = 0; k < 3; k++) {
                    pushes[o + k] = (blows[k] - (now[o + k] - before[o + k]) / SMALL) * 0.6F;
                }
                area[i] = 1;
            }
            float share = area[i] <= 0 ? 0 : grip / area[i];
            for (int k = 0; k < 3; k++) {
                pushes[o + k] = (Math.clamp(pushes[o + k] * share, -160, 160) - (k == 1 ? GRAVITY : 0)) * SMALL * SMALL;
            }
        }
        float keep = fabric.keep <= 0 ? 0 : 1 - (float) Math.pow(1 - Math.min(0.995F, fabric.keep), SMALL * 12);
        for (int small = 0; small < PARTS; small++) {
            for (int o = 0; o < now.length; o++) {
                float at = now[o];
                now[o] = at + (at - before[o]) * slow + pushes[o];
                before[o] = at;
            }
            for (int turn = 0; turn < TURNS; turn++) {
                hold(part, turn == 0 ? keep : 0);
                stay(scale);
                pull(links, linkLengths, scale, 1);
            }
            if (fabric.stiff > 0) {
                pull(bends, bendLengths, scale, fabric.stiff * 0.5F);
            }
        }
        if (obstacle != null) {
            for (int i = 0; i < count; i++) {
                if (held[i] < 0.999F && obstacle.push(now, i * 3)) {
                    for (int k = 0; k < 3; k++) { // what touches something does not slide well
                        before[i * 3 + k] += (now[i * 3 + k] - before[i * 3 + k]) * 0.7F;
                    }
                }
            }
        }
        hold(part, 0);
    }

    private float speed(int a, int b, int c, int k) {
        return (now[a + k] + now[b + k] + now[c + k] - before[a + k] - before[b + k] - before[c + k]) / 3 / SMALL;
    }

    private void hold(float part, float keep) {
        for (int i = 0; i < count; i++) {
            float much = Math.max(held[i], keep);
            for (int k = 0; much > 0 && k < 3; k++) {
                int o = i * 3 + k;
                now[o] += (last[o] + (target[o] - last[o]) * part - now[o]) * much;
            }
        }
    }

    private void pull(int[] pairs, float[] lengths, float scale, float much) {
        backwards = !backwards; // what is at an end of the list is not always the last
        for (int j = 0; j < lengths.length; j++) {
            int i = backwards ? lengths.length - 1 - j : j, p = pairs[i * 2], q = pairs[i * 2 + 1], a = p * 3, b = q * 3;
            float free = 1 - held[p], other = 1 - held[q], sum = free + other;
            if (sum <= 1e-6F) {
                continue;
            }
            float x = now[b] - now[a], y = now[b + 1] - now[a + 1], z = now[b + 2] - now[a + 2], length = (float) Math.sqrt(x * x + y * y + z * z);
            if (length < 1e-9F) {
                continue;
            }
            float by = (length - lengths[i] * scale) / length * much / sum;
            now[a] += x * by * free;
            now[a + 1] += y * by * free;
            now[a + 2] += z * by * free;
            now[b] -= x * by * other;
            now[b + 1] -= y * by * other;
            now[b + 2] -= z * by * other;
        }
    }

    /** How much longer than at rest its longest link is: for the tests. */
    public float stretch(float scale) {
        float most = 0;
        for (int i = 0; i < linkLengths.length; i++) {
            int a = links[i * 2] * 3, b = links[i * 2 + 1] * 3;
            float x = now[a] - now[b], y = now[a + 1] - now[b + 1], z = now[a + 2] - now[b + 2];
            most = Math.max(most, (float) Math.sqrt(x * x + y * y + z * z) / Math.max(1e-6F, linkLengths[i] * scale));
        }
        return most;
    }
}
