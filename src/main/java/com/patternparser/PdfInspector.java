package com.patternparser;

import org.apache.pdfbox.contentstream.PDContentStream;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.pdfbox.util.Matrix;

import java.awt.geom.Point2D;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Step 1 diagnostic tool: reports content-stream level structure of pattern
 * PDFs so the classifier / extractor design can be grounded in real data.
 *
 * Usage:
 *   java -cp pdf-pattern-parser.jar com.patternparser.PdfInspector file.pdf [more.pdf ...]
 *
 * Per page it reports: MediaBox, operator histogram, image XObject placements,
 * grid-line analysis (2-point lines, thin rects, spacing modes), rect size
 * histogram, and a font-aware text summary with a reading-order sample.
 */
public class PdfInspector {

    // =========================================================================
    // Operator counting + image placement capture
    // =========================================================================

    /** Counts every operator and captures image XObject placements with CTM. */
    static class CountingParser extends PdfParser {
        final GraphicsStateParser gs;
        final Map<String, Integer> opCounts = new TreeMap<>();
        final List<String> imagePlacements = new ArrayList<>();

        CountingParser(GraphicsStateParser gs) { this.gs = gs; }

        @Override public void begin(PDContentStream stream) { }

        @Override
        public void processOperator(Operator op, Parameters params, PDResources resources) {
            String name = op.getName();
            opCounts.merge(name, 1, Integer::sum);

            if ("Do".equals(name)) {
                try {
                    PDXObject xobj = resources.getXObject(params.lastName());
                    if (xobj instanceof PDImageXObject) {
                        PDImageXObject img = (PDImageXObject) xobj;
                        Matrix ctm = gs.getCurrentMatrix();
                        Point2D.Float p0 = ctm.transformPoint(0, 0);
                        Point2D.Float p1 = ctm.transformPoint(1, 1);
                        imagePlacements.add(String.format(Locale.US,
                                "%s: %dx%d px, fmt=%s, cs=%s, placed=[%.1f,%.1f → %.1f,%.1f] (%.1f x %.1f pt)",
                                params.lastName().getName(),
                                img.getWidth(), img.getHeight(),
                                img.getSuffix(),
                                img.getColorSpace() != null ? img.getColorSpace().getName() : "?",
                                p0.x, p0.y, p1.x, p1.y,
                                Math.abs(p1.x - p0.x), Math.abs(p1.y - p0.y)));
                    }
                } catch (Exception ignored) { }
            }
        }

        @Override public void end() { }
    }

    // =========================================================================
    // Font-aware text capture
    // =========================================================================

    static class Glyph {
        final String unicode;
        final String font;
        final float x, y, size;
        Glyph(String unicode, String font, float x, float y, float size) {
            this.unicode = unicode; this.font = font; this.x = x; this.y = y; this.size = size;
        }
    }

    static List<Glyph> extractGlyphs(PDDocument doc, int pageIndex) throws IOException {
        final List<Glyph> glyphs = new ArrayList<>();
        PDFTextStripper stripper = new PDFTextStripper() {
            @Override
            protected void processTextPosition(TextPosition t) {
                String u = t.getUnicode();
                if (u == null || u.trim().isEmpty()) return;
                String font = t.getFont() != null && t.getFont().getName() != null
                        ? t.getFont().getName() : "?";
                glyphs.add(new Glyph(u, font, t.getX(), t.getY(), t.getFontSizeInPt()));
            }
        };
        stripper.setStartPage(pageIndex + 1);
        stripper.setEndPage(pageIndex + 1);
        stripper.getText(doc);
        return glyphs;
    }

    // =========================================================================
    // Geometry analysis helpers
    // =========================================================================

    /** Parsed 2-point line, or null. */
    static float[] asTwoPointLine(PatternGeometry.Path path) {
        List<float[]> pts = pathPoints(path);
        if (pts == null || pts.size() != 2) return null;
        float[] a = pts.get(0), b = pts.get(1);
        return new float[]{a[0], a[1], b[0], b[1]};
    }

    /** All M/L points if the path is a pure polyline (no curves), else null. */
    static List<float[]> pathPoints(PatternGeometry.Path path) {
        List<float[]> pts = new ArrayList<>();
        for (String seg : path.segments) {
            char c = seg.charAt(0);
            if (c == 'Z') continue;
            if (c != 'M' && c != 'L') return null; // curve present
            String[] parts = seg.split("\\s+");
            try {
                pts.add(new float[]{Float.parseFloat(parts[1]), Float.parseFloat(parts[2])});
            } catch (Exception e) { return null; }
        }
        return pts;
    }

