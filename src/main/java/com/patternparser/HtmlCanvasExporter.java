package com.patternparser;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;

/**
 * Converts a list of {@link PatternGeometry} pages into a self-contained HTML
 * file that renders each page on an HTML5 Canvas element.
 *
 * <h2>Coordinate mapping</h2>
 * PDF uses a bottom-left origin (Y increases upward).
 * Canvas uses a top-left origin (Y increases downward).
 * Path/rect Y coordinates are flipped: {@code canvasY = pageHeight - pdfY}.
 * Text element Y coordinates are already in canvas space (from PDFTextStripper).
 *
 * <h2>Color</h2>
 * Fill and stroke colors are per-shape CSS strings snapshotted at paint time
 * by {@link DrawingOperatorParser}. Each shape sets ctx.fillStyle/strokeStyle
 * before drawing.
 */
public class HtmlCanvasExporter {

    public static void export(List<PatternGeometry> pages,
                              List<Float> pageWidths,
                              List<Float> pageHeights,
                              File outputFile) throws IOException {

        try (PrintWriter out = new PrintWriter(new FileWriter(outputFile))) {
            writeHeader(out);
            writePageData(out, pages, pageWidths, pageHeights);
            writeFooter(out);
        }
    }

    /**
     * Renders all pages tiled onto a single large canvas.
     *
     * @param cols  number of grid columns; pass ≤ 0 to auto-compute as ceil(sqrt(n))
     */
    public static void exportMerged(List<PatternGeometry> pages,
                                    List<Float> pageWidths,
                                    List<Float> pageHeights,
                                    int cols,
                                    File outputFile) throws IOException {

        int n = pages.size();
        if (n == 0) return;

        int numCols = (cols <= 0) ? (int) Math.ceil(Math.sqrt(n)) : cols;
        int numRows = (int) Math.ceil((double) n / numCols);

        // Per-column max widths and per-row max heights
        float[] colWidths  = new float[numCols];
        float[] rowHeights = new float[numRows];
        for (int i = 0; i < n; i++) {
            int col = i % numCols;
            int row = i / numCols;
            colWidths[col]  = Math.max(colWidths[col],  pageWidths.get(i));
            rowHeights[row] = Math.max(rowHeights[row], pageHeights.get(i));
        }

        // Cumulative offsets
        float[] gridOffsetX = new float[numCols];
        float[] gridOffsetY = new float[numRows];
        for (int c = 1; c < numCols; c++) gridOffsetX[c] = gridOffsetX[c - 1] + colWidths[c - 1];
        for (int r = 1; r < numRows; r++) gridOffsetY[r] = gridOffsetY[r - 1] + rowHeights[r - 1];

        float totalWidth  = gridOffsetX[numCols - 1] + colWidths[numCols - 1];
        float totalHeight = gridOffsetY[numRows - 1] + rowHeights[numRows - 1];

        // Build per-page offset arrays
        List<Integer> indices   = new ArrayList<>();
        List<Float>   offsetsX  = new ArrayList<>();
        List<Float>   offsetsY  = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            indices.add(i);
            offsetsX.add(gridOffsetX[i % numCols]);
            offsetsY.add(gridOffsetY[i / numCols]);
        }

