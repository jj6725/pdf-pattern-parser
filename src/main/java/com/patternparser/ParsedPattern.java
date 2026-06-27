package com.patternparser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The output data model — everything the iOS app needs to render a zoomable,
 * tappable stitch grid. Plain fields only (Gson-friendly), no java.awt types.
 *
 * <h2>Coordinates</h2>
 * Stitch coordinates are 0-based, column 0 = leftmost, row 0 = topmost.
 * Backstitch endpoints are in fractional stitch units in the same frame
 * (e.g. a line from the top-left corner of cell (0,0) to the center of cell
 * (2,1) runs from (0.0, 0.0) to (2.5, 1.5)).
 *
 * <h2>Palette indexing</h2>
 * Cells and backstitches reference {@link #palette} by index. The app marks
 * progress per cell; (row * columns + col) is a stable cell key.
 *
 * <h2>Stitch types</h2>
 * v1 extraction fills {@link #cells} (full crosses) and {@link #backstitches}.
 * {@link #fractionals} and {@link #knots} are reserved slots so the schema
 * won't break when those are extracted later.
 */
public class ParsedPattern {

    // ------------------------------------------------------------------
    // Identity & shape
    // ------------------------------------------------------------------

    public String sourceFile;
    /** Best-effort title (from text or file name). */
    public String title;
    /** Structural type the parser detected (see {@link ProjectType}). */
    public String projectType;
    /** Stitch dimensions. */
    public int columns, rows;
    /** Detected cell size in PDF points (vector) or raster pixels (image). */
    public float cellSize;
    /** "pt" or "px" depending on source. */
    public String cellSizeUnit = "pt";

    // ------------------------------------------------------------------
    // Legend / palette
    // ------------------------------------------------------------------

    /** One thread color + its chart symbol. */
    public static class PaletteEntry {
        /** Symbol identity: Unicode char, or {@code g:<font>/<code>} fallback. */
        public String symbol;
        /** DMC code as printed: "321", "B5200", "Ecru"; may be null. */
        public String dmcCode;
        /** Numeric DMC code, or -1 when non-numeric/unknown. */
        public int dmcNumber = -1;
        /** Thread color name as printed, may be null. */
        public String colorName;
        /** 0xRRGGBB. */
        public int rgb;
        /** True if this entry came from the printed legend (vs synthesized). */
        public boolean fromLegend;
    }

    public List<PaletteEntry> palette = new ArrayList<>();

    // ------------------------------------------------------------------
    // Stitches
    // ------------------------------------------------------------------

    /** A full cross stitch occupying one cell. */
    public static class Cell {
        public int col, row;
        /** Index into {@link #palette}. */
        public int p;

        public Cell() { }
        public Cell(int col, int row, int p) { this.col = col; this.row = row; this.p = p; }
    }

    /** Sparse list — unstitched cells are simply absent. */
    public List<Cell> cells = new ArrayList<>();

    /** A backstitch line segment in fractional stitch units. */
    public static class Backstitch {
        public float x1, y1, x2, y2;
        /** Index into {@link #palette}, or -1 with {@link #rgb} set. */
        public int p = -1;
        public int rgb;
    }

    public List<Backstitch> backstitches = new ArrayList<>();

    /** Reserved: fractional stitches (half/quarter/three-quarter). */
    public static class Fractional {
        public int col, row;
        /** e.g. "HALF_TL_BR", "QUARTER_TL", "THREE_QUARTER_BR". */
        public String kind;
        public int p;
    }

    public List<Fractional> fractionals = new ArrayList<>();

    /** Reserved: French knots and other point stitches. */
    public static class Knot {
        public float x, y;     // fractional stitch units
        public String kind = "FRENCH_KNOT";
        public int p;
    }

    public List<Knot> knots = new ArrayList<>();

    // ------------------------------------------------------------------
    // Provenance & diagnostics
    // ------------------------------------------------------------------

    /** Where each source page landed in the assembled grid. */
    public static class PagePlacement {
        public int pageIndex;       // 0-based PDF page
        public int colOffset, rowOffset;
        public int cols, rows;      // tile size in cells
        /** "edge-labels", "declared-dims", "single", "raster" — how the offset was derived. */
        public String method;
    }

    public List<PagePlacement> sourcePages = new ArrayList<>();

    /** Free-form diagnostics: generator hints, warnings, declared dims, etc. */
    public Map<String, String> metadata = new LinkedHashMap<>();

    /** 0..1 — how confident the parser is that the grid content is right. */
    public float confidence = 1f;

    // ------------------------------------------------------------------

    /** Wrapper for documents that contain several patterns (MULTI_MINI). */
    public static class ParseResult {
        public String sourceFile;
        public String documentType;
        public List<ParsedPattern> patterns = new ArrayList<>();
        public List<String> warnings = new ArrayList<>();
    }
}
