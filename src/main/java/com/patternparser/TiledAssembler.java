package com.patternparser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Computes each chart page's (colOffset, rowOffset) in the assembled pattern.
 *
 * <h2>Offset sources, in order of trust</h2>
 * <ol>
 *   <li><b>Edge coordinate labels.</b> Most generators print absolute stitch
 *       numbers every 10 cells along the grid edges ("1 11 21 …" on the first
 *       tile, "81 91 …" on the next). Each label directly yields
 *       {@code offset = (value-1) - localIndex}; labels vote and the mode wins.
 *       This is exact even with partial tiles, asymmetric margins, or pages
 *       in unusual order — the failure modes of the old GCD approach.</li>
 *   <li><b>Declared dimensions.</b> "WxH stitches" on the cover: tiles are
 *       chained left-to-right in PDF order, wrapping into a new band when the
 *       declared width is reached.</li>
 *   <li><b>Uniform chaining.</b> No information at all: tiles chain
 *       left-to-right with a band break whenever the running width would
 *       exceed the widest-tile-based estimate; flagged low confidence.</li>
 * </ol>
 */
public class TiledAssembler {

    public static class Placement {
        public final int pageIndex;
        public int colOff, rowOff;
        public final int cols, rows;
        public String method;

        Placement(int pageIndex, int cols, int rows) {
            this.pageIndex = pageIndex;
            this.cols = cols;
            this.rows = rows;
        }
    }

    /** A numeric label token positioned in page space. */
    static class NumToken {
        final int value;
        final float x, y;     // page space (y-up)
        NumToken(int value, float x, float y) { this.value = value; this.x = x; this.y = y; }
    }

    // =====================================================================

    /**
     * @param pages      chart-page profiles in PDF order
     * @param grids      page index → grid
     * @param transforms page index → display transform
     * @param declared   declared pattern dims {w,h} or null
     */
    public static List<Placement> place(List<PageProfiler.PageProfile> pages,
                                        Map<Integer, LineGridDetector.GridInfo> grids,
                                        Map<Integer, PageTransform> transforms,
                                        int[] declared) {
        List<Placement> placements = new ArrayList<>();
        List<LabelOffsets> labels = new ArrayList<>();
        int topVotes = 0, bottomVotes = 0, leftVotes = 0, rightVotes = 0;

        for (PageProfiler.PageProfile p : pages) {
            LineGridDetector.GridInfo g = grids.get(p.index);
            placements.add(new Placement(p.index, g.nCols, g.nRows));
            LabelOffsets lo = edgeLabelOffsets(p, g, transforms.get(p.index));
            labels.add(lo);
            if (lo != null) {
                topVotes += lo.topN;
                bottomVotes += lo.bottomN;
                leftVotes += lo.leftN;
                rightVotes += lo.rightN;
            }
        }

        // Each axis may be numbered in either direction (rows bottom-up in the
        // WinStitch family, columns right-to-left in others). Whichever
        // direction makes the per-page votes cluster harder across the whole
        // document wins; mirrored offsets are converted to canonical
        // (left-origin, top-origin) afterwards.
        boolean bottomUp = bottomVotes > topVotes;
        boolean rightToLeft = rightVotes > leftVotes;

        boolean allLabeled = true;
        for (int i = 0; i < placements.size(); i++) {
            LabelOffsets lo = labels.get(i);
            Integer rowOff = lo == null ? null : (bottomUp ? lo.rowOffBottom : lo.rowOffTop);
            Integer colOff = lo == null ? null : (rightToLeft ? lo.colOffRight : lo.colOffLeft);
            if (lo != null && colOff != null && rowOff != null) {
                placements.get(i).colOff = colOff;
                placements.get(i).rowOff = rowOff;
                placements.get(i).method = "edge-labels";
            } else {
                allLabeled = false;
            }
        }

        // Convert mirrored axes to canonical using the labeled totals
        if (bottomUp) {
            int total = 0;
            for (Placement pl : placements) {
                if ("edge-labels".equals(pl.method)) total = Math.max(total, pl.rowOff + pl.rows);
            }
            for (Placement pl : placements) {
                if ("edge-labels".equals(pl.method)) pl.rowOff = total - pl.rowOff - pl.rows;
            }
        }
        if (rightToLeft) {
            int total = 0;
            for (Placement pl : placements) {
                if ("edge-labels".equals(pl.method)) total = Math.max(total, pl.colOff + pl.cols);
            }
            for (Placement pl : placements) {
                if ("edge-labels".equals(pl.method)) pl.colOff = total - pl.colOff - pl.cols;
            }
        }

        // Rebase so the smallest labeled offset is 0 (phantom-edge negatives)
        int minC = 0, minR = 0;
        for (Placement pl : placements) {
            if ("edge-labels".equals(pl.method)) {
                minC = Math.min(minC, pl.colOff);
                minR = Math.min(minR, pl.rowOff);
            }
        }
        if (minC < 0 || minR < 0) {
            for (Placement pl : placements) {
                if ("edge-labels".equals(pl.method)) {
                    pl.colOff -= minC;
                    pl.rowOff -= minR;
                }
            }
        }
        if (allLabeled) return placements;

        // Fallback: chain tiles in PDF order, wrapping at the declared width
        // (or, lacking that, at the width implied by the widest band start).
        int targetW = declared != null ? declared[0] : -1;
        int colOff = 0, rowOff = 0, bandRows = 0;
        for (Placement pl : placements) {
            if (targetW > 0 && colOff > 0 && colOff + pl.cols > targetW + 1) {
                rowOff += bandRows;
                colOff = 0;
                bandRows = 0;
            }
            if (pl.method == null) {
                pl.colOff = colOff;
                pl.rowOff = rowOff;
                pl.method = targetW > 0 ? "declared-dims" : "chained";
            } else {
                // keep label-derived offsets, but advance the chain from them
                colOff = pl.colOff;
                rowOff = pl.rowOff;
            }
            colOff += pl.cols;
            bandRows = Math.max(bandRows, pl.rows);
            if (targetW > 0 && colOff >= targetW) {
                rowOff += bandRows;
                colOff = 0;
                bandRows = 0;
            }
        }
        return placements;
    }

