package com.patternparser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Extracts per-cell content (symbol, fill color) and backstitch segments from
 * one chart page, given its detected grid.
 *
 * <h2>Cells</h2>
 * Rows are numbered from the top (row 0 = top row), matching how stitchers
 * read charts; the geometry's y-up coordinates are flipped here.
 * <ul>
 *   <li><b>Symbols</b>: glyphs whose size is ≤ 1.8 × cell and whose center
 *       falls inside a cell. Identity via {@link GlyphExtractor.Glyph#symbolId()}.</li>
 *   <li><b>Fills</b>: filled rects of roughly cell size centered in a cell
 *       (white fills are treated as empty).</li>
 * </ul>
 *
 * <h2>Backstitch</h2>
 * Stroked segments inside the grid that are <em>not</em> grid lines:
 * diagonals, short axis-aligned runs, and axis-aligned lines that sit off the
 * lattice. Output in fractional stitch units (top-left origin).
 */
public class CellContentExtractor {

    public static class CellData {
        public String symbolId;
        public int symbolRgb;
        public int fillRgb = -1;       // -1 = no fill seen
    }

    public static class BackSeg {
        public final float x1, y1, x2, y2;   // stitch units, top-left origin
        public final int rgb;
        BackSeg(float x1, float y1, float x2, float y2, int rgb) {
            this.x1 = x1; this.y1 = y1; this.x2 = x2; this.y2 = y2; this.rgb = rgb;
        }
    }

    public static class Content {
        /** key = row * 100000 + col */
        public final Map<Long, CellData> cells = new LinkedHashMap<>();
        public final List<BackSeg> backstitch = new ArrayList<>();

        public CellData cell(int col, int row) {
            return cells.computeIfAbsent(row * 100000L + col, k -> new CellData());
        }
    }

    /**
     * @param grid      validated grid for this page (geometry space, y-up)
     * @param transform display→geometry mapping for this page's glyphs
     */
    public static Content extract(PageProfiler.PageProfile p,
                                  LineGridDetector.GridInfo grid,
                                  PageTransform transform) {
        Content out = new Content();

        // --- Symbols from glyphs ---
        float maxGlyph = Math.max(1.8f * grid.cellW, 4f);
        for (GlyphExtractor.Glyph g : p.glyphs) {
            if (g.size > maxGlyph) continue;
            // glyph center in display space: x is left edge, y is baseline
            float cx = g.x + g.width / 2f;
            float cy = g.y - g.size * 0.32f;
            float[] pt = transform.toPage(cx, cy);
            int col = grid.colAt(pt[0]);
            int rowUp = grid.rowAt(pt[1]);
            if (col < 0 || rowUp < 0) continue;
            // strictly inside (colAt clamps boundary hits)
            if (pt[0] < grid.x0 || pt[0] > grid.x1 || pt[1] < grid.y0 || pt[1] > grid.y1) continue;
            int row = grid.nRows - 1 - rowUp;
            CellData cd = out.cell(col, row);
            cd.symbolId = g.symbolId();
            cd.symbolRgb = g.rgb;
        }

        // --- Fills from cell-sized rects ---
        for (PatternGeometry.Rect r : p.geometry.getRectangles()) {
            if (r.fillColor == null) continue;
            float w = Math.abs(r.width), h = Math.abs(r.height);
            if (w < grid.cellW * 0.5f || w > grid.cellW * 1.45f) continue;
            if (h < grid.cellH * 0.5f || h > grid.cellH * 1.45f) continue;
            float cx = r.x + r.width / 2f, cy = r.y + r.height / 2f;
            int col = grid.colAt(cx);
            int rowUp = grid.rowAt(cy);
            if (col < 0 || rowUp < 0) continue;
            if (cx < grid.x0 || cx > grid.x1 || cy < grid.y0 || cy > grid.y1) continue;
            int rgb = PageTransform.cssToRgb(r.fillColor);
            if (rgb == 0xFFFFFF) continue;                  // white = background
            out.cell(col, grid.nRows - 1 - rowUp).fillRgb = rgb;
        }

        // --- Backstitch from stroked non-grid segments ---
        // Some generators stroke every cell's border individually; those
        // on-lattice fragments would all read as backstitch. When on-lattice
        // axis-aligned strokes are numerous enough to be grid furniture,
        // suppress them wholesale (real axis-aligned backstitch survives via
        // its off-lattice position only in that mode — a documented v1 trade).
        int onLattice = 0;
        for (PatternGeometry.Path path : p.geometry.getPaths()) {
            if (path.strokeColor == null) continue;
            List<float[]> pts = LineGridDetector.polyPoints(path);
            if (pts == null || pts.size() < 2) continue;
            for (int i = 1; i < pts.size(); i++) {
                if (onLatticeAxisAligned(grid, pts.get(i - 1), pts.get(i))) onLattice++;
            }
        }
        boolean suppressOnLattice = onLattice > 4 * (grid.nCols + grid.nRows);

        for (PatternGeometry.Path path : p.geometry.getPaths()) {
            if (path.strokeColor == null) continue;
            List<float[]> pts = LineGridDetector.polyPoints(path);
            if (pts == null || pts.size() < 2) continue;
            int rgb = PageTransform.cssToRgb(path.strokeColor);
            for (int i = 1; i < pts.size(); i++) {
                float[] a = pts.get(i - 1), b = pts.get(i);
                if (!insideGrid(grid, a) || !insideGrid(grid, b)) continue;
                if (isGridLine(grid, a, b)) continue;
                if (suppressOnLattice && onLatticeAxisAligned(grid, a, b)) continue;
                out.backstitch.add(new BackSeg(
                        (a[0] - grid.x0) / grid.cellW, (grid.y1 - a[1]) / grid.cellH,
                        (b[0] - grid.x0) / grid.cellW, (grid.y1 - b[1]) / grid.cellH,
                        rgb));
            }
        }

        convertStrokeCrosses(out, grid);
        return out;
    }

    /**
     * Some charts draw each stitch symbol as small vector strokes per cell
     * ("X" as two diagonals, "+" as two axis strokes, ticks, etc.) instead of
     * glyphs — those land in the backstitch list and the cell map stays
     * empty. When a chart has (nearly) no glyph/fill cells but masses of
     * strokes each contained in a single cell, reinterpret them as stitches.
     * One-cell *real* backstitch is sacrificed in this mode (documented v1
     * trade-off); multi-cell backstitch runs survive.
     */
    private static void convertStrokeCrosses(Content out, LineGridDetector.GridInfo grid) {
        int gridCells = grid.nCols * grid.nRows;
        if (out.cells.size() > gridCells / 20) return;          // chart has real cell content

        // "One cell" = the stroke is no longer than ~a cell in either axis;
        // strokes may straddle grid lines (symbols centered on intersections),
        // so cell assignment goes by midpoint rather than strict containment.
        List<BackSeg> oneCell = new ArrayList<>();
        List<BackSeg> rest = new ArrayList<>();
        for (BackSeg b : out.backstitch) {
            float dx = Math.abs(b.x1 - b.x2), dy = Math.abs(b.y1 - b.y2);
            if (dx <= 1.3f && dy <= 1.3f) oneCell.add(b);
            else rest.add(b);
        }
        if (oneCell.size() < 100 || oneCell.size() < rest.size() * 2) return;

        for (BackSeg b : oneCell) {
            int col = (int) Math.floor((b.x1 + b.x2) / 2f);
            int row = (int) Math.floor((b.y1 + b.y2) / 2f);
            if (col < 0 || row < 0 || col >= grid.nCols || row >= grid.nRows) continue;
            CellData cd = out.cell(col, row);
            if (cd.fillRgb < 0) cd.fillRgb = b.rgb;
        }
        out.backstitch.clear();
        out.backstitch.addAll(rest);
    }

    /** Axis-aligned segment sitting on a lattice line (any length). */
    private static boolean onLatticeAxisAligned(LineGridDetector.GridInfo g, float[] a, float[] b) {
        float dx = Math.abs(a[0] - b[0]), dy = Math.abs(a[1] - b[1]);
        if (dx < 0.6f && dy >= 0.6f) {
            float off = (a[0] - g.x0) % g.cellW;
            float d = Math.min(Math.abs(off), g.cellW - Math.abs(off));
            return d <= Math.max(0.35f, g.cellW * 0.12f);
        }
        if (dy < 0.6f && dx >= 0.6f) {
            float off = (a[1] - g.y0) % g.cellH;
            float d = Math.min(Math.abs(off), g.cellH - Math.abs(off));
            return d <= Math.max(0.35f, g.cellH * 0.12f);
        }
        return false;
    }

    private static boolean insideGrid(LineGridDetector.GridInfo g, float[] pt) {
        float mx = g.cellW, my = g.cellH;   // one-cell tolerance margin
        return pt[0] >= g.x0 - mx && pt[0] <= g.x1 + mx
            && pt[1] >= g.y0 - my && pt[1] <= g.y1 + my;
    }

    /** True if the segment is axis-aligned, long, and sits on a lattice line. */
    private static boolean isGridLine(LineGridDetector.GridInfo g, float[] a, float[] b) {
        float dx = Math.abs(a[0] - b[0]), dy = Math.abs(a[1] - b[1]);
        if (dx < 0.6f) {       // vertical
            if (dy < g.cellH * 1.6f) return false;          // short = backstitch
            float off = (a[0] - g.x0) % g.cellW;
            float d = Math.min(off, g.cellW - off);
            return d <= Math.max(0.35f, g.cellW * 0.12f);
        }
        if (dy < 0.6f) {       // horizontal
            if (dx < g.cellW * 1.6f) return false;
            float off = (a[1] - g.y0) % g.cellH;
            float d = Math.min(off, g.cellH - off);
            return d <= Math.max(0.35f, g.cellH * 0.12f);
        }
        return false;          // diagonal — never a grid line
    }
}
