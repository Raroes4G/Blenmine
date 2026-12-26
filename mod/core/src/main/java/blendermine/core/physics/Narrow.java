package blendermine.core.physics;

/**
 * Where two solids touch: a direction (from the second to the first) and up to four places with how far apart they are there.
 * The separating axis of two convex solids is looked for among the normals of their faces and the products of their edges.
 */
final class Narrow {
    /** Of the last test. */
    final double[] normal = new double[3], points = new double[4 * 4];
    int count;

    private double[] in = new double[3 * 64], out = new double[3 * 64];
    private final double[] all = new double[4 * 64];

    /** The least separation along the normals of the faces of a, or more than {@code margin}. {@code found[0]}: which. */
    private static double faces(Posed a, Posed b, double margin, int[] found) {
        double best = -1e30;
        for (int f = 0; f < a.hull.faces.length; f++) {
            double nx = a.normals[f * 3], ny = a.normals[f * 3 + 1], nz = a.normals[f * 3 + 2];
            int c = a.hull.faces[f][0] * 3;
            double apart = b.least(nx, ny, nz) - (a.corners[c] * nx + a.corners[c + 1] * ny + a.corners[c + 2] * nz);
            if (apart > best) {
                best = apart;
                found[0] = f;
                if (apart > margin) {
                    return apart;
                }
            }
        }
        return best;
    }

    private final int[] faceA = new int[1], faceB = new int[1];

    /** @param surface b is a triangle of a surface: its own normal is the one to follow */
    boolean solids(Posed a, Posed b, double margin, boolean surface) {
        count = 0;
        double sb;
        if (surface) { // the side the middle of the body is on
            int c = 0;
            double d = (a.middle[0] - b.corners[c]) * b.normals[0] + (a.middle[1] - b.corners[c + 1]) * b.normals[1] + (a.middle[2] - b.corners[c + 2]) * b.normals[2];
            int f = d >= 0 ? 0 : 1;
            faceB[0] = f;
            double nx = b.normals[f * 3], ny = b.normals[f * 3 + 1], nz = b.normals[f * 3 + 2];
            sb = a.least(nx, ny, nz) - (b.corners[0] * nx + b.corners[1] * ny + b.corners[2] * nz);
        } else {
            sb = faces(b, a, margin, faceB);
        }
        if (sb > margin) {
            return false;
        }
        double sa = faces(a, b, margin, faceA);
        if (sa > margin) {
            return false;
        }
        // the edges
        double se = -1e30, ex = 0, ey = 0, ez = 0;
        int ea = -1, eb = -1;
        int[] ha = a.hull.edges, hb = b.hull.edges;
        double[] pa = a.corners, pb = b.corners;
        for (int i = 0; i < ha.length; i += 4) {
            int a0 = ha[i] * 3, a1 = ha[i + 1] * 3, fa = ha[i + 2] * 3, ga = ha[i + 3] * 3;
            double ux = pa[a1] - pa[a0], uy = pa[a1 + 1] - pa[a0 + 1], uz = pa[a1 + 2] - pa[a0 + 2];
            for (int j = 0; j < hb.length; j += 4) {
                int b0 = hb[j] * 3, b1 = hb[j + 1] * 3, fb = hb[j + 2] * 3, gb = hb[j + 3] * 3;
                double vx = pb[b1] - pb[b0], vy = pb[b1 + 1] - pb[b0 + 1], vz = pb[b1 + 2] - pb[b0 + 2];
                if (ga >= 0 && gb >= 0) { // on the sphere of directions, the arcs of the two edges have to cross
                    double cba = -(b.normals[fb] * ux + b.normals[fb + 1] * uy + b.normals[fb + 2] * uz), dba = -(b.normals[gb] * ux + b.normals[gb + 1] * uy + b.normals[gb + 2] * uz);
                    if (cba * dba >= 0) {
                        continue;
                    }
                    double adc = a.normals[fa] * vx + a.normals[fa + 1] * vy + a.normals[fa + 2] * vz, bdc = a.normals[ga] * vx + a.normals[ga + 1] * vy + a.normals[ga + 2] * vz;
                    if (adc * bdc >= 0 || cba * bdc <= 0 == orient(a, i, b, j)) {
                        continue;
                    }
                }
                double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx, length = nx * nx + ny * ny + nz * nz;
                if (length < 1e-6 * (ux * ux + uy * uy + uz * uz) * (vx * vx + vy * vy + vz * vz)) {
                    continue; // the same way
                }
                length = Math.sqrt(length);
                nx /= length;
                ny /= length;
                nz /= length;
                if (nx * (pa[a0] - a.middle[0]) + ny * (pa[a0 + 1] - a.middle[1]) + nz * (pa[a0 + 2] - a.middle[2]) < 0) {
                    nx = -nx;
                    ny = -ny;
                    nz = -nz;
                }
                double apart = nx * (pb[b0] - pa[a0]) + ny * (pb[b0 + 1] - pa[a0 + 1]) + nz * (pb[b0 + 2] - pa[a0 + 2]);
                if (apart <= se) {
                    continue;
                }
                if (apart > margin) {
                    if (b.least(nx, ny, nz) - greatest(a, nx, ny, nz) > margin) {
                        return false;
                    }
                    continue;
                }
                if (ga < 0 || gb < 0 || apart > Math.max(sa, sb)) { // it is only an axis if both are on their side of it
                    double real = b.least(nx, ny, nz) - greatest(a, nx, ny, nz);
                    if (real > margin) {
                        return false;
                    }
                    if (real < apart - 1e-4) {
                        continue;
                    }
                }
                se = apart;
                ex = nx;
                ey = ny;
                ez = nz;
                ea = i;
                eb = j;
            }
        }
        if (surface) {
            double other = Math.max(sa, se);
            if (sb < -0.25 && sb < other - 0.05) {
                return false; // beside the triangle, not on it: those of the side hold it
            }
            return clip(b, faceB[0], a, margin, false);
        }
        if (se > Math.max(sa, sb) + 0.01 && ea >= 0) {
            normal[0] = -ex; // towards a
            normal[1] = -ey;
            normal[2] = -ez;
            closest(pa, ha[ea] * 3, ha[ea + 1] * 3, pb, hb[eb] * 3, hb[eb + 1] * 3, se);
            return true;
        }
        return sb >= sa - 0.005 ? clip(b, faceB[0], a, margin, false) : clip(a, faceA[0], b, margin, true);
    }

