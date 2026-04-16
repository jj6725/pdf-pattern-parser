package com.patternparser;

import java.util.*;

/**
 * Assembles individual chart-page {@link PatternGeometry} objects into a single
 * unified coordinate space for rendering.
 *
 * <h2>Algorithm overview</h2>
 * <ol>
 *   <li><b>Phase 1 – Classify</b>: a page is a chart page if it has a detectable
 *       grid (horizontal + vertical lines found in its paths).</li>
 *   <li><b>Phase 2 – Grid extraction</b>: for each chart page, scan paths for
 *       simple M→L lines, collect unique Y values (horizontal) and X values
 *       (vertical), and derive grid bounds and cell size.</li>
 *   <li><b>Phase 3 – Arrangement</b>: group chart pages by quantised gridMinY
 *       (pages with the same bottom boundary share the same number of chart
 *       rows). Detect the column count as the GCD of all group sizes. Split
 *       each group into rows of that many pages using PDF reading order.</li>
 *   <li><b>Phase 4 – Offsets</b>: each page at grid position (row, col) gets a
 *       canvas translate so its grid left/top edge lands at the running
 *       cumulative column/row offset.</li>
 * </ol>
 *
 * <h2>Key insight</h2>
 * Pages in different assembled rows but with the same number of chart rows
 * visible will have <em>identical</em> gridMinY (same physical margins). We
 * therefore cannot distinguish them by gridMinY alone. Instead we rely on
 * PDF page order being reading-order, and use the GCD heuristic to split
 * same-band groups into the right number of rows.
 */
public class ChartAssembler {

    private static final float EPSILON = 1.0f; // pt — tolerance for grid line equality

    // =========================================================================
    // Public API
    // =========================================================================

    /** One page's position in the assembled canvas. */
    public static class PageLayout {
        /** 0-based index into the original pages list. */
        public final int originalIndex;
        /**
         * Canvas translate to apply before drawing:
         * {@code ctx.save(); ctx.translate(offsetX, offsetY); …draw…; ctx.restore();}
         */
        public final float offsetX;
        public final float offsetY;

        PageLayout(int originalIndex, float offsetX, float offsetY) {
            this.originalIndex = originalIndex;
            this.offsetX       = offsetX;
            this.offsetY       = offsetY;
        }
    }

    /** Result returned by {@link #assemble}. */
    public static class AssemblyResult {
        /** Pages to render in draw order, each with its canvas translate. */
        public final List<PageLayout> layout;
        /** Total assembled canvas dimensions in PDF pts. */
        public final float totalWidth;
        public final float totalHeight;
        /** Detected stitch cell size in pts. */
        public final float cellSize;

        AssemblyResult(List<PageLayout> layout,
                       float totalWidth, float totalHeight, float cellSize) {
            this.layout      = layout;
            this.totalWidth  = totalWidth;
            this.totalHeight = totalHeight;
            this.cellSize    = cellSize;
        }
    }