    static List<Float> dedupe(List<Float> vals, float eps) {
        List<Float> sorted = new ArrayList<>(vals);
        Collections.sort(sorted);
        List<Float> out = new ArrayList<>();
        for (float v : sorted) {
            if (out.isEmpty() || v - out.get(out.size() - 1) > eps) out.add(v);
        }
        return out;
    }

    /** Top-N modes of consecutive gaps, rounded to 0.05 pt. */
    static String gapModes(List<Float> sortedUnique, int topN) {
        Map<Float, Integer> hist = new LinkedHashMap<>();
        for (int i = 1; i < sortedUnique.size(); i++) {
            float gap = Math.round((sortedUnique.get(i) - sortedUnique.get(i - 1)) * 20f) / 20f;
            hist.merge(gap, 1, Integer::sum);
        }
        List<Map.Entry<Float, Integer>> entries = new ArrayList<>(hist.entrySet());
        entries.sort(Map.Entry.<Float, Integer>comparingByValue().reversed());
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(topN, entries.size()); i++) {
            if (i > 0) sb.append(", ");
            sb.append(String.format(Locale.US, "%.2fpt x%d",
                    entries.get(i).getKey(), entries.get(i).getValue()));
        }
        return sb.length() == 0 ? "n/a" : sb.toString();
    }

    // =========================================================================
    // Per-page inspection
    // =========================================================================

    static void inspectPage(PDDocument doc, int i) throws Exception {
        PDPage page = doc.getPage(i);
        PDRectangle box = page.getMediaBox();
        System.out.printf(Locale.US, "%n--- Page %d: %.1f x %.1f pt, rotation=%d ---%n",
                i + 1, box.getWidth(), box.getHeight(), page.getRotation());

        GraphicsStateParser gs = new GraphicsStateParser();
        DrawingOperatorParser draw = new DrawingOperatorParser(gs);
        CountingParser count = new CountingParser(gs);

        try {
            PdfParser.parse(page, gs, draw, count);
        } catch (PdfParser.MockupPageException e) {
            System.out.println("  SKIPPED: " + e.getMessage());
            return;
        }

        // Operator histogram (only the interesting ones, plus total)
        StringBuilder ops = new StringBuilder("  ops: ");
        for (Map.Entry<String, Integer> e : count.opCounts.entrySet()) {
            if (e.getValue() >= 5 || "Do".equals(e.getKey()) || "BI".equals(e.getKey())
                    || "sh".equals(e.getKey())) {
                ops.append(e.getKey()).append('=').append(e.getValue()).append("  ");
            }
        }
        System.out.println(ops);

        // Images
        if (!count.imagePlacements.isEmpty()) {
            System.out.println("  images (" + count.imagePlacements.size() + "):");
            int shown = 0;
            for (String s : count.imagePlacements) {
                System.out.println("    " + s);
                if (++shown >= 6) {
                    System.out.println("    ... (" + (count.imagePlacements.size() - shown) + " more)");
                    break;
                }
            }
        }

        // Geometry: classify paths
        PatternGeometry geo = draw.getGeometry();
        List<Float> vx = new ArrayList<>(), hy = new ArrayList<>();
        int diag = 0, polyline = 0, curved = 0;
        float vMinY = Float.MAX_VALUE, vMaxY = -Float.MAX_VALUE;
        for (PatternGeometry.Path p : geo.getPaths()) {
            List<float[]> pts = pathPoints(p);
            if (pts == null) { curved++; continue; }
            if (pts.size() > 2) { polyline++; continue; }
            if (pts.size() != 2) continue;
            float[] a = pts.get(0), b = pts.get(1);
            if (Math.abs(a[0] - b[0]) < 1f) {
                vx.add((a[0] + b[0]) / 2f);
                vMinY = Math.min(vMinY, Math.min(a[1], b[1]));
                vMaxY = Math.max(vMaxY, Math.max(a[1], b[1]));
            } else if (Math.abs(a[1] - b[1]) < 1f) {
                hy.add((a[1] + b[1]) / 2f);
            } else {
                diag++;
            }
        }

        // Thin rects that may act as grid lines
        int thinV = 0, thinH = 0;
        Map<String, Integer> rectSizeHist = new LinkedHashMap<>();
        for (PatternGeometry.Rect r : geo.getRectangles()) {
            float w = Math.abs(r.width), h = Math.abs(r.height);
            if (w < 1.5f && h > 20f) thinV++;
            if (h < 1.5f && w > 20f) thinH++;
            String key = String.format(Locale.US, "%.1fx%.1f", w, h);
            rectSizeHist.merge(key, 1, Integer::sum);
        }

        List<Float> uvx = dedupe(vx, 1f), uhy = dedupe(hy, 1f);
        System.out.printf(Locale.US,
                "  paths: %d total | 2pt-lines: %d vert (%d unique X), %d horiz (%d unique Y), %d diag | polylines=%d curved=%d%n",
                geo.getPaths().size(), vx.size(), uvx.size(), hy.size(), uhy.size(), diag, polyline, curved);
        if (uvx.size() >= 3) {
            System.out.printf(Locale.US, "    vert X range [%.1f, %.1f], gap modes: %s%n",
                    uvx.get(0), uvx.get(uvx.size() - 1), gapModes(uvx, 3));
        }
        if (uhy.size() >= 3) {
            System.out.printf(Locale.US, "    horiz Y range [%.1f, %.1f], gap modes: %s%n",
                    uhy.get(0), uhy.get(uhy.size() - 1), gapModes(uhy, 3));
        }
        if (uvx.size() >= 3 && uhy.size() >= 3) {
            // crude cell-size estimate from the most common vertical gap
            float span = uvx.get(uvx.size() - 1) - uvx.get(0);
            float hspan = uhy.get(uhy.size() - 1) - uhy.get(0);
            System.out.printf(Locale.US,
                    "    grid candidate: %.1f x %.1f pt, %d x %d lines → ~%d x %d cells%n",
                    span, hspan, uvx.size(), uhy.size(), uvx.size() - 1, uhy.size() - 1);
        }

        // Rect summary
        List<Map.Entry<String, Integer>> rs = new ArrayList<>(rectSizeHist.entrySet());
        rs.sort(Map.Entry.<String, Integer>comparingByValue().reversed());
        StringBuilder rl = new StringBuilder();
        for (int k = 0; k < Math.min(4, rs.size()); k++) {
            if (k > 0) rl.append(", ");
            rl.append(rs.get(k).getKey()).append(" x").append(rs.get(k).getValue());
        }
        System.out.printf(Locale.US, "  rects: %d total (thinV=%d thinH=%d) | top sizes: %s%n",
                geo.getRectangles().size(), thinV, thinH, rl.length() == 0 ? "none" : rl);

        // Text
        List<Glyph> glyphs = extractGlyphs(doc, i);
        Map<String, Integer> fontHist = new LinkedHashMap<>();
        for (Glyph g : glyphs) fontHist.merge(g.font + "@" + String.format(Locale.US, "%.1f", g.size), 1, Integer::sum);
        List<Map.Entry<String, Integer>> fonts = new ArrayList<>(fontHist.entrySet());
        fonts.sort(Map.Entry.<String, Integer>comparingByValue().reversed());
        StringBuilder fl = new StringBuilder();
        for (int k = 0; k < Math.min(4, fonts.size()); k++) {
            if (k > 0) fl.append(", ");
            fl.append(fonts.get(k).getKey()).append(" x").append(fonts.get(k).getValue());
        }
        System.out.printf(Locale.US, "  text: %d glyphs | fonts: %s%n", glyphs.size(),
                fl.length() == 0 ? "none" : fl);

        // Reading-order sample (sorted by line, then x)
        if (!glyphs.isEmpty()) {
            List<Glyph> sorted = new ArrayList<>(glyphs);
            sorted.sort(Comparator.comparingDouble((Glyph g) -> Math.round(g.y / 3f) * 3f)
                                  .thenComparingDouble(g -> g.x));
            StringBuilder sample = new StringBuilder();
            float lastY = -1;
            for (Glyph g : sorted) {
                float qy = Math.round(g.y / 3f) * 3f;
                if (lastY >= 0 && qy != lastY) sample.append(" / ");
                lastY = qy;
                sample.append(g.unicode);
                if (sample.length() > 240) break;
            }
            System.out.println("  sample: " + sample);
        }
    }

    // =========================================================================
    // Main
    // =========================================================================

    public static void main(String[] args) throws Exception {
        String[] files = args.length > 0 ? args : new String[]{
                "resources/HP-US-standard-unnamed.pdf",
                "resources/GilmoreGirlsHoop_PDFforScreen.pdf",
                "resources/MinimasterpiecesJanuaryEtsy.pdf",
                "resources/VariegatedSnowflakePattern.pdf",
        };
        for (String f : files) {
            File file = new File(f);
            System.out.println("\n================================================================");
            System.out.println("FILE: " + file.getName() + " (" + (file.length() / 1024) + " KB)");
            System.out.println("================================================================");
            try (PDDocument doc = PDDocument.load(file)) {
                System.out.println("pages: " + doc.getNumberOfPages());
                for (int i = 0; i < doc.getNumberOfPages(); i++) {
                    inspectPage(doc, i);
                }
            } catch (Exception e) {
                System.out.println("ERROR: " + e);
            }
        }
    }
}
