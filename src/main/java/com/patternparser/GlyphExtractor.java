package com.patternparser;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Font-aware positioned-glyph extraction.
 *
 * Unlike {@link TextExtractor}, this keeps for every glyph:
 * <ul>
 *   <li>the Unicode string PDFBox derived (may be wrong for symbol fonts)</li>
 *   <li>the font base name with any subset prefix ({@code ABCDEF+}) stripped —
 *       needed for stable symbol fallback IDs</li>
 *   <li>the raw character code in the font — the stable part of a symbol's
 *       identity when ToUnicode is absent or lies</li>
 *   <li>the non-stroking color at draw time (legend rows, colored symbols)</li>
 * </ul>
 *
 * Coordinates are PDFBox "display space": origin top-left of the page
 * <em>as displayed</em> (page rotation already applied), y growing downward.
 */
public class GlyphExtractor {

    public static class Glyph {
        public final String unicode;   // may be empty if unmapped
        public final String font;     // subset prefix stripped
        public final int code;        // raw character code in the font
        public final float x, y;      // display space (rotation applied, y-down)
        public final float size;      // effective font size in pt
        public final float width;     // advance width in display units
        public final int rgb;         // non-stroking color 0xRRGGBB

        Glyph(String unicode, String font, int code,
              float x, float y, float size, float width, int rgb) {
            this.unicode = unicode;
            this.font = font;
            this.code = code;
            this.x = x;
            this.y = y;
            this.size = size;
            this.width = width;
            this.rgb = rgb;
        }

        /**
         * Stable symbol identity: the Unicode char when it looks trustworthy,
         * otherwise {@code g:<font>/<code>}.
         */
        public String symbolId() {
            if (unicode != null && !unicode.isEmpty()
                    && !unicode.equals("�")
                    && unicode.codePointAt(0) >= 0x21) {
                return unicode;
            }
            return "g:" + font + "/" + code;
        }

        @Override public String toString() {
            return String.format(java.util.Locale.US, "Glyph['%s' %s/%d @%.1f,%.1f sz=%.1f]",
                    unicode, font, code, x, y, size);
        }
    }

    /** Extract all non-whitespace glyphs on a page (0-based index). */
    public static List<Glyph> extract(PDDocument doc, int pageIndex) throws IOException {
        final List<Glyph> out = new ArrayList<>();

        PDFTextStripper stripper = new PDFTextStripper() {
            @Override
            protected void processTextPosition(TextPosition t) {
                String u = t.getUnicode();
                if (u != null && u.trim().isEmpty()) return;

                String font = "?";
                try {
                    String n = t.getFont().getName();
                    if (n != null) font = n.replaceFirst("^[A-Z]{6}\\+", "");
                } catch (Exception ignored) { }

                int code = -1;
                int[] codes = t.getCharacterCodes();
                if (codes != null && codes.length > 0) code = codes[0];

                int rgb = 0;
                try {
                    rgb = getGraphicsState().getNonStrokingColor().toRGB();
                } catch (Exception ignored) { }

                float size = t.getFontSizeInPt();
                if (size <= 0) size = t.getHeight();

                out.add(new Glyph(u == null ? "" : u, font, code,
                        t.getX(), t.getY(), size, t.getWidth(), rgb));
            }
        };
        stripper.setStartPage(pageIndex + 1);
        stripper.setEndPage(pageIndex + 1);
        stripper.getText(doc);
        return out;
    }

    /**
     * Concatenate glyphs in reading order (rows quantized to 3 pt) into a
     * lowercase string, inserting a single space at row breaks and at
     * horizontal gaps — so "Page 4" and "133x133" stay separate tokens for
     * regex probing while tightly-set runs stay joined.
     */
    public static String flatText(List<Glyph> glyphs, int maxChars) {
        List<Glyph> sorted = new ArrayList<>(glyphs);
        sorted.sort(Comparator.comparingDouble((Glyph g) -> Math.round(g.y / 3f))
                              .thenComparingDouble(g -> g.x));
        StringBuilder sb = new StringBuilder();
        Glyph prev = null;
        for (Glyph g : sorted) {
            if (prev != null) {
                boolean newRow = Math.round(g.y / 3f) != Math.round(prev.y / 3f);
                boolean gap = g.x - (prev.x + prev.width) > Math.max(1.5f, prev.size * 0.5f);
                if (newRow || gap) sb.append(' ');
            }
            sb.append(g.unicode);
            prev = g;
            if (sb.length() >= maxChars) break;
        }
        return sb.toString().toLowerCase(java.util.Locale.ROOT);
    }
}
