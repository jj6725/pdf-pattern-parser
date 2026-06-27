package com.patternparser;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Decides whether a raster image looks like a cross-stitch chart (a regular
 * grid of cells) rather than a photo/mockup/preview, and estimates the grid.
 *
 * Method: compute per-column and per-row dark-pixel fractions; columns/rows
 * that are mostly dark are grid-line candidates; fit a regular lattice to
 * their positions ({@link LineGridDetector#fitLattice}). Photos and framed
 * mockups produce few or irregular dark lines and fail the fit.
 */
public class RasterAnalysis {

    public static class Result {
        public final int gridCols, gridRows;     // estimated cells
        public final float cellPx;               // lattice step in source pixels
        public final float whiteFrac;            // near-white pixel fraction
        public final float coverage;             // lattice fit quality (worst axis)
        /** Lattice bounds in source-image pixel coordinates. */
        public final float px0, px1, py0, py1;

        Result(int gridCols, int gridRows, float cellPx, float whiteFrac, float coverage,
               float px0, float px1, float py0, float py1) {
            this.gridCols = gridCols;
            this.gridRows = gridRows;
            this.cellPx = cellPx;
            this.whiteFrac = whiteFrac;
            this.coverage = coverage;
            this.px0 = px0; this.px1 = px1; this.py0 = py0; this.py1 = py1;
        }

        public boolean chartLike() {
            return gridCols >= 12 && gridRows >= 12 && coverage >= 0.75f;
        }

        @Override public String toString() {
            return String.format(java.util.Locale.US,
                    "Raster[%dx%d cells, cell=%.1fpx, white=%.2f, cov=%.2f]",
                    gridCols, gridRows, cellPx, whiteFrac, coverage);
        }
    }

    private static final int MAX_DIM = 1400;   // analyze at most this many px per side

    /**
     * Analyze an image; never returns null (a non-chart yields
     * chartLike()==false). Tries a dark-line pass first; if that fails, a
     * second pass with a lighter threshold catches charts drawn with
     * light-gray grid lines. For very large images whose thin grid lines are
     * destroyed by subsampling, a native-resolution center crop is analyzed
     * and the lattice extrapolated to the full image (bounds reported as -1).
     */
    public static Result analyze(BufferedImage src) {
        Result first = analyze(src, 150);
        if (first.chartLike()) return first;
        Result second = analyze(src, 208);
        if (second.chartLike()) return second;

        int step = Math.max(1, Math.max(src.getWidth(), src.getHeight()) / MAX_DIM);
        if (step > 2) {
            int cw = Math.min(src.getWidth(), 2600), ch = Math.min(src.getHeight(), 2600);
            BufferedImage crop = src.getSubimage(
                    (src.getWidth() - cw) / 2, (src.getHeight() - ch) / 2, cw, ch);
            for (int thr : new int[]{150, 208}) {
                Result rc = analyze(crop, thr);
                if (rc.chartLike()) {
                    int cols = Math.round(src.getWidth() / rc.cellPx);
                    int rows = Math.round(src.getHeight() / rc.cellPx);
                    return new Result(cols, rows, rc.cellPx, rc.whiteFrac, rc.coverage,
                            -1, -1, -1, -1);
                }
            }
        }
        return first;
    }

    static Result analyze(BufferedImage src, int lumaThreshold) {
        // Subsample for speed, but keep enough resolution for thin grid lines.
        int step = Math.max(1, Math.max(src.getWidth(), src.getHeight()) / MAX_DIM);
        int w = src.getWidth() / step, h = src.getHeight() / step;
        if (w < 24 || h < 24) {
            return new Result(0, 0, 0, 0, 0, 0, 0, 0, 0);
        }

        int[] colDark = new int[w];
        int[] rowDark = new int[h];
        long white = 0;
        for (int yy = 0; yy < h; yy++) {
            for (int xx = 0; xx < w; xx++) {
                int rgb = src.getRGB(xx * step, yy * step);
                int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
                int luma = (r * 3 + g * 6 + b) / 10;
                if (luma < lumaThreshold) { colDark[xx]++; rowDark[yy]++; }
                if (r > 225 && g > 225 && b > 225) white++;
            }
        }
        float whiteFrac = (float) white / ((long) w * h);

        List<Float> colLines = linePositions(colDark, h);
        List<Float> rowLines = linePositions(rowDark, w);

        float[] colFit = LineGridDetector.fitLattice(colLines, 2.5f, 120f, 10);
        float[] rowFit = LineGridDetector.fitLattice(rowLines, 2.5f, 120f, 10);
        if (colFit == null || rowFit == null) {
            return new Result(0, 0, 0, whiteFrac, 0, 0, 0, 0, 0);
        }

        int cols = Math.round((colFit[1] - colFit[0]) / colFit[2]);
        int rows = Math.round((rowFit[1] - rowFit[0]) / rowFit[2]);
        float cellPx = (colFit[2] + rowFit[2]) / 2f * step;
        float cov = Math.min(colFit[4], rowFit[4]);
        // Cells must be roughly square
        float aspect = colFit[2] / rowFit[2];
        if (aspect < 0.75f || aspect > 1.33f) {
            return new Result(0, 0, cellPx, whiteFrac, 0, 0, 0, 0, 0);
        }
        return new Result(cols, rows, cellPx, whiteFrac, cov,
                colFit[0] * step, colFit[1] * step, rowFit[0] * step, rowFit[1] * step);
    }

    /**
     * Positions (centers) of dark line bands in a dark-count profile.
     * Threshold adapts to the page: a line column must be clearly darker than
     * the typical column and at least 22% dark.
     */
    private static List<Float> linePositions(int[] darkCount, int crossLen) {
        int n = darkCount.length;
        List<Integer> sorted = new ArrayList<>(n);
        for (int v : darkCount) sorted.add(v);
        Collections.sort(sorted);
        float median = sorted.get(n / 2) / (float) crossLen;
        float thr = Math.max(0.22f, Math.min(0.9f, median * 1.6f + 0.08f));

        List<Float> centers = new ArrayList<>();
        int runStart = -1;
        for (int i = 0; i <= n; i++) {
            boolean on = i < n && darkCount[i] / (float) crossLen >= thr;
            if (on && runStart < 0) runStart = i;
            if (!on && runStart >= 0) {
                if (i - runStart <= 6) {                      // ignore wide dark areas
                    centers.add((runStart + i - 1) / 2f);
                }
                runStart = -1;
            }
        }
        return centers;
    }
}