    // =====================================================================
    // Edge labels
    // =====================================================================

    /**
     * Returns {colOffset, rowOffset} derived from printed coordinate labels,
     * or null when there aren't enough labels to vote.
     */
    static boolean DEBUG = Boolean.getBoolean("assembler.debug");

    /**
     * Per-page label-derived offsets, in both numbering directions per axis:
     * generators exist that number rows bottom-up and/or columns right-to-left.
     */
    static class LabelOffsets {
        Integer colOffLeft;    int leftN;
        Integer colOffRight;   int rightN;
        Integer rowOffTop;     int topN;
        Integer rowOffBottom;  int bottomN;
    }

    static LabelOffsets edgeLabelOffsets(PageProfiler.PageProfile p,
                                         LineGridDetector.GridInfo g,
                                         PageTransform tf) {
        List<NumToken> tokens = numberTokens(p, tf);
        if (DEBUG) {
            System.err.printf(java.util.Locale.US,
                    "[asm] page %d: %d tokens, grid x=[%.1f,%.1f] y=[%.1f,%.1f] cell=%.2f%n",
                    p.index + 1, tokens.size(), g.x0, g.x1, g.y0, g.y1, g.cellW);
            for (NumToken t : tokens) {
                System.err.printf(java.util.Locale.US, "[asm]   v=%d at (%.1f, %.1f)%n",
                        t.value, t.x, t.y);
            }
        }

        Map<Integer, Integer> colLeftVotes = new HashMap<>();
        Map<Integer, Integer> colRightVotes = new HashMap<>();
        Map<Integer, Integer> rowTopVotes = new HashMap<>();
        Map<Integer, Integer> rowBottomVotes = new HashMap<>();
        float mx = g.cellW, my = g.cellH;

        for (NumToken t : tokens) {
            boolean inX = t.x >= g.x0 - mx && t.x <= g.x1 + mx;
            boolean inY = t.y >= g.y0 - my && t.y <= g.y1 + my;
            boolean above = t.y > g.y1 && t.y <= g.y1 + 3.5f * my;
            boolean below = t.y < g.y0 && t.y >= g.y0 - 3.5f * my;
            boolean left  = t.x < g.x0 && t.x >= g.x0 - 4.5f * mx;
            boolean right = t.x > g.x1 && t.x <= g.x1 + 4.5f * mx;

            if (inX && (above || below)) {
                int col = g.colAt(clamp(t.x, g.x0, g.x1 - 0.01f));
                if (col >= 0) {
                    colLeftVotes.merge(t.value - 1 - col, 1, Integer::sum);
                    colRightVotes.merge(t.value - 1 - (g.nCols - 1 - col), 1, Integer::sum);
                }
            } else if (inY && (left || right)) {
                int rowUp = g.rowAt(clamp(t.y, g.y0 + 0.01f, g.y1));
                if (rowUp >= 0) {
                    rowTopVotes.merge(t.value - 1 - (g.nRows - 1 - rowUp), 1, Integer::sum);
                    rowBottomVotes.merge(t.value - 1 - rowUp, 1, Integer::sum);
                }
            }
        }

        if (DEBUG) System.err.println("[asm]   colLeft=" + colLeftVotes
                + " colRight=" + colRightVotes
                + " rowTop=" + rowTopVotes + " rowBottom=" + rowBottomVotes);

        LabelOffsets lo = new LabelOffsets();
        int[] cl = winnerWithCount(colLeftVotes);
        int[] cr = winnerWithCount(colRightVotes);
        int[] top = winnerWithCount(rowTopVotes);
        int[] bottom = winnerWithCount(rowBottomVotes);
        if (cl != null)     { lo.colOffLeft = cl[0];       lo.leftN = cl[1]; }
        if (cr != null)     { lo.colOffRight = cr[0];      lo.rightN = cr[1]; }
        if (top != null)    { lo.rowOffTop = top[0];       lo.topN = top[1]; }
        if (bottom != null) { lo.rowOffBottom = bottom[0]; lo.bottomN = bottom[1]; }
        if (lo.colOffLeft == null && lo.colOffRight == null
                && lo.rowOffTop == null && lo.rowOffBottom == null) return null;
        return lo;
    }