    /**
     * Run the full 4-phase assembly and return per-page canvas offsets.
     *
     * @param pages       parsed geometry per page (0-based index)
     * @param pageWidths  MediaBox widths in pts
     * @param pageHeights MediaBox heights in pts
     * @return assembled layout, or {@code null} if no chart pages were found
     */
    public static AssemblyResult assemble(List<PatternGeometry> pages,
                                          List<Float> pageWidths,
                                          List<Float> pageHeights) {
        int n = pages.size();

        // ------------------------------------------------------------------
        // Phase 2 – Extract grid data for every page (needed for Phase 1 too)
        // ------------------------------------------------------------------

        System.out.println("\n[ChartAssembler] Phase 1+2 – Grid extraction & classification:");

        Map<Integer, GridData> gridMap = new LinkedHashMap<>(); // pageIdx → GridData
        List<Float> allCellSizes       = new ArrayList<>();

        for (int i = 0; i < n; i++) {
            GridData gd = extractGrid(pages.get(i));
            int rects   = pages.get(i).getRectangles().size();
            int paths   = pages.get(i).getPaths().size();

            if (gd == null) {
                System.out.printf("  Page %2d: rects=%4d  paths=%4d  → no grid – skip%n",
                        i + 1, rects, paths);
                continue;
            }

            // Phase 1: exclude pure-legend pages (dominated by filled rectangles)
            if (rects > paths * 3) {
                System.out.printf("  Page %2d: rects=%4d  paths=%4d  hLines=%3d  vLines=%3d  → legend – skip%n",
                        i + 1, rects, paths, gd.hLineCount, gd.vLineCount);
                continue;
            }

            gridMap.put(i, gd);
            allCellSizes.add(gd.cellSize);
            System.out.printf("  Page %2d: rects=%4d  paths=%4d  hLines=%3d  vLines=%3d" +
                              "  x=[%.1f,%.1f]  y=[%.1f,%.1f]  cell=%.3f  → CHART%n",
                    i + 1, rects, paths, gd.hLineCount, gd.vLineCount,
                    gd.minX, gd.maxX, gd.minY, gd.maxY, gd.cellSize);
        }

        if (gridMap.isEmpty()) {
            System.out.println("  [ChartAssembler] No chart pages detected.");
            return null;
        }

        float cellSize = median(allCellSizes);
        System.out.printf("  Global cell size: %.3f pt%n", cellSize);

        // ------------------------------------------------------------------
        // Phase 3 – Detect arrangement
        //
        // Strategy:
        //   a) Group pages by quantised gridMinY: pages with the same bottom
        //      boundary have the same number of chart rows (same physical height).
        //   b) Detect numCols = GCD of all group sizes.  For a 3-column layout
        //      with groups {6, 3}: GCD = 3.  If all groups are the same size k:
        //      GCD = k, meaning every band is exactly one row of k columns.
        //   c) Split each group into rows of numCols pages in PDF reading order.
        // ------------------------------------------------------------------

        System.out.println("\n[ChartAssembler] Phase 3 – Arrangement:");

        // Group by quantised gridMinY, preserving insertion order (PDF order)
        Map<Integer, List<Integer>> bands = new LinkedHashMap<>();
        for (int pageIdx : gridMap.keySet()) {
            int key = Math.round(gridMap.get(pageIdx).minY / cellSize);
            bands.computeIfAbsent(key, k -> new ArrayList<>()).add(pageIdx);
        }

        // Sort pages within each band by PDF index (reading order)
        for (List<Integer> band : bands.values()) {
            Collections.sort(band);
        }

        // Sort bands by their smallest page index so the top row comes first
        List<List<Integer>> sortedBands = new ArrayList<>(bands.values());
        sortedBands.sort(Comparator.comparingInt(b -> Collections.min(b)));

        // Detect numCols via GCD of band sizes
        int numCols = 0;
        for (List<Integer> band : sortedBands) {
            numCols = gcd(numCols, band.size());
        }
        if (numCols < 1) numCols = 1;

        System.out.printf("  Detected %d column(s) from %d band(s) with sizes %s%n",
                numCols, sortedBands.size(),
                sortedBands.stream().map(b -> String.valueOf(b.size()))
                           .collect(java.util.stream.Collectors.joining(", ", "[", "]")));

        // Split each band into rows of numCols pages
        List<List<Integer>> rows = new ArrayList<>();
        for (List<Integer> band : sortedBands) {
            for (int i = 0; i < band.size(); i += numCols) {
                rows.add(band.subList(i, Math.min(i + numCols, band.size())));
            }
        }

        // Print layout
        for (int r = 0; r < rows.size(); r++) {
            StringBuilder sb = new StringBuilder(String.format("  Row %d: ", r));
            for (int pageIdx : rows.get(r)) {
                GridData gd = gridMap.get(pageIdx);
                sb.append(String.format("p%d[%.0fx%.0f] ",
                        pageIdx + 1, gd.maxX - gd.minX, gd.maxY - gd.minY));
            }
            System.out.println(sb);
        }

        // ------------------------------------------------------------------
        // Phase 4 – Compute canvas offsets
        //
        // colWidth[c] = max grid width (in pts) of all pages in column c
        // rowHeight[r] = max grid height (in pts) of all pages in row r
        //
        // For page at (row r, col c):
        //   translateX = globalX[c] - gridMinX(page)
        //   translateY = globalY[r] - (pageH - gridMaxY(page))
        //
        // This positions the page so its grid top-left corner lands exactly at
        // (globalX[c], globalY[r]) on the assembled canvas.
        // ------------------------------------------------------------------

        System.out.println("\n[ChartAssembler] Phase 4 – Offset computation:");

        float[] colWidths  = new float[numCols];
        float[] rowHeights = new float[rows.size()];

        for (int r = 0; r < rows.size(); r++) {
            List<Integer> row = rows.get(r);
            for (int c = 0; c < row.size(); c++) {
                GridData gd = gridMap.get(row.get(c));
                colWidths[c]  = Math.max(colWidths[c],  gd.maxX - gd.minX);
                rowHeights[r] = Math.max(rowHeights[r], gd.maxY - gd.minY);
            }
        }

        // Cumulative global X / Y positions
        float[] globalX = new float[numCols];
        float[] globalY = new float[rows.size()];
        for (int c = 1; c < numCols; c++)    globalX[c] = globalX[c-1] + colWidths[c-1];
        for (int r = 1; r < rows.size(); r++) globalY[r] = globalY[r-1] + rowHeights[r-1];

        float totalWidth  = globalX[numCols - 1]     + colWidths[numCols - 1];
        float totalHeight = globalY[rows.size() - 1] + rowHeights[rows.size() - 1];

        List<PageLayout> layout = new ArrayList<>();
        for (int r = 0; r < rows.size(); r++) {
            List<Integer> row = rows.get(r);
            for (int c = 0; c < row.size(); c++) {
                int      pageIdx = row.get(c);
                float    H       = pageHeights.get(pageIdx);
                GridData gd      = gridMap.get(pageIdx);

                float translateX = globalX[c] - gd.minX;
                float translateY = globalY[r] - (H - gd.maxY);

                layout.add(new PageLayout(pageIdx, translateX, translateY));
                System.out.printf("  Page %2d (row=%d col=%d): translate(%.2f, %.2f)  " +
                                  "gridW=%.1f  gridH=%.1f%n",
                        pageIdx + 1, r, c, translateX, translateY,
                        gd.maxX - gd.minX, gd.maxY - gd.minY);
            }
        }

        System.out.printf("%n  Assembled canvas: %.1f × %.1f pt  (%.1f × %.1f mm)%n",
                totalWidth, totalHeight,
                totalWidth  * 25.4f / 72f,
                totalHeight * 25.4f / 72f);

        // Sort by original index for deterministic draw order
        layout.sort(Comparator.comparingInt(pl -> pl.originalIndex));

        return new AssemblyResult(layout, totalWidth, totalHeight, cellSize);
    }

