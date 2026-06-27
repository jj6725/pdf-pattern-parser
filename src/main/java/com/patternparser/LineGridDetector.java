package com.patternparser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Robust detection of stitch grids drawn with vector primitives.
 *
 * <h2>Inputs</h2>
 * Axis-aligned line segments are harvested from several drawing styles:
 * <ul>
 *   <li>simple 2-point M→L paths (most generators, e.g. TCPDF/WinStitch)</li>
 *   <li>axis-aligned runs inside longer polylines</li>
 *   <li>thin filled rectangles acting as lines</li>
 *   <li>stroked rectangle outlines (grids drawn as one {@code re}+{@code S} per cell)</li>
 * </ul>
 *
 * <h2>Algorithm</h2>
 * For each axis: cluster segment positions, split clusters at large gaps
 * (disjoint grids), then for each candidate cluster find the dominant regular
 * spacing and walk a lattice from the best anchor outward. Spurious positions
 * (backstitch, decorations) fall off-lattice and are ignored; isolated missing
 * lines are tolerated. A grid is reported when both axes produce a lattice and
 * the segments genuinely span the crossed extent.
 *
 * This replaces the older median/GCD approach in {@link ChartAssembler} which
 * only recognized 2-point lines and was confused by decorative rules.
 */
public class LineGridDetector {

    /** Detected grid in (unrotated) page space. */
    public static class GridInfo {
        public float x0, x1, y0, y1;   // outer grid line positions
        public float cellW, cellH;     // lattice step per axis (usually equal)
        public int nCols, nRows;       // cell counts
        public int vLines, hLines;     // matched lattice lines
        public float coverage;         // matched / expected lines (worst axis)

        public float width()  { return x1 - x0; }
        public float height() { return y1 - y0; }

        /** 0-based column for an x coordinate, or -1 if outside. */
        public int colAt(float x) {
            if (x < x0 - cellW * 0.25f || x > x1 + cellW * 0.25f) return -1;
            int c = (int) Math.floor((x - x0) / cellW);
            return Math.max(0, Math.min(nCols - 1, c));
        }

        /** 0-based row for a y coordinate (in the same space as y0/y1), or -1. */
        public int rowAt(float y) {
            if (y < y0 - cellH * 0.25f || y > y1 + cellH * 0.25f) return -1;
            int r = (int) Math.floor((y - y0) / cellH);
            return Math.max(0, Math.min(nRows - 1, r));
        }

        @Override public String toString() {
            return String.format(java.util.Locale.US,
                    "Grid[%d x %d cells, cell=%.2f/%.2f, x=%.1f..%.1f, y=%.1f..%.1f, cov=%.2f]",
                    nCols, nRows, cellW, cellH, x0, x1, y0, y1, coverage);
        }
    }

    /** An axis-aligned segment: at {@code pos} on the primary axis, spanning [lo,hi] on the other. */
    static class Segment {
        final float pos, lo, hi;
        Segment(float pos, float lo, float hi) {
            this.pos = pos;
            this.lo = Math.min(lo, hi);
            this.hi = Math.max(lo, hi);
        }
        float span() { return hi - lo; }
    }

    /** Set to true for stderr diagnostics of grid rejection reasons. */
    static boolean DEBUG = Boolean.getBoolean("grid.debug");

    private static final float POS_EPS    = 0.7f;  // pt — same-line position tolerance
    private static final float MIN_SEG    = 6f;    // pt — ignore shorter segments
    private static final float MIN_CELL   = 1.2f;  // pt
    private static final float MAX_CELL   = 36f;   // pt
    private static final int   MIN_LINES  = 7;     // per axis (≥6 cells)
    private static final int   MIN_CELLS  = 100;   // total cells for a plausible stitch grid

    // =========================================================================
    // Public API
    // =========================================================================

    /**
     * Detect all plausible stitch grids in one page's geometry.
     *
     * Segments are clipped to the page box first: some generators draw the
     * entire multi-page lattice on every page and rely on clipping, so
     * off-page geometry is noise.
     */
    public static List<GridInfo> detect(PatternGeometry geo, float pageW, float pageH) {
        List<Segment> vert = new ArrayList<>();
        List<Segment> horiz = new ArrayList<>();
        harvest(geo, vert, horiz);
        vert = clip(vert, pageW, pageH);
        horiz = clip(horiz, pageH, pageW);

        List<GridInfo> grids = new ArrayList<>();
        if (vert.size() < MIN_LINES || horiz.size() < MIN_LINES) return grids;

        // Cluster by position gaps so disjoint grids separate
        List<List<Segment>> vClusters = clusterByPosition(vert);
        List<List<Segment>> hClusters = clusterByPosition(horiz);

        for (List<Segment> vc : vClusters) {
            for (List<Segment> hc : hClusters) {
                GridInfo g = tryGrid(vc, hc);
                if (g != null) grids.add(g);
            }
        }
        // Largest first
        grids.sort((a, b) -> Integer.compare(b.nCols * b.nRows, a.nCols * a.nRows));
        return grids;
    }