    /** Whether the faces of the two edges go the same way round: only then may the test of the arcs say no. */
    private static boolean orient(Posed a, int i, Posed b, int j) {
        return turns(a, i) == turns(b, j);
    }

    private static boolean turns(Posed p, int e) {
        int[] h = p.hull.edges;
        int f = h[e + 2] * 3, g = h[e + 3] * 3, a = h[e] * 3, b = h[e + 1] * 3;
        double[] n = p.normals, c = p.corners;
        double x = n[f + 1] * n[g + 2] - n[f + 2] * n[g + 1], y = n[f + 2] * n[g] - n[f] * n[g + 2], z = n[f] * n[g + 1] - n[f + 1] * n[g];
        return x * (c[b] - c[a]) + y * (c[b + 1] - c[a + 1]) + z * (c[b + 2] - c[a + 2]) > 0;
    }

    private static double greatest(Posed p, double nx, double ny, double nz) {
        return -p.least(-nx, -ny, -nz);
    }

    private void closest(double[] a, int a0, int a1, double[] b, int b0, int b1, double apart) {
        double ux = a[a1] - a[a0], uy = a[a1 + 1] - a[a0 + 1], uz = a[a1 + 2] - a[a0 + 2], vx = b[b1] - b[b0], vy = b[b1 + 1] - b[b0 + 1], vz = b[b1 + 2] - b[b0 + 2];
        double wx = a[a0] - b[b0], wy = a[a0 + 1] - b[b0 + 1], wz = a[a0 + 2] - b[b0 + 2];
        double uu = ux * ux + uy * uy + uz * uz, uv = ux * vx + uy * vy + uz * vz, vv = vx * vx + vy * vy + vz * vz, uw = ux * wx + uy * wy + uz * wz,
                vw = vx * wx + vy * wy + vz * wz, d = uu * vv - uv * uv;
        double s = Math.clamp((uv * vw - vv * uw) / d, 0, 1), t = Math.clamp((uu * vw - uv * uw) / d, 0, 1);
        for (int k = 0; k < 3; k++) {
            points[k] = (a[a0 + k] + s * (a[a1 + k] - a[a0 + k]) + b[b0 + k] + t * (b[b1 + k] - b[b0 + k])) / 2;
        }
        points[3] = apart;
        count = 1;
    }

