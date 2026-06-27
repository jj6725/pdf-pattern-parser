package com.patternparser;

import org.apache.pdfbox.pdmodel.PDDocument;

import java.util.ArrayList;
import java.util.List;

/**
 * Document-level project-type classification.
 *
 * <h2>Decision order and signals</h2>
 * <ol>
 *   <li><b>Vector first.</b> Pages with a validated vector grid
 *       ({@link LineGridDetector}: lattice fit, ≥300 cells, ≥6% page area)
 *       are chart pages. Vector evidence beats raster evidence because cover
 *       pages routinely embed large raster previews of the pattern.</li>
 *   <li><b>MULTI_MINI (vector)</b> — some page carries ≥2 disjoint validated
 *       grids, or distinct chart groups have inconsistent cell sizes.</li>
 *   <li><b>SINGLE_PAGE</b> — exactly one vector chart page, or several pages
 *       whose grids are <em>identical renditions</em> (same dims) matching a
 *       declared "WxH stitches" for the whole pattern.</li>
 *   <li><b>MULTI_PAGE_TILED</b> — several vector chart pages otherwise. Tiles
 *       share a cell size; partial tiles differ in dims, which is expected.</li>
 *   <li><b>Raster fallback.</b> No vector charts: pages whose dominant image
 *       block passes {@link RasterAnalysis} (regular dark-line lattice) are
 *       raster charts. ≥3 such pages → MULTI_MINI (book of patterns);
 *       1–2 → IMAGE_EMBEDDED (variants of one design); 0 → UNKNOWN.</li>
 * </ol>
 *
 * This replaces the fragile {@code rects > paths*3} legend skip: legend pages
 * simply never produce a validated stitch-grid lattice, and legend swatch
 * tables are rejected by the ≥300-cell / area / aspect checks.
 */
public class PatternTypeClassifier {

    public static class Result {
        public ProjectType type = ProjectType.UNKNOWN;
        public final List<PageProfiler.PageProfile> profiles = new ArrayList<>();
        public final List<Integer> chartPages = new ArrayList<>();   // 0-based
        public final List<Integer> legendPages = new ArrayList<>();  // 0-based
        public String note = "";

        @Override public String toString() {
            return type + " charts=" + chartPages + " legends=" + legendPages
                    + (note.isEmpty() ? "" : " (" + note + ")");
        }
    }

    /** Classify an open document. Profiles every page (decodes images only when needed). */
    public static Result classify(PDDocument doc) {
        Result r = new Result();
        int n = doc.getNumberOfPages();

        // Pass 1: profile all pages without raster decoding
        for (int i = 0; i < n; i++) {
            r.profiles.add(PageProfiler.profile(doc, i, false));
        }

        List<PageProfiler.PageProfile> vector = new ArrayList<>();
        for (PageProfiler.PageProfile p : r.profiles) {
            if (p.vectorChart) vector.add(p);
            if (p.legendish) r.legendPages.add(p.index);
        }

        if (!vector.isEmpty()) {
            classifyVector(r, vector);
            return r;
        }

        // Pass 2: no vector charts — raster analysis on candidate pages
        List<PageProfiler.PageProfile> raster = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            PageProfiler.PageProfile p = r.profiles.get(i);
            if (p.imageCoverage >= 0.18f && !p.images.isEmpty()) {
                PageProfiler.PageProfile rp = PageProfiler.profile(doc, i, true);
                r.profiles.set(i, rp);
                if (rp.rasterChart) raster.add(rp);
            }
        }

        if (raster.isEmpty()) {
            r.type = ProjectType.UNKNOWN;
            r.note = "no vector grid and no chart-like raster found";
            return r;
        }
        for (PageProfiler.PageProfile p : raster) r.chartPages.add(p.index);

        // Group raster chart pages that are renditions of one design (color +
        // symbols-only versions). The column count is the stable axis of the
        // raster lattice fit; row walks get cut short by legends/margins, so
        // they are deliberately ignored here.
        List<int[]> designs = new ArrayList<>();
        for (PageProfiler.PageProfile p : raster) {
            boolean matched = false;
            for (int[] d : designs) {
                if (Math.abs(d[0] - p.raster.gridCols) <= 2) {
                    matched = true;
                    break;
                }
            }
            if (!matched) designs.add(new int[]{p.raster.gridCols, p.raster.gridRows});
        }

        if (designs.size() >= 3 || raster.size() >= 8) {
            r.type = ProjectType.MULTI_MINI;
            r.note = raster.size() + " raster chart pages, " + designs.size()
                    + " distinct designs (pattern book)";
        } else {
            r.type = ProjectType.IMAGE_EMBEDDED;
            if (raster.size() > 1) {
                r.note = raster.size() + " raster chart pages, " + designs.size()
                        + " distinct design(s) — renditions/variants";
            }
        }
        return r;
    }

    // ---------------------------------------------------------------------

    private static void classifyVector(Result r, List<PageProfiler.PageProfile> vector) {
        for (PageProfiler.PageProfile p : vector) r.chartPages.add(p.index);

        // Multiple big disjoint grids on one page → independent mini patterns
        for (PageProfiler.PageProfile p : vector) {
            int bigGrids = 0;
            for (LineGridDetector.GridInfo g : p.grids) {
                if (g.nCols * g.nRows >= 300) bigGrids++;
            }
            if (bigGrids >= 2) {
                r.type = ProjectType.MULTI_MINI;
                r.note = "page " + (p.index + 1) + " has " + bigGrids + " disjoint grids";
                return;
            }
        }

        if (vector.size() == 1) {
            r.type = ProjectType.SINGLE_PAGE;
            return;
        }

        // Renditions vs tiles: identical grid dims on every chart page that
        // also match a declared full-pattern size → renditions of one chart.
        LineGridDetector.GridInfo first = vector.get(0).mainGrid();
        boolean allSameDims = true;
        for (PageProfiler.PageProfile p : vector) {
            LineGridDetector.GridInfo g = p.mainGrid();
            if (Math.abs(g.nCols - first.nCols) > 1 || Math.abs(g.nRows - first.nRows) > 1) {
                allSameDims = false;
                break;
            }
        }
        int[] declared = declaredDims(r.profiles);
        if (allSameDims && declared != null
                && Math.abs(declared[0] - first.nCols) <= 2
                && Math.abs(declared[1] - first.nRows) <= 2) {
            r.type = ProjectType.SINGLE_PAGE;
            r.note = vector.size() + " renditions of one " + first.nCols + "x" + first.nRows + " chart";
            return;
        }

        r.type = ProjectType.MULTI_PAGE_TILED;
        r.note = vector.size() + " tile pages";
    }

    /** First declared "W x H stitches" found anywhere in the document. */
    static int[] declaredDims(List<PageProfiler.PageProfile> profiles) {
        for (PageProfiler.PageProfile p : profiles) {
            if (p.declaredDims != null) return p.declaredDims;
        }
        return null;
    }
}