    /**
     * Clip segments to the page: drop lines positioned outside [0, posMax],
     * clamp spans to [0, spanMax], drop what becomes too short.
     */
    private static List<Segment> clip(List<Segment> segs, float posMax, float spanMax) {
        List<Segment> out = new ArrayList<>(segs.size());
        for (Segment s : segs) {
            if (s.pos < -1f || s.pos > posMax + 1f) continue;
            float lo = Math.max(0f, s.lo), hi = Math.min(spanMax, s.hi);
            if (hi - lo >= MIN_SEG) out.add(new Segment(s.pos, lo, hi));
        }
        return out;
    }

    // =========================================================================
    // Segment harvesting
    // =========================================================================

    private static void harvest(PatternGeometry geo, List<Segment> vert, List<Segment> horiz) {
        for (PatternGeometry.Path p : geo.getPaths()) {
            List<float[]> pts = polyPoints(p);
            if (pts == null || pts.size() < 2) continue;
            for (int i = 1; i < pts.size(); i++) {
                addSegment(pts.get(i - 1), pts.get(i), vert, horiz);
            }
        }
        for (PatternGeometry.Rect r : geo.getRectangles()) {
            float w = Math.abs(r.width), h = Math.abs(r.height);
            // Thin filled rect used as a line
            if (w <= MIN_CELL && h >= MIN_SEG) {
                vert.add(new Segment(r.x + w / 2f, r.y, r.y + h));
            } else if (h <= MIN_CELL && w >= MIN_SEG) {
                horiz.add(new Segment(r.y + h / 2f, r.x, r.x + w));
            } else if (r.strokeColor != null && w >= MIN_CELL && h >= MIN_CELL
                       && w <= MAX_CELL * 2 && h <= MAX_CELL * 2) {
                // Stroked cell outline: contributes its four edges
                vert.add(new Segment(r.x, r.y, r.y + h));
                vert.add(new Segment(r.x + w, r.y, r.y + h));
                horiz.add(new Segment(r.y, r.x, r.x + w));
                horiz.add(new Segment(r.y + h, r.x, r.x + w));
            }
        }
    }

    private static void addSegment(float[] a, float[] b, List<Segment> vert, List<Segment> horiz) {
        float dx = Math.abs(a[0] - b[0]), dy = Math.abs(a[1] - b[1]);
        if (dx < POS_EPS && dy >= MIN_SEG) {
            vert.add(new Segment((a[0] + b[0]) / 2f, a[1], b[1]));
        } else if (dy < POS_EPS && dx >= MIN_SEG) {
            horiz.add(new Segment((a[1] + b[1]) / 2f, a[0], b[0]));
        }
    }

    /** M/L points of a path, or null if it contains curves. */
    static List<float[]> polyPoints(PatternGeometry.Path p) {
        List<float[]> pts = new ArrayList<>();
        for (String seg : p.segments) {
            char c = seg.charAt(0);
            if (c == 'Z') continue;
            if (c != 'M' && c != 'L') return null;
            String[] parts = seg.split("\\s+");
            try {
                pts.add(new float[]{Float.parseFloat(parts[1]), Float.parseFloat(parts[2])});
            } catch (Exception e) {
                return null;
            }
        }
        return pts;
    }

    // =========================================================================
    // Clustering and lattice fitting
    // =========================================================================

    private static List<List<Segment>> clusterByPosition(List<Segment> segs) {
        List<Segment> sorted = new ArrayList<>(segs);
        sorted.sort((a, b) -> Float.compare(a.pos, b.pos));

        // Estimate a global typical gap to derive a split threshold
        List<Float> gaps = new ArrayList<>();
        for (int i = 1; i < sorted.size(); i++) {
            float g = sorted.get(i).pos - sorted.get(i - 1).pos;
            if (g > POS_EPS && g <= MAX_CELL) gaps.add(g);
        }
        float typical = gaps.isEmpty() ? 8f : median(gaps);
        float splitAt = Math.max(typical * 6f, 40f);

        List<List<Segment>> clusters = new ArrayList<>();
        List<Segment> cur = new ArrayList<>();
        for (Segment s : sorted) {
            if (!cur.isEmpty() && s.pos - cur.get(cur.size() - 1).pos > splitAt) {
                if (cur.size() >= MIN_LINES) clusters.add(cur);
                cur = new ArrayList<>();
            }
            cur.add(s);
        }
        if (cur.size() >= MIN_LINES) clusters.add(cur);
        return clusters;
    }

