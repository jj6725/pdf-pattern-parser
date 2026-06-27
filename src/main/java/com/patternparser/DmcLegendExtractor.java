package com.patternparser;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds and parses the DMC color table from a page's color swatch rectangles
 * and positioned text.
 *
 * <h2>Anchor: swatches, not text</h2>
 * Every legend layout seen in the corpus prints one colored swatch rect per
 * thread. Swatches in a legend share one size, so uniform-size colored-rect
 * groups anchor the rows; the text grid around them varies by generator and
 * is parsed per row band:
 *
 * <pre>
 *   [symbol glyph] [box] [swatch] 1150  Dusty Rose Ultra Very Dark   (TCPDF)
 *   [swatch] [symbol] 2  DMC  310  Black                             (StitchArea)
 * </pre>
 *
 * Per swatch row band: the symbol is the glyph in a non-text font (or the
 * chart's dominant symbol font); the DMC code is the first standalone
 * 1–4-digit / B5200 / Ecru / Blanc token that isn't a strand count; the color
 * name is the alpha text after the code; RGB comes from the swatch fill.
 */
public class DmcLegendExtractor {

    /** Fonts that carry prose, not chart symbols. */
    private static boolean isTextFont(String font) {
        String f = font.toLowerCase(java.util.Locale.ROOT);
        return f.contains("times") || f.contains("helvetica") || f.contains("arial")
                || f.contains("tahoma") || f.contains("verdana") || f.contains("courier")
                || f.contains("roman") || f.contains("georgia") || f.contains("calibri")
                || f.contains("jeans");
    }

    /**
     * Extract legend entries from one page. {@code symbolFont} is the chart's
     * dominant symbol font (may be null); {@code chartGrid} excludes swatch
     * candidates inside the chart area (may be null).
     */
    static boolean DEBUG = Boolean.getBoolean("legend.debug");

    public static List<ParsedPattern.PaletteEntry> extract(PageProfiler.PageProfile p,
                                                           PageTransform tf,
                                                           String symbolFont,
                                                           LineGridDetector.GridInfo chartGrid) {
        List<PatternGeometry.Rect> swatches = findSwatches(p, chartGrid);
        if (DEBUG) {
            System.err.printf("[legend] page %d: %d swatches%s%n", p.index + 1, swatches.size(),
                    swatches.isEmpty() ? "" : " e.g. " + swatches.get(0));
        }
        if (swatches.isEmpty()) return new ArrayList<>();

        // Work in DISPLAY space throughout: legend rows are horizontal lines
        // of text there regardless of page rotation. Glyphs are already in
        // display space; swatch rects are mapped via the inverse transform.
        float[][] swDisp = new float[swatches.size()][]; // {cx, cy, w, h} display
        for (int i = 0; i < swatches.size(); i++) {
            PatternGeometry.Rect r = swatches.get(i);
            float[] c = tf.toDisplay(r.x + r.width / 2f, r.y + r.height / 2f);
            float dw = tf.swapsAxes() ? Math.abs(r.height) : Math.abs(r.width);
            float dh = tf.swapsAxes() ? Math.abs(r.width) : Math.abs(r.height);
            swDisp[i] = new float[]{c[0], c[1], dw, dh};
        }

        List<PGlyph> glyphs = new ArrayList<>();
        for (GlyphExtractor.Glyph g : p.glyphs) {
            glyphs.add(new PGlyph(g, g.x + g.width / 2f, g.y - g.size * 0.32f));
        }

        float pageDispW = tf.swapsAxes() ? p.height : p.width;
        List<ParsedPattern.PaletteEntry> entries = new ArrayList<>();
        Map<String, Integer> seenSymbols = new HashMap<>();

        for (int si = 0; si < swatches.size(); si++) {
            PatternGeometry.Rect sw = swatches.get(si);
            float cx = swDisp[si][0], cy = swDisp[si][1];
            float rowH = Math.max(swDisp[si][3], 5f);

            // Row band: glyphs vertically aligned with the swatch, from a bit
            // left of the swatch to the next swatch column (or page edge).
            float xLo = cx - swDisp[si][2] / 2f - rowH * 10f;
            float xHi = nextSwatchX(swDisp, si, pageDispW);
            List<PGlyph> row = new ArrayList<>();
            for (PGlyph g : glyphs) {
                if (Math.abs(g.py - cy) <= rowH * 0.75f && g.px >= xLo && g.px < xHi) {
                    row.add(g);
                }
            }
            row.sort(Comparator.comparingDouble(g -> g.px));

            ParsedPattern.PaletteEntry e = parseRow(row, sw, symbolFont);
            if (DEBUG) {
                StringBuilder sb = new StringBuilder();
                for (PGlyph g : row) sb.append(g.g.unicode);
                System.err.printf("[legend]   sw@(%.0f,%.0f %sx%s) row='%s' -> %s%n",
                        sw.x, sw.y, sw.width, sw.height,
                        sb.length() > 60 ? sb.substring(0, 60) : sb,
                        e == null ? "null" : e.dmcCode + "/" + e.colorName + "/" + e.symbol);
            }
            if (e == null) continue;
            e.rgb = PageTransform.cssToRgb(sw.fillColor);
            e.fromLegend = true;

            String key = e.symbol != null ? e.symbol : "rgb:" + e.rgb;
            Integer prior = seenSymbols.get(key);
            if (prior == null) {
                seenSymbols.put(key, entries.size());
                entries.add(e);
            }
        }
        return entries;
    }

    // ------------------------------------------------------------------

    private static class PGlyph {
        final GlyphExtractor.Glyph g;
        final float px, py;
        PGlyph(GlyphExtractor.Glyph g, float px, float py) { this.g = g; this.px = px; this.py = py; }
    }

    /** Uniform-size colored fill-rect groups outside the chart grid. */
    static List<PatternGeometry.Rect> findSwatches(PageProfiler.PageProfile p,
                                                   LineGridDetector.GridInfo chartGrid) {
        Map<String, List<PatternGeometry.Rect>> bySize = new LinkedHashMap<>();
        for (PatternGeometry.Rect r : p.geometry.getRectangles()) {
            if (r.fillColor == null) continue;
            float w = Math.abs(r.width), h = Math.abs(r.height);
            if (Math.min(w, h) < 3f || Math.max(w, h) > 80f) continue;
            float aspect = w / h;
            if (aspect < 0.15f || aspect > 7f) continue;
            if (chartGrid != null
                    && r.x > chartGrid.x0 - chartGrid.cellW && r.x < chartGrid.x1
                    && r.y > chartGrid.y0 - chartGrid.cellH && r.y < chartGrid.y1) continue;
            String key = Math.round(w * 2) / 2f + "x" + Math.round(h * 2) / 2f;
            bySize.computeIfAbsent(key, k -> new ArrayList<>()).add(r);
        }

        List<PatternGeometry.Rect> best = new ArrayList<>();
        for (List<PatternGeometry.Rect> group : bySize.values()) {
            if (group.size() < 4 || group.size() <= best.size()) continue;
            java.util.Set<String> colors = new java.util.HashSet<>();
            for (PatternGeometry.Rect r : group) colors.add(r.fillColor);
            if (colors.size() >= 3) best = group;
        }
        return best;
    }

    /** Right edge of this swatch's text zone in display space. */
    private static float nextSwatchX(float[][] swDisp, int si, float pageDispW) {
        float next = pageDispW;
        float cx = swDisp[si][0], cy = swDisp[si][1], h = swDisp[si][3];
        for (int i = 0; i < swDisp.length; i++) {
            if (i == si) continue;
            if (Math.abs(swDisp[i][1] - cy) > h) continue;            // other row
            if (swDisp[i][0] > cx + 1f) {
                next = Math.min(next, swDisp[i][0] - swDisp[i][2] / 2f - h * 8f);
            }
        }
        return Math.max(next, cx + swDisp[si][2] / 2f + 2f);
    }

    /**
     * Parse one row band: symbol (non-text font glyph), DMC code, color name.
     * Returns null when no DMC-code-like token exists in the row.
     */
    private static ParsedPattern.PaletteEntry parseRow(List<PGlyph> row,
                                                       PatternGeometry.Rect sw,
                                                       String symbolFont) {
        ParsedPattern.PaletteEntry e = new ParsedPattern.PaletteEntry();

        // Symbol: prefer glyph in the chart's symbol font, else any non-text font glyph
        for (PGlyph g : row) {
            boolean symFont = symbolFont != null && g.g.font.equals(symbolFont);
            boolean oddFont = !isTextFont(g.g.font);
            if (symFont || (e.symbol == null && oddFont
                    && !Character.isLetterOrDigit(firstChar(g.g.unicode)))) {
                e.symbol = g.g.symbolId();
                if (symFont) break;
            }
        }
        // Some symbol fonts map to letters/digits; second chance: glyph in
        // symbol font even if alphanumeric
        if (e.symbol == null && symbolFont != null) {
            for (PGlyph g : row) {
                if (g.g.font.equals(symbolFont)) { e.symbol = g.g.symbolId(); break; }
            }
        }

        // Tokenize text-font glyphs into words
        List<String> tokens = new ArrayList<>();
        List<Float> tokenX = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        PGlyph prev = null;
        float curX = 0;
        for (PGlyph g : row) {
            if (!isTextFont(g.g.font)) continue;
            boolean cont = prev != null
                    && g.g.x - (prev.g.x + prev.g.width) < Math.max(1f, prev.g.size * 0.45f);
            if (!cont && cur.length() > 0) {
                tokens.add(cur.toString());
                tokenX.add(curX);
                cur.setLength(0);
            }
            if (cur.length() == 0) curX = g.px;
            cur.append(g.g.unicode);
            prev = g;
        }
        if (cur.length() > 0) { tokens.add(cur.toString()); tokenX.add(curX); }

        // DMC code: first token that looks like one (skip strand counts ≤ 9
        // and the literal "DMC"/"Anchor" markers); name = alpha tokens after it
        int codeIdx = -1;
        for (int i = 0; i < tokens.size(); i++) {
            String t = tokens.get(i);
            String tl = t.toLowerCase(java.util.Locale.ROOT);
            if (tl.equals("dmc") || tl.equals("anchor") || tl.equals("madeira")) continue;
            if (t.matches("\\d{2,5}") || t.matches("[bB]\\d{3,4}")
                    || tl.equals("ecru") || tl.equals("blanc")) {
                codeIdx = i;
                e.dmcCode = t;
                try { e.dmcNumber = Integer.parseInt(t); } catch (NumberFormatException ignored) { }
                break;
            }
        }
        if (codeIdx < 0) return null;

        StringBuilder name = new StringBuilder();
        for (int i = codeIdx + 1; i < tokens.size(); i++) {
            String t = tokens.get(i);
            if (t.matches("\\d+") && name.length() > 0) break;   // next column starts
            if (t.matches("[\\p{L}'’\\-–]+\\.?,?\\d*")) {
                if (name.length() > 0) name.append(' ');
                name.append(t);
            }
        }
        if (name.length() > 0) e.colorName = name.toString();
        return e;
    }

    private static char firstChar(String s) {
        return s == null || s.isEmpty() ? ' ' : s.charAt(0);
    }
}
