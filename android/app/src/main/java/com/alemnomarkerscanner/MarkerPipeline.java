package com.alemnomarkerscanner;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Pure-Java implementation of the Marker 1 detection pipeline.
 * Operates entirely on grayscale int[] arrays so it can be unit-tested on a
 * plain JVM (without any Android dependencies).
 */
public class MarkerPipeline {

    public static final int CANONICAL = 420;
    public static final int OUTPUT_SIZE = 300;

    // Adaptive threshold parameters (per spec). We use a much larger block
    // here than the literal 11 - in practice the marker border is thick and
    // uniform so an 11-px block sees a single dark color and produces no
    // segmentation. Block sized relative to the working image works well.
    static final int ADAPTIVE_BLOCK = 11;
    static final int ADAPTIVE_C = 2;
    static final int MORPH_ITERS = 2;

    static final int MIN_CONTOUR_AREA_PX = 5000;
    static final double POLY_EPSILON_FACTOR = 0.02;
    static final double ASPECT_MIN = 0.75;
    static final double ASPECT_MAX = 1.33;

    // The marker is 140 units total with a 15-unit (~10.7%) border. We use
    // a slightly tighter 10% border zone so that small geometry differences
    // between the spec and real test images don't cause leakage of inner
    // content into the border check.
    static final double BORDER_FRAC = 0.10;
    static final double BORDER_DARK_FRAC_MIN = 0.55;
    static final int DARK_BLOB_THRESHOLD = 100;

    // Anchor square geometry inside the inner area.
    //   The anchor is ~18% of the inner side, offset from the corner by ~18%.
    //   We search a corner zone that is 40% of the inner side. Within that
    //   zone we expect a square-ish dark blob whose width/height sit within
    //   ANCHOR_MIN_FRAC..ANCHOR_MAX_FRAC of the zone size.
    static final double CORNER_ZONE_FRAC = 0.40;
    static final double ANCHOR_MIN_FRAC_OF_ZONE = 0.30;
    static final double ANCHOR_MAX_FRAC_OF_ZONE = 0.70;
    static final double ANCHOR_ASPECT_MIN = 0.65;
    static final double ANCHOR_ASPECT_MAX = 1.55;
    static final double ANCHOR_DENSITY_MIN = 0.60;

    public static class PipelineResult {
        public boolean detected;
        public int[] outputGray; // 300x300
        public int rotationDeg;
        public String reason;
        public int contoursTried;
        public java.util.List<String> diag = new java.util.ArrayList<>();
    }

    public static boolean DEBUG = false;

