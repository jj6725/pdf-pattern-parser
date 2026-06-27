package com.patternparser;

import java.util.List;

/**
 * Maps PDFTextStripper "display space" coordinates (page rotation applied,
 * origin top-left, y down) into the unrotated, y-up page space used by the
 * geometry parsers — so glyphs can be correlated with vector grids.
 *
 * For rotation 0 the mapping is fixed: {@code (x, H - y)}. For rotated pages
 * the axis order/signs depend on PDFBox internals, so the mapping is
 * <em>calibrated</em>: all plausible candidates are scored by how many glyph
 * centers land inside a reference box (the detected grid), and the best one
 * wins. This avoids hard-coding rotation conventions that vary by direction.
 */
public class PageTransform {

    /** kind: 0..3 = the four rotated-axis candidates, -1 = identity-flip (r=0). */
    private final int kind;
    private final float w, h;   // unrotated page size

    private PageTransform(int kind, float w, float h) {
        this.kind = kind;
        this.w = w;
        this.h = h;
    }

    /** Map a display-space point to unrotated y-up page space {x, y}. */
    public float[] toPage(float dx, float dy) {
        switch (kind) {
            case 0:  return new float[]{dy, dx};               // transpose
            case 1:  return new float[]{dy, w - dx};
            case 2:  return new float[]{h - dy, dx};
            case 3:  return new float[]{h - dy, w - dx};
            default: return new float[]{dx, h - dy};           // rotation 0: y-flip only
        }
    }

    /** Inverse of {@link #toPage}: page space → display space {x, y}. */
    public float[] toDisplay(float px, float py) {
        switch (kind) {
            case 0:  return new float[]{py, px};
            case 1:  return new float[]{w - py, px};
            case 2:  return new float[]{py, h - px};
            case 3:  return new float[]{w - py, h - px};
            default: return new float[]{px, h - py};
        }
    }

    /** True when the mapping swaps the axes (page rotated 90/270). */
    public boolean swapsAxes() { return kind >= 0; }

    public static PageTransform forPage(int rotation, float pageW, float pageH,
                                        List<GlyphExtractor.Glyph> glyphs,
                                        LineGridDetector.GridInfo grid) {
        return forPage(rotation, pageW, pageH, glyphs, grid, null);
    }

    /**
     * @param grid reference box for calibration; when null (legend pages) the
     *             bounding box of {@code geometry}'s filled rects is used
     */
    public static PageTransform forPage(int rotation, float pageW, float pageH,
                                        List<GlyphExtractor.Glyph> glyphs,
                                        LineGridDetector.GridInfo grid,
                                        PatternGeometry geometry) {
        if (rotation % 360 == 0 || glyphs.isEmpty()) {
            return new PageTransform(-1, pageW, pageH);
        }
        float bx0, bx1, by0, by1;
        if (grid != null) {
            bx0 = grid.x0; bx1 = grid.x1; by0 = grid.y0; by1 = grid.y1;
        } else if (geometry != null && !geometry.getRectangles().isEmpty()) {
            bx0 = Float.MAX_VALUE; bx1 = -Float.MAX_VALUE;
            by0 = Float.MAX_VALUE; by1 = -Float.MAX_VALUE;
            for (PatternGeometry.Rect r : geometry.getRectangles()) {
                if (r.fillColor == null) continue;
                bx0 = Math.min(bx0, r.x);
                bx1 = Math.max(bx1, r.x + Math.abs(r.width));
                by0 = Math.min(by0, r.y);
                by1 = Math.max(by1, r.y + Math.abs(r.height));
            }
            if (bx0 >= bx1 || by0 >= by1) return new PageTransform(-1, pageW, pageH);
            // pad: text sits beside the rects, not inside them
            float padX = (bx1 - bx0) * 0.5f + 40f, padY = 20f;
            bx0 -= padX; bx1 += padX; by0 -= padY; by1 += padY;
        } else {
            return new PageTransform(-1, pageW, pageH);
        }

        // Calibrate: pick the candidate that puts the most glyphs inside the box
        int bestKind = 0;
        int bestScore = -1;
        for (int k = 0; k < 4; k++) {
            PageTransform cand = new PageTransform(k, pageW, pageH);
            int score = 0;
            for (GlyphExtractor.Glyph g : glyphs) {
                float[] p = cand.toPage(g.x, g.y);
                if (p[0] >= bx0 && p[0] <= bx1 && p[1] >= by0 && p[1] <= by1) score++;
            }
            if (score > bestScore) {
                bestScore = score;
                bestKind = k;
            }
        }
        return new PageTransform(bestKind, pageW, pageH);
    }

    /** Parse a CSS "rgb(r,g,b)" string into 0xRRGGBB (black on failure). */
    public static int cssToRgb(String css) {
        if (css == null) return 0;
        try {
            int open = css.indexOf('(');
            int close = css.indexOf(')');
            String[] parts = css.substring(open + 1, close).split(",");
            int r = Integer.parseInt(parts[0].trim());
            int g = Integer.parseInt(parts[1].trim());
            int b = Integer.parseInt(parts[2].trim());
            return (r << 16) | (g << 8) | b;
        } catch (Exception e) {
            return 0;
        }
    }
}