    /**
     * Try to fit a grid from one vertical-position cluster and one
     * horizontal-position cluster.
     */
    private static GridInfo tryGrid(List<Segment> vSegs, List<Segment> hSegs) {
        // Rough mutual extent from segment spans
        float vLo = quantileSpan(vSegs, true), vHi = quantileSpan(vSegs, false);   // y extent of vertical lines
        float hLo = quantileSpan(hSegs, true), hHi = quantileSpan(hSegs, false);   // x extent of horizontal lines

        // Keep only segments that genuinely span the crossed extent (drops
        // backstitch stubs, ticks, decorations)
        List<Float> vPos = spanningPositions(vSegs, vLo, vHi);
        List<Float> hPos = spanningPositions(hSegs, hLo, hHi);
        if (DEBUG) System.err.printf(java.util.Locale.US,
                "[grid] vSegs=%d hSegs=%d vExtent=[%.1f,%.1f] hExtent=[%.1f,%.1f] vPos=%d hPos=%d%n",
                vSegs.size(), hSegs.size(), vLo, vHi, hLo, hHi, vPos.size(), hPos.size());
        if (vPos.size() < MIN_LINES || hPos.size() < MIN_LINES) return null;

        float[] vLattice = fitLattice(dedupe(vPos), MIN_CELL, MAX_CELL, MIN_LINES);
        float[] hLattice = fitLattice(dedupe(hPos), MIN_CELL, MAX_CELL, MIN_LINES);
        if (DEBUG) System.err.printf("[grid] vLattice=%s hLattice=%s%n",
                java.util.Arrays.toString(vLattice), java.util.Arrays.toString(hLattice));
        if (vLattice == null || hLattice == null) return null;

        GridInfo g = new GridInfo();
        g.x0 = vLattice[0]; g.x1 = vLattice[1]; g.cellW = vLattice[2];
        g.vLines = (int) vLattice[3];
        g.y0 = hLattice[0]; g.y1 = hLattice[1]; g.cellH = hLattice[2];
        g.hLines = (int) hLattice[3];
        g.nCols = Math.round(g.width() / g.cellW);
        g.nRows = Math.round(g.height() / g.cellH);
        g.coverage = Math.min(vLattice[4], hLattice[4]);

        if (g.nCols < MIN_LINES - 1 || g.nRows < MIN_LINES - 1) return reject(g, "too few cells");
        if (g.nCols * g.nRows < MIN_CELLS) return reject(g, "below MIN_CELLS");
        // Cell aspect close to square (stitch cells are square; tolerate 25%)
        float aspect = g.cellW / g.cellH;
        if (aspect < 0.75f || aspect > 1.33f) return reject(g, "aspect " + aspect);
        // The two axes must actually cross
        if (vLo > g.y1 - g.height() * 0.5f || vHi < g.y0 + g.height() * 0.5f) return reject(g, "v-extent misses grid");
        if (hLo > g.x1 - g.width() * 0.5f || hHi < g.x0 + g.width() * 0.5f) return reject(g, "h-extent misses grid");
        return g;
    }

    private static GridInfo reject(GridInfo g, String reason) {
        if (DEBUG) System.err.println("[grid] reject " + g + ": " + reason);
        return null;
    }

    /** 10th/90th percentile of segment endpoints — robust extent estimate. */
    private static float quantileSpan(List<Segment> segs, boolean low) {
        List<Float> vals = new ArrayList<>();
        for (Segment s : segs) vals.add(low ? s.lo : s.hi);
        Collections.sort(vals);
        int idx = (int) ((vals.size() - 1) * (low ? 0.1f : 0.9f));
        return vals.get(idx);
    }

    /** Positions of segments spanning ≥60% of [lo,hi]. */
    private static List<Float> spanningPositions(List<Segment> segs, float lo, float hi) {
        float need = (hi - lo) * 0.6f;
        List<Float> out = new ArrayList<>();
        for (Segment s : segs) {
            float overlap = Math.min(s.hi, hi) - Math.max(s.lo, lo);
            if (overlap >= need) out.add(s.pos);
        }
        return out;
    }