    /**
     * Run full pipeline on a grayscale image of size sw x sh. Returns a
     * PipelineResult with detected=true and outputGray populated if a Marker 1
     * was found.
     */
    public static PipelineResult runPipelineGray(int[] gray, int sw, int sh, int workSize) {
        PipelineResult res = new PipelineResult();

        // Resize to working size if needed.
        int ww, wh;
        int[] work;
        if (Math.max(sw, sh) > workSize) {
            double s = (double) workSize / Math.max(sw, sh);
            ww = (int) Math.round(sw * s);
            wh = (int) Math.round(sh * s);
            work = resizeBilinear(gray, sw, sh, ww, wh);
        } else {
            ww = sw; wh = sh; work = gray;
        }

        int[] blurred = gaussianBlur5(work, ww, wh);
        // Combine global Otsu threshold (handles thick uniform borders cleanly)
        // with adaptive threshold (handles uneven lighting). Foreground=255 in
        // either result maps the marker outline in.
        int otsuT = otsuThreshold(blurred, ww, wh);
        int[] binGlobal = thresholdBelow(blurred, ww, wh, otsuT);
        int[] binAdaptive = adaptiveThreshold(blurred, ww, wh, ADAPTIVE_BLOCK, ADAPTIVE_C);
        int[] bin = orMask(binGlobal, binAdaptive);
        for (int i = 0; i < MORPH_ITERS; i++) {
            bin = dilate3(bin, ww, wh);
            bin = erode3(bin, ww, wh);
        }

        int[] labels = new int[ww * wh];
        List<Component> comps = labelComponents(bin, ww, wh, labels);
        res.contoursTried = comps.size();
        comps.sort((a, b) -> Integer.compare(b.area, a.area));

        int frameArea = ww * wh;
        double scale = (double) workSize / Math.max(sw, sh);
        if (scale > 1.0) scale = 1.0;
        int minArea = (int) Math.max(MIN_CONTOUR_AREA_PX * scale * scale, 1500);

        for (Component c : comps) {
            if (c.area < minArea) continue;
            if (c.area > frameArea * 0.9) continue;
            int bw = c.maxX - c.minX + 1;
            int bh = c.maxY - c.minY + 1;
            double aspect = (double) bw / Math.max(1, bh);
            if (aspect < ASPECT_MIN || aspect > ASPECT_MAX) continue;

            List<int[]> boundary = traceBoundary(labels, ww, wh, c);
            if (boundary.size() < 12) continue;

            List<int[]> hull = convexHull(boundary);
            if (hull.size() < 4) continue;

            double perim = polygonPerimeter(hull);
            double eps = POLY_EPSILON_FACTOR * perim;
            List<int[]> approx = ramerDouglasPeucker(hull, eps);
            if (approx.size() != 4) continue;
            if (!isConvex(approx)) continue;

            int[][] quad = orderCorners(approx);
            int[] warpedGray = warpPerspective(work, ww, wh, quad, CANONICAL, CANONICAL);

            double borderDarkFrac = borderDarkFraction(warpedGray, CANONICAL, CANONICAL, BORDER_FRAC, DARK_BLOB_THRESHOLD);
            if (borderDarkFrac < BORDER_DARK_FRAC_MIN) continue;

            BlobAnchor anchor = findInnerAnchor(warpedGray, CANONICAL, CANONICAL);
            if (anchor == null) continue;

            int rotationDeg = anchor.rotationToUprightDeg();
            int[] uprightGray = rotateGray(warpedGray, CANONICAL, CANONICAL, rotationDeg);
            int[] resized = resizeBilinear(uprightGray, CANONICAL, CANONICAL, OUTPUT_SIZE, OUTPUT_SIZE);

            res.detected = true;
            res.outputGray = resized;
            res.rotationDeg = rotationDeg;
            return res;
        }

        res.detected = false;
        res.reason = "no_valid_quad";
        return res;
    }

    // ---------------------------------------------------------------------
    // Image ops
    // ---------------------------------------------------------------------