    /** The face of the other that looks at a face, cut by the sides of that one. */
    private boolean clip(Posed ref, int face, Posed other, double margin, boolean first) {
        double nx = ref.normals[face * 3], ny = ref.normals[face * 3 + 1], nz = ref.normals[face * 3 + 2];
        int best = 0;
        double least = 1e30;
        for (int f = 0; f < other.hull.faces.length; f++) {
            double d = nx * other.normals[f * 3] + ny * other.normals[f * 3 + 1] + nz * other.normals[f * 3 + 2];
            if (d < least) {
                least = d;
                best = f;
            }
        }
        int[] loop = other.hull.faces[best];
        int size = Math.min(loop.length, 40);
        for (int i = 0; i < size; i++) {
            System.arraycopy(other.corners, loop[i] * 3, in, i * 3, 3);
        }
        int[] sides = ref.hull.faces[face];
        double[] p = ref.corners;
        for (int i = 0; i < sides.length && size > 0; i++) {
            int a = sides[i] * 3, b = sides[(i + 1) % sides.length] * 3;
            double x = p[b] - p[a], y = p[b + 1] - p[a + 1], z = p[b + 2] - p[a + 2];
            double sx = y * nz - z * ny, sy = z * nx - x * nz, sz = x * ny - y * nx; // out of the face
            int kept = 0;
            for (int j = 0; j < size; j++) {
                int c = j * 3, d = (j + 1) % size * 3;
                double dc = (in[c] - p[a]) * sx + (in[c + 1] - p[a + 1]) * sy + (in[c + 2] - p[a + 2]) * sz,
                        dd = (in[d] - p[a]) * sx + (in[d + 1] - p[a + 1]) * sy + (in[d + 2] - p[a + 2]) * sz;
                if (dc <= 0 && kept < 63) {
                    System.arraycopy(in, c, out, kept++ * 3, 3);
                }
                if (dc <= 0 != dd <= 0 && kept < 63) {
                    double t = dc / (dc - dd);
                    for (int k = 0; k < 3; k++) {
                        out[kept * 3 + k] = in[c + k] + (in[d + k] - in[c + k]) * t;
                    }
                    kept++;
                }
            }
            double[] swap = in;
            in = out;
            out = swap;
            size = kept;
        }
        int c = sides[0] * 3, found = 0;
        double at = nx * p[c] + ny * p[c + 1] + nz * p[c + 2];
        for (int i = 0; i < size; i++) {
            double apart = nx * in[i * 3] + ny * in[i * 3 + 1] + nz * in[i * 3 + 2] - at;
            if (apart <= margin) {
                for (int k = 0; k < 3; k++) { // half way
                    all[found * 4 + k] = in[i * 3 + k] - (k == 0 ? nx : k == 1 ? ny : nz) * apart / 2;
                }
                all[found++ * 4 + 3] = apart;
            }
        }
        if (found == 0) {
            return false;
        }
        double sign = first ? -1 : 1;
        normal[0] = nx * sign;
        normal[1] = ny * sign;
        normal[2] = nz * sign;
        reduce(found, nx, ny, nz);
        return true;
    }

    /** Four of the places hold as well as all of them: the deepest, the farthest from it, and the widest triangle on each side. */
    private void reduce(int found, double nx, double ny, double nz) {
        if (found <= 4) {
            System.arraycopy(all, 0, points, 0, found * 4);
            count = found;
            return;
        }
        int a = 0, b = 0, c = -1, d = -1;
        for (int i = 1; i < found; i++) {
            a = all[i * 4 + 3] < all[a * 4 + 3] - 1e-6 ? i : a;
        }
        double most = -1;
        for (int i = 0; i < found; i++) {
            double l = square(i, a);
            if (l > most) {
                most = l;
                b = i;
            }
        }
        double left = 1e-9, right = -1e-9;
        for (int i = 0; i < found; i++) {
            double ux = all[b * 4] - all[a * 4], uy = all[b * 4 + 1] - all[a * 4 + 1], uz = all[b * 4 + 2] - all[a * 4 + 2];
            double vx = all[i * 4] - all[a * 4], vy = all[i * 4 + 1] - all[a * 4 + 1], vz = all[i * 4 + 2] - all[a * 4 + 2];
            double area = nx * (uy * vz - uz * vy) + ny * (uz * vx - ux * vz) + nz * (ux * vy - uy * vx);
            if (area > left) {
                left = area;
                c = i;
            } else if (area < right) {
                right = area;
                d = i;
            }
        }
        count = 0;
        for (int i : new int[] {a, b, c, d}) {
            if (i >= 0) {
                System.arraycopy(all, i * 4, points, count++ * 4, 4);
            }
        }
    }