    /** Group adjacent digit glyphs into multi-digit numbers, in page space. */
    static List<NumToken> numberTokens(PageProfiler.PageProfile p, PageTransform tf) {
        List<GlyphExtractor.Glyph> digits = new ArrayList<>();
        for (GlyphExtractor.Glyph g : p.glyphs) {
            // no font-size filter: reported sizes are unreliable under text
            // matrix scaling (labels have been seen reporting 25 pt)
            if (g.unicode.length() == 1 && Character.isDigit(g.unicode.charAt(0))) {
                digits.add(g);
            }
        }
        digits.sort((a, b) -> {
            int dy = Float.compare(Math.round(a.y / 2f), Math.round(b.y / 2f));
            return dy != 0 ? dy : Float.compare(a.x, b.x);
        });

        List<NumToken> out = new ArrayList<>();
        StringBuilder run = new StringBuilder();
        float runX0 = 0, runX1 = 0, runY = 0;
        GlyphExtractor.Glyph prev = null;
        for (GlyphExtractor.Glyph g : digits) {
            boolean cont = prev != null
                    && Math.round(g.y / 2f) == Math.round(prev.y / 2f)
                    && g.x - (prev.x + prev.width) < Math.max(1f, prev.size * 0.45f);
            if (!cont) {
                flushToken(out, run, runX0, runX1, runY, tf);
                run.setLength(0);
                runX0 = g.x;
            }
            run.append(g.unicode);
            runX1 = g.x + g.width;
            runY = g.y;
            prev = g;
        }
        flushToken(out, run, runX0, runX1, runY, tf);
        return out;
    }

    private static void flushToken(List<NumToken> out, StringBuilder run,
                                   float x0, float x1, float y, PageTransform tf) {
        if (run.length() == 0 || run.length() > 4) return;
        try {
            int v = Integer.parseInt(run.toString());
            if (v < 1 || v > 5000) return;
            float[] pt = tf.toPage((x0 + x1) / 2f, y - 2f);
            out.add(new NumToken(v, pt[0], pt[1]));
        } catch (NumberFormatException ignored) { }
    }

    private static Integer winner(Map<Integer, Integer> votes) {
        int[] w = winnerWithCount(votes);
        return w == null ? null : w[0];
    }

    /** {offset, voteCount}, or null without ≥2 agreeing votes forming a majority. */
    private static int[] winnerWithCount(Map<Integer, Integer> votes) {
        Integer best = null;
        int bestN = 0, total = 0;
        for (Map.Entry<Integer, Integer> e : votes.entrySet()) {
            total += e.getValue();
            if (e.getValue() > bestN) {
                bestN = e.getValue();
                best = e.getKey();
            }
        }
        // need at least 2 agreeing labels and a majority; small negative
        // offsets are legitimate (phantom lattice columns at the grid edge)
        if (best == null || bestN < 2 || bestN * 2 < total || best < -3) return null;
        return new int[]{best, bestN};
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