    // =========================================================================
    // Grid line extraction
    // =========================================================================

    private static class GridData {
        float minX, maxX, minY, maxY, cellSize;
        int   hLineCount, vLineCount;
    }

    /**
     * Scan {@code geo}'s paths for simple M→L lines.  Returns a {@link GridData}
     * if enough horizontal and vertical lines are found, otherwise {@code null}.
     *
     * <p>Two-pass approach to exclude decorative border lines (headers/footers)
     * that share the same Y range but have a different X span from the grid:
     * <ol>
     *   <li>Pass 1 – collect all vertical lines → establishes the grid X extent.</li>
     *   <li>Pass 2 – collect only horizontal lines whose X span matches the
     *       grid X extent (within {@code EPSILON}).</li>
     * </ol>
     */
    private static GridData extractGrid(PatternGeometry geo) {
        // Pass 1: vertical lines → grid X extent
        List<Float> rawVXs = new ArrayList<>();
        for (PatternGeometry.Path path : geo.getPaths()) {
            Float x = extractVerticalX(path.segments);
            if (x != null) rawVXs.add(x);
        }
        List<Float> uniqueV = deduplicate(rawVXs);
        if (uniqueV.size() < 3) return null;

        float gridMinX = uniqueV.get(0);
        float gridMaxX = uniqueV.get(uniqueV.size() - 1);

        // Pass 2: horizontal lines that span the grid X extent
        List<Float> rawHYs = new ArrayList<>();
        for (PatternGeometry.Path path : geo.getPaths()) {
            Float y = extractHorizontalY(path.segments, gridMinX, gridMaxX);
            if (y != null) rawHYs.add(y);
        }
        List<Float> uniqueH = deduplicate(rawHYs);
        if (uniqueH.size() < 3) return null;

        GridData gd   = new GridData();
        gd.minX       = gridMinX;
        gd.maxX       = gridMaxX;
        gd.minY       = uniqueH.get(0);
        gd.maxY       = uniqueH.get(uniqueH.size() - 1);
        gd.cellSize   = median(consecutiveDiffs(uniqueH));
        gd.hLineCount = uniqueH.size();
        gd.vLineCount = uniqueV.size();
        return gd;
    }