        try (PrintWriter out = new PrintWriter(new FileWriter(outputFile))) {
            writeMergedHeader(out);
            writeAssembledDraw(out, pages, pageWidths, pageHeights,
                               indices, offsetsX, offsetsY, "Merged");
            writeMergedFooter(out, totalWidth, totalHeight);
        }
    }

    /**
     * Renders only the chart pages identified by {@link ChartAssembler}, with
     * grid-aligned offsets so adjacent pages join seamlessly.
     */
    public static void exportAssembled(List<PatternGeometry> pages,
                                       List<Float> pageWidths,
                                       List<Float> pageHeights,
                                       ChartAssembler.AssemblyResult assembly,
                                       File outputFile) throws IOException {

        if (assembly == null || assembly.layout.isEmpty()) return;

        List<Integer> indices  = new ArrayList<>();
        List<Float>   offsetsX = new ArrayList<>();
        List<Float>   offsetsY = new ArrayList<>();
        for (ChartAssembler.PageLayout pl : assembly.layout) {
            indices.add(pl.originalIndex);
            offsetsX.add(pl.offsetX);
            offsetsY.add(pl.offsetY);
        }

        try (PrintWriter out = new PrintWriter(new FileWriter(outputFile))) {
            writeMergedHeader(out);
            writeAssembledDraw(out, pages, pageWidths, pageHeights,
                               indices, offsetsX, offsetsY, "Assembled");
            writeMergedFooter(out, assembly.totalWidth, assembly.totalHeight);
        }
    }

    // -------------------------------------------------------------------------
    // Merged-canvas HTML shell
    // -------------------------------------------------------------------------

    private static void writeMergedHeader(PrintWriter out) {
        out.println("<!DOCTYPE html>");
        out.println("<html lang='en'>");
        out.println("<head>");
        out.println("  <meta charset='UTF-8'>");
        out.println("  <title>PDF Pattern Viewer – Merged</title>");
        out.println("  <style>");
        out.println("    * { box-sizing: border-box; margin: 0; padding: 0; }");
        out.println("    body { background: #1a1a2e; color: #eee; font-family: sans-serif;");
        out.println("           display: flex; flex-direction: column; align-items: center; padding: 24px; gap: 16px; }");
        out.println("    h1 { font-size: 1.4rem; letter-spacing: 0.05em; }");
        out.println("    #canvasWrap { overflow: auto; max-width: 100%; }");
        out.println("    canvas { display: block; background: #fff; box-shadow: 0 4px 20px rgba(0,0,0,0.5); }");
        out.println("  </style>");
        out.println("</head>");
        out.println("<body>");
        out.println("  <h1>PDF Pattern Viewer – Merged</h1>");
        out.println("  <div id='canvasWrap'><canvas id='canvas'></canvas></div>");
        out.println("  <script>");
    }

    private static void writeMergedFooter(PrintWriter out, float totalWidth, float totalHeight) {
        out.println("  const canvas = document.getElementById('canvas');");
        out.println("  const ctx = canvas.getContext('2d');");
        out.printf( "  canvas.width  = %.2f;%n", totalWidth);
        out.printf( "  canvas.height = %.2f;%n", totalHeight);
        out.printf( "  ctx.clearRect(0, 0, %.2f, %.2f);%n", totalWidth, totalHeight);
        out.println("  ctx.lineWidth = 0.5;");
        out.println("  drawAll(ctx);");
        out.println("  </script>");
        out.println("</body>");
        out.println("</html>");
    }

    /**
     * Writes a JS function {@code drawAll(ctx)} that draws each listed page at
     * the specified canvas offset.  Works for both the simple grid merge and the
     * grid-aligned assembly produced by {@link ChartAssembler}.
     *
     * @param indices  which pages (0-based) to draw, in draw order
     * @param offsetsX per-entry {@code ctx.translate} X value
     * @param offsetsY per-entry {@code ctx.translate} Y value
     * @param label    comment label for the generated JS
     */
    private static void writeAssembledDraw(PrintWriter out,
                                           List<PatternGeometry> pages,
                                           List<Float> pageWidths,
                                           List<Float> pageHeights,
                                           List<Integer> indices,
                                           List<Float> offsetsX,
                                           List<Float> offsetsY,
                                           String label) {

        out.printf("  // %s view%n", label);
        out.println("  function drawAll(ctx) {");

        for (int i = 0; i < indices.size(); i++) {
            int   pageIdx = indices.get(i);
            float H       = pageHeights.get(pageIdx);
            float ox      = offsetsX.get(i);
            float oy      = offsetsY.get(i);
            PatternGeometry geo = pages.get(pageIdx);

            out.printf("    // --- page %d ---%n", pageIdx + 1);
            out.println("    ctx.save();");
            out.printf( "    ctx.translate(%.2f, %.2f);%n", ox, oy);

            writeRects(out, geo, H);
            writePaths(out, geo, H);
            writeText(out, geo);

            out.println("    ctx.restore();");
        }

        out.println("  }");
    }

    // -------------------------------------------------------------------------
    // HTML shell
    // -------------------------------------------------------------------------

    private static void writeHeader(PrintWriter out) {
        out.println("<!DOCTYPE html>");
        out.println("<html lang='en'>");
        out.println("<head>");
        out.println("  <meta charset='UTF-8'>");
        out.println("  <title>PDF Pattern Viewer</title>");
        out.println("  <style>");
        out.println("    * { box-sizing: border-box; margin: 0; padding: 0; }");
        out.println("    body { background: #1a1a2e; color: #eee; font-family: sans-serif;");
        out.println("           display: flex; flex-direction: column; align-items: center; padding: 24px; gap: 16px; }");
        out.println("    h1 { font-size: 1.4rem; letter-spacing: 0.05em; }");
        out.println("    .controls { display: flex; gap: 12px; align-items: center; }");
        out.println("    button { background: #16213e; color: #eee; border: 1px solid #444;");
        out.println("             padding: 8px 20px; border-radius: 4px; cursor: pointer; font-size: 0.9rem; }");
        out.println("    button:hover { background: #0f3460; }");
        out.println("    button:disabled { opacity: 0.35; cursor: default; }");
        out.println("    #pageInfo { min-width: 110px; text-align: center; font-size: 0.9rem; color: #aaa; }");
        out.println("    #stats { font-size: 0.75rem; color: #666; }");
        out.println("    #canvasWrap { overflow: auto; max-width: 100%; }");
        out.println("    canvas { display: block; background: #fff; box-shadow: 0 4px 20px rgba(0,0,0,0.5); }");
        out.println("  </style>");
        out.println("</head>");
        out.println("<body>");
        out.println("  <h1>PDF Pattern Viewer</h1>");
        out.println("  <div class='controls'>");
        out.println("    <button id='btnPrev' onclick='changePage(-1)'>&#8592; Prev</button>");
        out.println("    <span id='pageInfo'></span>");
        out.println("    <button id='btnNext' onclick='changePage(1)'>Next &#8594;</button>");
        out.println("  </div>");
        out.println("  <div id='stats'></div>");
        out.println("  <div id='canvasWrap'><canvas id='canvas'></canvas></div>");
        out.println("  <script>");
    }

    private static void writeFooter(PrintWriter out) {
        out.println("  const canvas = document.getElementById('canvas');");
        out.println("  const ctx = canvas.getContext('2d');");
        out.println("  let current = 0;");
        out.println();
        out.println("  function drawPage(idx) {");
        out.println("    const p = pages[idx];");
        out.println("    canvas.width  = p.width;");
        out.println("    canvas.height = p.height;");
        out.println("    ctx.clearRect(0, 0, p.width, p.height);");
        out.println("    ctx.lineWidth = 0.5;");
        out.println("    p.draw(ctx);");
        out.println("    document.getElementById('pageInfo').textContent =");
        out.println("      'Page ' + (idx+1) + ' / ' + pages.length;");
        out.println("    document.getElementById('stats').textContent =");
        out.println("      p.rects + ' rects  ·  ' + p.paths + ' paths  ·  ' + p.text + ' text';");
        out.println("    document.getElementById('btnPrev').disabled = idx === 0;");
        out.println("    document.getElementById('btnNext').disabled = idx === pages.length - 1;");
        out.println("  }");
        out.println();
        out.println("  function changePage(delta) {");
        out.println("    const next = current + delta;");
        out.println("    if (next >= 0 && next < pages.length) { current = next; drawPage(current); }");
        out.println("  }");
        out.println();
        out.println("  drawPage(0);");
        out.println("  </script>");
        out.println("</body>");
        out.println("</html>");
    }

    // -------------------------------------------------------------------------
    // Page data as JS
    // -------------------------------------------------------------------------

    private static void writePageData(PrintWriter out,
                                      List<PatternGeometry> pages,
                                      List<Float> pageWidths,
                                      List<Float> pageHeights) {
        out.println("  const pages = [");

        for (int i = 0; i < pages.size(); i++) {
            PatternGeometry geo = pages.get(i);
            float W = pageWidths.get(i);
            float H = pageHeights.get(i);

            out.printf("    { width: %.2f, height: %.2f, rects: %d, paths: %d, text: %d, draw: function(ctx) {%n",
                    W, H,
                    geo.getRectangles().size(),
                    geo.getPaths().size(),
                    geo.getTextElements().size());

            writeRects(out, geo, H);
            writePaths(out, geo, H);
            writeText(out, geo);

            out.println(i < pages.size() - 1 ? "    } }," : "    } }");
        }

        out.println("  ];");
    }

    // -------------------------------------------------------------------------
    // Rectangles
    // -------------------------------------------------------------------------

    private static void writeRects(PrintWriter out, PatternGeometry geo, float H) {
        if (geo.getRectangles().isEmpty()) return;
        out.println("      // --- rectangles ---");
        for (PatternGeometry.Rect r : geo.getRectangles()) {
            // PDF re: lower-left (x,y), w, h (h may be negative)
            // Canvas: upper-left = (x, H - y - max(h,0)), w=|w|, h=|h|
            float cx = r.x;
            float cy = H - r.y - Math.max(r.height, 0);
            float cw = Math.abs(r.width);
            float ch = Math.abs(r.height);

            out.println("      ctx.beginPath();");
            out.printf( "      ctx.rect(%.2f, %.2f, %.2f, %.2f);%n", cx, cy, cw, ch);
            if (r.fillColor != null) {
                out.printf("      ctx.fillStyle = '%s'; ctx.fill();%n", r.fillColor);
            }
            if (r.strokeColor != null) {
                out.printf("      ctx.strokeStyle = '%s'; ctx.stroke();%n", r.strokeColor);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Paths
    // -------------------------------------------------------------------------

    private static void writePaths(PrintWriter out, PatternGeometry geo, float H) {
        if (geo.getPaths().isEmpty()) return;
        out.println("      // --- paths ---");
        for (PatternGeometry.Path path : geo.getPaths()) {
            if (path.segments.isEmpty()) continue;

            out.println("      ctx.beginPath();");
            for (String seg : path.segments) {
                String line = segmentToJs(seg, H);
                if (line != null) out.println("      " + line);
            }
            if (path.fillColor != null) {
                out.printf("      ctx.fillStyle = '%s'; ctx.fill();%n", path.fillColor);
            }
            if (path.strokeColor != null) {
                out.printf("      ctx.strokeStyle = '%s'; ctx.stroke();%n", path.strokeColor);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Text
    // -------------------------------------------------------------------------

    private static void writeText(PrintWriter out, PatternGeometry geo) {
        if (geo.getTextElements().isEmpty()) return;
        out.println("      // --- text ---");
        // Group consecutive same-font, same-color runs to minimise ctx.font calls
        float lastSize = -1;
        String lastColor = null;
        for (PatternGeometry.TextElement el : geo.getTextElements()) {
            float sz = Math.max(1, el.fontSize);
            if (sz != lastSize) {
                out.printf("      ctx.font = '%.1fpx monospace';%n", sz);
                out.println("      ctx.textBaseline = 'alphabetic';");
                lastSize = sz;
            }
            if (!el.color.equals(lastColor)) {
                out.printf("      ctx.fillStyle = '%s';%n", el.color);
                lastColor = el.color;
            }
            // Escape the text for JS string literal
            String escaped = el.text
                    .replace("\\", "\\\\")
                    .replace("'", "\\'")
                    .replace("\n", "\\n")
                    .replace("\r", "");
            // TextPosition y is already in canvas space (y from top), use directly
            out.printf("      ctx.fillText('%s', %.2f, %.2f);%n", escaped, el.x, el.y);
        }
    }

    // -------------------------------------------------------------------------
    // Path segment → canvas JS
    // -------------------------------------------------------------------------

    private static String segmentToJs(String seg, float H) {
        String[] p = seg.split(" ");
        switch (p[0]) {
            case "M":
                return String.format("ctx.moveTo(%.2f, %.2f);", f(p[1]), H - f(p[2]));
            case "L":
                return String.format("ctx.lineTo(%.2f, %.2f);", f(p[1]), H - f(p[2]));
            case "C":
                return String.format("ctx.bezierCurveTo(%.2f, %.2f, %.2f, %.2f, %.2f, %.2f);",
                        f(p[1]), H - f(p[2]),
                        f(p[3]), H - f(p[4]),
                        f(p[5]), H - f(p[6]));
            case "V":
                return String.format("ctx.bezierCurveTo(%.2f, %.2f, %.2f, %.2f, %.2f, %.2f);",
                        f(p[1]), H - f(p[2]),
                        f(p[1]), H - f(p[2]),
                        f(p[3]), H - f(p[4]));
            case "Y":
                return String.format("ctx.bezierCurveTo(%.2f, %.2f, %.2f, %.2f, %.2f, %.2f);",
                        f(p[1]), H - f(p[2]),
                        f(p[3]), H - f(p[4]),
                        f(p[3]), H - f(p[4]));
            case "Z":
                return "ctx.closePath();";
            default:
                return null;
        }
    }

    private static float f(String s) {
        return Float.parseFloat(s);
    }
}