    private double square(int i, int j) {
        double x = all[i * 4] - all[j * 4], y = all[i * 4 + 1] - all[j * 4 + 1], z = all[i * 4 + 2] - all[j * 4 + 2];
        return x * x + y * y + z * z;
    }

    /** A ball and a solid. */
    boolean ball(double[] at, double radius, Posed b, double margin, boolean surface) {
        count = 0;
        double best = -1e30;
        int face = 0;
        for (int f = 0; f < b.hull.faces.length; f++) {
            int c = b.hull.faces[f][0] * 3;
            double d = (at[0] - b.corners[c]) * b.normals[f * 3] + (at[1] - b.corners[c + 1]) * b.normals[f * 3 + 1] + (at[2] - b.corners[c + 2]) * b.normals[f * 3 + 2];
            if (d > best) {
                best = d;
                face = f;
            }
        }
        if (best > radius + margin) {
            return false;
        }
        // the nearest place of that face, or of its sides
        double nx = b.normals[face * 3], ny = b.normals[face * 3 + 1], nz = b.normals[face * 3 + 2];
        int[] loop = b.hull.faces[face];
        double px = at[0] - nx * best, py = at[1] - ny * best, pz = at[2] - nz * best, nearest = 1e30;
        double qx = px, qy = py, qz = pz;
        boolean inside = true;
        for (int i = 0; i < loop.length; i++) {
            int c = loop[i] * 3, d = loop[(i + 1) % loop.length] * 3;
            double x = b.corners[d] - b.corners[c], y = b.corners[d + 1] - b.corners[c + 1], z = b.corners[d + 2] - b.corners[c + 2];
            double rx = px - b.corners[c], ry = py - b.corners[c + 1], rz = pz - b.corners[c + 2];
            if (rx * (y * nz - z * ny) + ry * (z * nx - x * nz) + rz * (x * ny - y * nx) > 0) {
                inside = false;
                double t = Math.clamp((rx * x + ry * y + rz * z) / (x * x + y * y + z * z), 0, 1);
                double ex = b.corners[c] + x * t, ey = b.corners[c + 1] + y * t, ez = b.corners[c + 2] + z * t;
                double l = (px - ex) * (px - ex) + (py - ey) * (py - ey) + (pz - ez) * (pz - ez);
                if (l < nearest) {
                    nearest = l;
                    qx = ex;
                    qy = ey;
                    qz = ez;
                }
            }
        }
        double apart;
        if (inside) {
            apart = best - radius;
        } else {
            double dx = at[0] - qx, dy = at[1] - qy, dz = at[2] - qz, length = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (length > radius + margin) {
                return false;
            }
            if (length > 1e-9 && best > -1e-6 && !(surface && Math.abs(best) > 0.8 * length)) { // near the side of a triangle, its own normal: no bump
                nx = dx / length;
                ny = dy / length;
                nz = dz / length;
            }
            apart = length - radius;
        }
        normal[0] = nx;
        normal[1] = ny;
        normal[2] = nz;
        points[0] = qx;
        points[1] = qy;
        points[2] = qz;
        points[3] = apart;
        count = 1;
        return true;
    }

    boolean balls(double[] a, double ra, double[] b, double rb, double margin) {
        count = 0;
        double x = a[0] - b[0], y = a[1] - b[1], z = a[2] - b[2], length = Math.sqrt(x * x + y * y + z * z);
        if (length > ra + rb + margin) {
            return false;
        }
        normal[0] = length > 1e-9 ? x / length : 0;
        normal[1] = length > 1e-9 ? y / length : 1;
        normal[2] = length > 1e-9 ? z / length : 0;
        for (int k = 0; k < 3; k++) {
            points[k] = b[k] + normal[k] * rb;
        }
        points[3] = length - ra - rb;
        count = 1;
        return true;
    }
}