    /**
     * If {@code segments} is a simple vertical M→L line, return its X coordinate;
     * otherwise return {@code null}.
     */
    private static Float extractVerticalX(List<String> segments) {
        float[] p1 = parseMoveLinePair(segments, false);
        if (p1 == null) return null;
        float[] p2 = parseMoveLinePair(segments, true);
        if (p2 == null) return null;
        if (Math.abs(p1[0] - p2[0]) < EPSILON) return (p1[0] + p2[0]) / 2f;
        return null;
    }

    /**
     * If {@code segments} is a simple horizontal M→L line <em>and</em> its X
     * extent matches [{@code gridMinX}, {@code gridMaxX}] within {@code EPSILON},
     * return its Y coordinate; otherwise return {@code null}.
     *
     * <p>The X-extent check excludes decorative header/footer lines that share
     * the same page but have a slightly different span than the stitch grid.
     */
    private static Float extractHorizontalY(List<String> segments,
                                             float gridMinX, float gridMaxX) {
        float[] p = parseTwoPoints(segments);
        if (p == null) return null; // not a simple M→L
        float x1 = p[0], y1 = p[1], x2 = p[2], y2 = p[3];
        if (Math.abs(y1 - y2) >= EPSILON) return null; // not horizontal
        // Only accept lines whose X span matches the grid extent
        float lineMinX = Math.min(x1, x2);
        float lineMaxX = Math.max(x1, x2);
        if (Math.abs(lineMinX - gridMinX) > EPSILON * 3) return null;
        if (Math.abs(lineMaxX - gridMaxX) > EPSILON * 3) return null;
        return (y1 + y2) / 2f;
    }

    /**
     * Parse a path that consists of exactly one M and one L segment (Z ignored).
     * Returns {@code [x1, y1, x2, y2]} or {@code null}.
     */
    private static float[] parseTwoPoints(List<String> segments) {
        List<String> nonZ = new ArrayList<>();
        for (String s : segments) {
            if (!s.startsWith("Z")) nonZ.add(s);
        }
        if (nonZ.size() != 2) return null;
        if (!nonZ.get(0).startsWith("M") || !nonZ.get(1).startsWith("L")) return null;
        float[] p1 = parseXY(nonZ.get(0));
        float[] p2 = parseXY(nonZ.get(1));
        if (p1 == null || p2 == null) return null;
        return new float[]{p1[0], p1[1], p2[0], p2[1]};
    }

    // parseMoveLinePair is a helper for extractVerticalX that reuses parseTwoPoints
    private static float[] parseMoveLinePair(List<String> segments, boolean second) {
        float[] pts = parseTwoPoints(segments);
        if (pts == null) return null;
        return second ? new float[]{pts[2], pts[3]} : new float[]{pts[0], pts[1]};
    }

    private static float[] parseXY(String seg) {
        String[] p = seg.split("\\s+");
        if (p.length < 3) return null;
        try {
            return new float[]{Float.parseFloat(p[1]), Float.parseFloat(p[2])};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // =========================================================================
    // Math utilities
    // =========================================================================

    private static List<Float> deduplicate(List<Float> values) {
        List<Float> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        List<Float> out = new ArrayList<>();
        for (float v : sorted) {
            if (out.isEmpty() || Math.abs(v - out.get(out.size() - 1)) > EPSILON) {
                out.add(v);
            }
        }
        return out;
    }

    private static List<Float> consecutiveDiffs(List<Float> sorted) {
        List<Float> diffs = new ArrayList<>();
        for (int i = 1; i < sorted.size(); i++) diffs.add(sorted.get(i) - sorted.get(i - 1));
        return diffs;
    }

    private static float median(List<Float> values) {
        if (values.isEmpty()) return 7.09f;
        List<Float> s = new ArrayList<>(values);
        Collections.sort(s);
        return s.get(s.size() / 2);
    }

    private static int gcd(int a, int b) {
        return b == 0 ? a : gcd(b, a % b);
    }
}