    private static List<Float> dedupe(List<Float> vals) {
        List<Float> sorted = new ArrayList<>(vals);
        Collections.sort(sorted);
        List<Float> out = new ArrayList<>();
        for (float v : sorted) {
            if (out.isEmpty() || v - out.get(out.size() - 1) > POS_EPS) out.add(v);
            else out.set(out.size() - 1, (out.get(out.size() - 1) + v) / 2f); // merge
        }
        return out;
    }

    /**
     * Fit a regular lattice to sorted unique positions.
     *
     * Returns {start, end, step, matchedLines, coverage} or null.
     *
     * Method: find the modal gap, refine it as the median of near-modal gaps,
     * pick the position participating in the most modal gaps as anchor, then
     * walk outward in both directions snapping to the nearest position within
     * 30% of a step (allowing up to 2 consecutive missing lines). Off-lattice
     * positions are simply ignored.
     *
     * Also used by {@link RasterAnalysis} with pixel-unit bounds.
     */
    static float[] fitLattice(List<Float> pos, float minStep, float maxStep, int minLines) {
        if (pos.size() < minLines) return null;

        // Histogram of gaps rounded to 0.1 units
        Map<Float, Integer> hist = new HashMap<>();
        for (int i = 1; i < pos.size(); i++) {
            float gap = pos.get(i) - pos.get(i - 1);
            if (gap < minStep || gap > maxStep) continue;
            float key = Math.round(gap * 10f) / 10f;
            hist.merge(key, 1, Integer::sum);
        }
        float mode = 0; int best = 0;
        for (Map.Entry<Float, Integer> e : hist.entrySet()) {
            if (e.getValue() > best || (e.getValue() == best && e.getKey() > mode)) {
                best = e.getValue();
                mode = e.getKey();
            }
        }
        if (best < 4) return null;

        // Refined step: median of gaps within 15% of mode
        List<Float> near = new ArrayList<>();
        for (int i = 1; i < pos.size(); i++) {
            float gap = pos.get(i) - pos.get(i - 1);
            if (Math.abs(gap - mode) <= mode * 0.15f) near.add(gap);
        }
        if (near.size() < 4) return null;
        float step = median(near);
        if (step < minStep || step > maxStep) return null;

        // Anchor: position with most near-modal neighbor gaps
        int anchorIdx = 0, bestScore = -1;
        for (int i = 0; i < pos.size(); i++) {
            int score = 0;
            if (i > 0 && Math.abs(pos.get(i) - pos.get(i - 1) - step) < step * 0.15f) score++;
            if (i < pos.size() - 1 && Math.abs(pos.get(i + 1) - pos.get(i) - step) < step * 0.15f) score++;
            if (score > bestScore) { bestScore = score; anchorIdx = i; }
        }

        // Walk outward from the anchor in both directions
        float tol = step * 0.3f;
        int matched = 1, missing = 0;
        float start = pos.get(anchorIdx), end = pos.get(anchorIdx);

        // forward
        float expect = pos.get(anchorIdx) + step;
        int i = anchorIdx + 1, skips = 0;
        while (i < pos.size()) {
            float p = pos.get(i);
            if (p < expect - tol) { i++; continue; }          // off-lattice, skip it
            if (p <= expect + tol) {                          // matched
                matched++; end = p; expect = p + step; skips = 0; i++;
            } else if (skips < 2) {                           // missing line
                missing++; expect += step; skips++;
            } else break;
        }
        // backward
        expect = pos.get(anchorIdx) - step;
        i = anchorIdx - 1; skips = 0;
        while (i >= 0) {
            float p = pos.get(i);
            if (p > expect + tol) { i--; continue; }
            if (p >= expect - tol) {
                matched++; start = p; expect = p - step; skips = 0; i--;
            } else if (skips < 2) {
                missing++; expect -= step; skips++;
            } else break;
        }

        if (matched < minLines) return null;
        int expected = Math.round((end - start) / step) + 1;
        float coverage = expected <= 1 ? 0 : (float) matched / expected;
        if (coverage < 0.75f) return null;

        // Recompute exact step over the walked range
        float exactStep = (end - start) / Math.max(1, expected - 1);
        return new float[]{start, end, exactStep, matched, coverage};
    }

    static float median(List<Float> vals) {
        List<Float> s = new ArrayList<>(vals);
        Collections.sort(s);
        return s.get(s.size() / 2);
    }
}