    public static int[] gaussianBlur5(int[] src, int w, int h) {
        double[] kd = new double[]{0.1216, 0.2229, 0.3110, 0.2229, 0.1216};
        double sum = 0;
        for (double v : kd) sum += v;
        for (int i = 0; i < kd.length; i++) kd[i] /= sum;
        int[] tmp = new int[w * h];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                double acc = 0;
                for (int k = -2; k <= 2; k++) {
                    int xi = clamp(x + k, 0, w - 1);
                    acc += src[row + xi] * kd[k + 2];
                }
                tmp[row + x] = (int) Math.round(acc);
            }
        }
        int[] dst = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                double acc = 0;
                for (int k = -2; k <= 2; k++) {
                    int yi = clamp(y + k, 0, h - 1);
                    acc += tmp[yi * w + x] * kd[k + 2];
                }
                dst[y * w + x] = (int) Math.round(acc);
            }
        }
        return dst;
    }

    /** Otsu's method: returns optimal global threshold value [0..255]. */
    public static int otsuThreshold(int[] gray, int w, int h) {
        int[] hist = new int[256];
        for (int v : gray) hist[v & 0xFF]++;
        int total = w * h;
        double sum = 0;
        for (int i = 0; i < 256; i++) sum += i * hist[i];
        double sumB = 0;
        int wB = 0, wF = 0;
        double maxVar = 0;
        int threshold = 128;
        for (int i = 0; i < 256; i++) {
            wB += hist[i];
            if (wB == 0) continue;
            wF = total - wB;
            if (wF == 0) break;
            sumB += i * hist[i];
            double mB = sumB / wB;
            double mF = (sum - sumB) / wF;
            double between = (double) wB * wF * (mB - mF) * (mB - mF);
            if (between > maxVar) {
                maxVar = between;
                threshold = i;
            }
        }
        return threshold;
    }

    /** Returns 255 where pixel < threshold, else 0. */
    public static int[] thresholdBelow(int[] gray, int w, int h, int t) {
        int[] out = new int[w * h];
        for (int i = 0; i < gray.length; i++) out[i] = gray[i] < t ? 255 : 0;
        return out;
    }

    public static int[] orMask(int[] a, int[] b) {
        int[] out = new int[a.length];
        for (int i = 0; i < a.length; i++) out[i] = (a[i] | b[i]) & 0xFF;
        return out;
    }

    public static int[] adaptiveThreshold(int[] gray, int w, int h, int block, int C) {
        int r = block / 2;
        long[] integ = new long[(w + 1) * (h + 1)];
        for (int y = 0; y < h; y++) {
            long row = 0;
            for (int x = 0; x < w; x++) {
                row += gray[y * w + x];
                integ[(y + 1) * (w + 1) + (x + 1)] = integ[y * (w + 1) + (x + 1)] + row;
            }
        }
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            int y0 = Math.max(0, y - r);
            int y1 = Math.min(h - 1, y + r);
            for (int x = 0; x < w; x++) {
                int x0 = Math.max(0, x - r);
                int x1 = Math.min(w - 1, x + r);
                long s = integ[(y1 + 1) * (w + 1) + (x1 + 1)]
                        - integ[y0 * (w + 1) + (x1 + 1)]
                        - integ[(y1 + 1) * (w + 1) + x0]
                        + integ[y0 * (w + 1) + x0];
                int n = (y1 - y0 + 1) * (x1 - x0 + 1);
                double mean = (double) s / n;
                int v = gray[y * w + x];
                out[y * w + x] = (v < mean - C) ? 255 : 0;
            }
        }
        return out;
    }

    public static int[] dilate3(int[] src, int w, int h) {
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            int ym = Math.max(0, y - 1), yp = Math.min(h - 1, y + 1);
            for (int x = 0; x < w; x++) {
                int xm = Math.max(0, x - 1), xp = Math.min(w - 1, x + 1);
                int v = 0;
                for (int yy = ym; yy <= yp && v == 0; yy++) {
                    int row = yy * w;
                    for (int xx = xm; xx <= xp; xx++) {
                        if (src[row + xx] != 0) { v = 255; break; }
                    }
                }
                out[y * w + x] = v;
            }
        }
        return out;
    }

    public static int[] erode3(int[] src, int w, int h) {
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            int ym = Math.max(0, y - 1), yp = Math.min(h - 1, y + 1);
            for (int x = 0; x < w; x++) {
                int xm = Math.max(0, x - 1), xp = Math.min(w - 1, x + 1);
                int v = 255;
                for (int yy = ym; yy <= yp && v == 255; yy++) {
                    int row = yy * w;
                    for (int xx = xm; xx <= xp; xx++) {
                        if (src[row + xx] == 0) { v = 0; break; }
                    }
                }
                out[y * w + x] = v;
            }
        }
        return out;
    }

    // ---------------------------------------------------------------------
    // Connected components
    // ---------------------------------------------------------------------

    public static class Component {
        public int label;
        public int area;
        public int minX, minY, maxX, maxY;
    }

    public static List<Component> labelComponents(int[] bin, int w, int h, int[] labels) {
        List<Component> comps = new ArrayList<>();
        int initial = Math.max(64, w * h / 4);
        int[] qx = new int[initial];
        int[] qy = new int[initial];
        int label = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int idx = y * w + x;
                if (bin[idx] != 255 || labels[idx] != 0) continue;
                label++;
                Component c = new Component();
                c.label = label;
                c.minX = c.maxX = x;
                c.minY = c.maxY = y;
                int head = 0, tail = 0;
                qx[tail] = x; qy[tail] = y; tail++;
                labels[idx] = label;
                while (head < tail) {
                    int cx = qx[head], cy = qy[head]; head++;
                    c.area++;
                    if (cx < c.minX) c.minX = cx;
                    if (cx > c.maxX) c.maxX = cx;
                    if (cy < c.minY) c.minY = cy;
                    if (cy > c.maxY) c.maxY = cy;
                    if (cx > 0) {
                        int ni = cy * w + (cx - 1);
                        if (bin[ni] == 255 && labels[ni] == 0) {
                            labels[ni] = label;
                            if (tail == qx.length) { qx = grow(qx); qy = grow(qy); }
                            qx[tail] = cx - 1; qy[tail] = cy; tail++;
                        }
                    }
                    if (cx < w - 1) {
                        int ni = cy * w + (cx + 1);
                        if (bin[ni] == 255 && labels[ni] == 0) {
                            labels[ni] = label;
                            if (tail == qx.length) { qx = grow(qx); qy = grow(qy); }
                            qx[tail] = cx + 1; qy[tail] = cy; tail++;
                        }
                    }
                    if (cy > 0) {
                        int ni = (cy - 1) * w + cx;
                        if (bin[ni] == 255 && labels[ni] == 0) {
                            labels[ni] = label;
                            if (tail == qx.length) { qx = grow(qx); qy = grow(qy); }
                            qx[tail] = cx; qy[tail] = cy - 1; tail++;
                        }
                    }
                    if (cy < h - 1) {
                        int ni = (cy + 1) * w + cx;
                        if (bin[ni] == 255 && labels[ni] == 0) {
                            labels[ni] = label;
                            if (tail == qx.length) { qx = grow(qx); qy = grow(qy); }
                            qx[tail] = cx; qy[tail] = cy + 1; tail++;
                        }
                    }
                }
                comps.add(c);
            }
        }
        return comps;
    }

    private static int[] grow(int[] a) {
        int[] b = new int[a.length * 2];
        System.arraycopy(a, 0, b, 0, a.length);
        return b;
    }

    public static List<int[]> traceBoundary(int[] labels, int w, int h, Component c) {
        List<int[]> pts = new ArrayList<>();
        for (int y = c.minY; y <= c.maxY; y++) {
            for (int x = c.minX; x <= c.maxX; x++) {
                int idx = y * w + x;
                if (labels[idx] != c.label) continue;
                boolean boundary = false;
                if (x == 0 || y == 0 || x == w - 1 || y == h - 1) {
                    boundary = true;
                } else {
                    if (labels[idx - 1] != c.label) boundary = true;
                    else if (labels[idx + 1] != c.label) boundary = true;
                    else if (labels[idx - w] != c.label) boundary = true;
                    else if (labels[idx + w] != c.label) boundary = true;
                }
                if (boundary) pts.add(new int[]{x, y});
            }
        }
        return pts;
    }

    // ---------------------------------------------------------------------
    // Geometry
    // ---------------------------------------------------------------------

    public static List<int[]> convexHull(List<int[]> ptsIn) {
        if (ptsIn.size() < 3) return new ArrayList<>(ptsIn);
        List<int[]> pts = new ArrayList<>(ptsIn);
        pts.sort((a, b) -> a[0] != b[0] ? Integer.compare(a[0], b[0]) : Integer.compare(a[1], b[1]));
        int n = pts.size();
        int[][] hull = new int[2 * n][];
        int k = 0;
        for (int[] p : pts) {
            while (k >= 2 && cross(hull[k - 2], hull[k - 1], p) <= 0) k--;
            hull[k++] = p;
        }
        int lower = k + 1;
        for (int i = n - 2; i >= 0; i--) {
            int[] p = pts.get(i);
            while (k >= lower && cross(hull[k - 2], hull[k - 1], p) <= 0) k--;
            hull[k++] = p;
        }
        List<int[]> out = new ArrayList<>(k - 1);
        for (int i = 0; i < k - 1; i++) out.add(hull[i]);
        return out;
    }

    public static long cross(int[] o, int[] a, int[] b) {
        return (long) (a[0] - o[0]) * (b[1] - o[1]) - (long) (a[1] - o[1]) * (b[0] - o[0]);
    }

    public static List<int[]> ramerDouglasPeucker(List<int[]> pts, double eps) {
        int n = pts.size();
        if (n < 3) return new ArrayList<>(pts);
        int[] p0 = pts.get(0);
        int far = 0;
        double maxD = -1;
        for (int i = 1; i < n; i++) {
            int[] pi = pts.get(i);
            double dx = pi[0] - p0[0], dy = pi[1] - p0[1];
            double d = dx * dx + dy * dy;
            if (d > maxD) { maxD = d; far = i; }
        }
        boolean[] keep = new boolean[n];
        keep[0] = true;
        keep[far] = true;
        rdpRecWrap(pts, 0, far, eps, keep);
        rdpRecWrap(pts, far, n, eps, keep);
        List<int[]> out = new ArrayList<>();
        for (int i = 0; i < n; i++) if (keep[i]) out.add(pts.get(i));
        return out;
    }

    private static void rdpRecWrap(List<int[]> pts, int i, int j, double eps, boolean[] keep) {
        if (j <= i + 1) return;
        int n = pts.size();
        int[] a = pts.get(i % n), b = pts.get(j % n);
        double dx = b[0] - a[0], dy = b[1] - a[1];
        double len2 = dx * dx + dy * dy;
        double maxD = 0; int maxIdx = -1;
        for (int k = i + 1; k < j; k++) {
            int[] p = pts.get(k % n);
            double d;
            if (len2 == 0) {
                double ex = p[0] - a[0], ey = p[1] - a[1];
                d = Math.sqrt(ex * ex + ey * ey);
            } else {
                double t = ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / len2;
                t = Math.max(0, Math.min(1, t));
                double px = a[0] + t * dx, py = a[1] + t * dy;
                double ex = p[0] - px, ey = p[1] - py;
                d = Math.sqrt(ex * ex + ey * ey);
            }
            if (d > maxD) { maxD = d; maxIdx = k; }
        }
        if (maxD > eps) {
            keep[maxIdx % n] = true;
            rdpRecWrap(pts, i, maxIdx, eps, keep);
            rdpRecWrap(pts, maxIdx, j, eps, keep);
        }
    }

    public static double polygonPerimeter(List<int[]> pts) {
        double p = 0; int n = pts.size();
        for (int i = 0; i < n; i++) {
            int[] a = pts.get(i), b = pts.get((i + 1) % n);
            double dx = a[0] - b[0], dy = a[1] - b[1];
            p += Math.sqrt(dx * dx + dy * dy);
        }
        return p;
    }

    public static boolean isConvex(List<int[]> pts) {
        int n = pts.size();
        if (n < 3) return false;
        long sign = 0;
        for (int i = 0; i < n; i++) {
            int[] a = pts.get(i), b = pts.get((i + 1) % n), c = pts.get((i + 2) % n);
            long c2 = cross(a, b, c);
            if (c2 == 0) continue;
            if (sign == 0) sign = c2 > 0 ? 1 : -1;
            else if ((c2 > 0 ? 1 : -1) != sign) return false;
        }
        return true;
    }

    public static int[][] orderCorners(List<int[]> q) {
        int[][] out = new int[4][2];
        int tlIdx = 0, brIdx = 0, trIdx = 0, blIdx = 0;
        int tlSum = Integer.MAX_VALUE, brSum = Integer.MIN_VALUE;
        int trDiff = Integer.MAX_VALUE, blDiff = Integer.MIN_VALUE;
        for (int i = 0; i < 4; i++) {
            int x = q.get(i)[0], y = q.get(i)[1];
            int s = x + y, d = x - y;
            if (s < tlSum) { tlSum = s; tlIdx = i; }
            if (s > brSum) { brSum = s; brIdx = i; }
            if (d < trDiff) { trDiff = d; blIdx = i; }
            if (d > blDiff) { blDiff = d; trIdx = i; }
        }
        out[0] = q.get(tlIdx);
        out[1] = q.get(trIdx);
        out[2] = q.get(brIdx);
        out[3] = q.get(blIdx);
        return out;
    }

    // ---------------------------------------------------------------------
    // Perspective warp
    // ---------------------------------------------------------------------

    public static int[] warpPerspective(int[] src, int sw, int sh, int[][] quad, int dw, int dh) {
        double[][] H = solveHomography(
                new double[][]{{0, 0}, {dw, 0}, {dw, dh}, {0, dh}},
                new double[][]{{quad[0][0], quad[0][1]}, {quad[1][0], quad[1][1]},
                               {quad[2][0], quad[2][1]}, {quad[3][0], quad[3][1]}}
        );
        int[] dst = new int[dw * dh];
        for (int y = 0; y < dh; y++) {
            for (int x = 0; x < dw; x++) {
                double w = H[2][0] * x + H[2][1] * y + H[2][2];
                if (w == 0) { dst[y * dw + x] = 0; continue; }
                double sx = (H[0][0] * x + H[0][1] * y + H[0][2]) / w;
                double sy = (H[1][0] * x + H[1][1] * y + H[1][2]) / w;
                dst[y * dw + x] = sampleBilinearGray(src, sw, sh, sx, sy);
            }
        }
        return dst;
    }

    public static int sampleBilinearGray(int[] src, int sw, int sh, double x, double y) {
        if (x < 0 || y < 0 || x > sw - 1 || y > sh - 1) return 0;
        int x0 = (int) Math.floor(x), y0 = (int) Math.floor(y);
        int x1 = Math.min(x0 + 1, sw - 1), y1 = Math.min(y0 + 1, sh - 1);
        double fx = x - x0, fy = y - y0;
        int p00 = src[y0 * sw + x0];
        int p10 = src[y0 * sw + x1];
        int p01 = src[y1 * sw + x0];
        int p11 = src[y1 * sw + x1];
        double a = p00 * (1 - fx) + p10 * fx;
        double b = p01 * (1 - fx) + p11 * fx;
        return (int) Math.round(a * (1 - fy) + b * fy);
    }

    public static double[][] solveHomography(double[][] src, double[][] dst) {
        double[][] A = new double[8][9];
        for (int i = 0; i < 4; i++) {
            double sx = src[i][0], sy = src[i][1];
            double dx = dst[i][0], dy = dst[i][1];
            A[2 * i] = new double[]{sx, sy, 1, 0, 0, 0, -dx * sx, -dx * sy, dx};
            A[2 * i + 1] = new double[]{0, 0, 0, sx, sy, 1, -dy * sx, -dy * sy, dy};
        }
        double[] h = solve8x8(A);
        return new double[][]{
                {h[0], h[1], h[2]},
                {h[3], h[4], h[5]},
                {h[6], h[7], 1.0}
        };
    }

    public static double[] solve8x8(double[][] A) {
        int n = 8;
        for (int i = 0; i < n; i++) {
            int piv = i;
            double best = Math.abs(A[i][i]);
            for (int k = i + 1; k < n; k++) {
                if (Math.abs(A[k][i]) > best) { best = Math.abs(A[k][i]); piv = k; }
            }
            if (piv != i) { double[] tmp = A[i]; A[i] = A[piv]; A[piv] = tmp; }
            if (Math.abs(A[i][i]) < 1e-12) continue;
            for (int k = i + 1; k < n; k++) {
                double f = A[k][i] / A[i][i];
                for (int j = i; j <= n; j++) A[k][j] -= f * A[i][j];
            }
        }
        double[] x = new double[n];
        for (int i = n - 1; i >= 0; i--) {
            double s = A[i][n];
            for (int j = i + 1; j < n; j++) s -= A[i][j] * x[j];
            x[i] = s / A[i][i];
        }
        return x;
    }

    // ---------------------------------------------------------------------
    // Validation
    // ---------------------------------------------------------------------

    /** Fraction of pixels in the outer border zone whose value is below `darkThreshold`. */
    public static double borderDarkFraction(int[] img, int w, int h, double frac, int darkThreshold) {
        int t = (int) Math.round(frac * h);
        long dark = 0, total = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (y < t || y >= h - t || x < t || x >= w - t) {
                    if (img[y * w + x] < darkThreshold) dark++;
                    total++;
                }
            }
        }
        return total == 0 ? 0 : (double) dark / total;
    }

    public static double meanBorder(int[] img, int w, int h, double frac) {
        int t = (int) Math.round(frac * h);
        long sum = 0; int n = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (y < t || y >= h - t || x < t || x >= w - t) {
                    sum += img[y * w + x]; n++;
                }
            }
        }
        return n == 0 ? 0 : (double) sum / n;
    }

    public static double meanInner(int[] img, int w, int h, double borderFrac) {
        int t = (int) Math.round(borderFrac * h);
        long sum = 0; int n = 0;
        for (int y = t; y < h - t; y++) {
            for (int x = t; x < w - t; x++) {
                sum += img[y * w + x]; n++;
            }
        }
        return n == 0 ? 0 : (double) sum / n;
    }

    public static class BlobAnchor {
        // 0=TL, 1=TR, 2=BR, 3=BL
        public int cornerIdx;

        /**
         * Returns the rotation in degrees needed to bring the anchor corner
         * into the top-left of the canonical image.
         *   TL -> 0    no rotation
         *   TR -> -90  rotate the warped image 90 degrees CCW
         *   BR -> 180  rotate 180
         *   BL -> 90   rotate 90 CW
         */
        public int rotationToUprightDeg() {
            switch (cornerIdx) {
                case 0: return 0;
                case 1: return -90;
                case 2: return 180;
                case 3: return 90;
                default: return 0;
            }
        }
    }

    /**
     * Validate that exactly one of the 4 inner corners contains a small,
     * isolated, square-ish solid black blob. This is the Marker 1 anchor.
     * Centered or oversized squares (which touch the border) are rejected.
     */
    public static BlobAnchor findInnerAnchor(int[] gray, int w, int h) {
        int t = (int) Math.round(BORDER_FRAC * h);
        int innerSize = w - 2 * t;
        int zone = (int) Math.round(CORNER_ZONE_FRAC * innerSize);

        int[][] origin = new int[][]{
                {t, t},                                    // TL
                {t + innerSize - zone, t},                 // TR
                {t + innerSize - zone, t + innerSize - zone}, // BR
                {t, t + innerSize - zone}                  // BL
        };

        int found = 0;
        int which = -1;
        for (int i = 0; i < 4; i++) {
            if (cornerHasAnchor(gray, w, origin[i][0], origin[i][1], zone)) {
                found++;
                which = i;
            }
        }
        if (found != 1) return null;

        BlobAnchor a = new BlobAnchor();
        a.cornerIdx = which;
        return a;
    }

    private static boolean cornerHasAnchor(int[] gray, int w, int x0, int y0, int zone) {
        int[] bin = new int[zone * zone];
        for (int yy = 0; yy < zone; yy++) {
            for (int xx = 0; xx < zone; xx++) {
                bin[yy * zone + xx] = gray[(y0 + yy) * w + (x0 + xx)] < DARK_BLOB_THRESHOLD ? 255 : 0;
            }
        }
        int[] labels = new int[zone * zone];
        List<Component> comps = labelComponents(bin, zone, zone, labels);
        for (Component c : comps) {
            int bw = c.maxX - c.minX + 1;
            int bh = c.maxY - c.minY + 1;
            if (bw < zone * ANCHOR_MIN_FRAC_OF_ZONE) continue;
            if (bh < zone * ANCHOR_MIN_FRAC_OF_ZONE) continue;
            if (bw > zone * ANCHOR_MAX_FRAC_OF_ZONE) continue;
            if (bh > zone * ANCHOR_MAX_FRAC_OF_ZONE) continue;
            double aspect = (double) bw / Math.max(1, bh);
            if (aspect < ANCHOR_ASPECT_MIN || aspect > ANCHOR_ASPECT_MAX) continue;
            // Reject blobs touching any edge of the zone - those are border
            // artifacts or oversized squares that overlap the marker border.
            if (c.minX == 0 || c.minY == 0 || c.maxX == zone - 1 || c.maxY == zone - 1) continue;
            double density = (double) c.area / (bw * bh);
            if (density < ANCHOR_DENSITY_MIN) continue;
            return true;
        }
        return false;
    }

    public static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : Math.min(v, hi);
    }

    public static int[] rotateGray(int[] src, int w, int h, int deg) {
        deg = ((deg % 360) + 360) % 360;
        if (deg == 0) return src;
        int[] dst = new int[w * h];
        if (deg == 90) {
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                    dst[x * w + (h - 1 - y)] = src[y * w + x];
            return dst;
        } else if (deg == 180) {
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                    dst[(h - 1 - y) * w + (w - 1 - x)] = src[y * w + x];
            return dst;
        } else {
            for (int y = 0; y < h; y++)
                for (int x = 0; x < w; x++)
                    dst[(w - 1 - x) * w + y] = src[y * w + x];
            return dst;
        }
    }

    public static int[] resizeBilinear(int[] src, int sw, int sh, int dw, int dh) {
        int[] dst = new int[dw * dh];
        double xRatio = (double) (sw - 1) / Math.max(1, dw - 1);
        double yRatio = (double) (sh - 1) / Math.max(1, dh - 1);
        for (int y = 0; y < dh; y++) {
            double sy = y * yRatio;
            int y0 = (int) Math.floor(sy);
            int y1 = Math.min(y0 + 1, sh - 1);
            double fy = sy - y0;
            for (int x = 0; x < dw; x++) {
                double sx = x * xRatio;
                int x0 = (int) Math.floor(sx);
                int x1 = Math.min(x0 + 1, sw - 1);
                double fx = sx - x0;
                int p00 = src[y0 * sw + x0];
                int p10 = src[y0 * sw + x1];
                int p01 = src[y1 * sw + x0];
                int p11 = src[y1 * sw + x1];
                double a = p00 * (1 - fx) + p10 * fx;
                double b = p01 * (1 - fx) + p11 * fx;
                dst[y * dw + x] = (int) Math.round(a * (1 - fy) + b * fy);
            }
        }
        return dst;
    }
}
