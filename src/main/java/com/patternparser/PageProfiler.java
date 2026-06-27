package com.patternparser;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds a per-page feature profile used by {@link PatternTypeClassifier} and
 * the extractors. One content-stream pass collects geometry + images; text and
 * (optionally) raster analysis are added on top.
 */
public class PageProfiler {

    // ---------------------------------------------------------------------
    // Profile
    // ---------------------------------------------------------------------

    public static class PageProfile {
        public int index;                       // 0-based
        public float width, height;             // MediaBox
        public int rotation;
        public boolean mockupSkipped;            // >120k re ops page

        public PatternGeometry geometry;
        public List<LineGridDetector.GridInfo> grids = new ArrayList<>();
        public List<ImageCollector.PlacedImage> images = new ArrayList<>();
        public List<GlyphExtractor.Glyph> glyphs = new ArrayList<>();
        public String flatText = "";

        public int[] pageOfM;                   // {n, m} from "page N of M", or null
        public int[] declaredDims;              // {stitchesW, stitchesH}, or null
        public float imageCoverage;             // image area / page area (capped at 1)

        public RasterAnalysis.Result raster;    // null unless analyzed
        public List<ImageCollector.PlacedImage> rasterBlock; // images forming the analyzed block

        public int swatchCount;                 // largest uniform colored-rect group
        public String dominantSymbolFont;       // most frequent small-size font, if heavy
        public int dominantSymbolCount;

        public boolean vectorChart;
        public boolean rasterChart;
        public boolean legendish;

        public LineGridDetector.GridInfo mainGrid() {
            return grids.isEmpty() ? null : grids.get(0);
        }

        @Override public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append(String.format(java.util.Locale.US, "p%d[%s%s%s", index + 1,
                    vectorChart ? "VEC" : "", rasterChart ? "RAS" : "",
                    (!vectorChart && !rasterChart) ? (legendish ? "leg" : "-") : (legendish ? "+leg" : "")));
            if (mainGrid() != null) sb.append(' ').append(mainGrid().nCols).append('x').append(mainGrid().nRows);
            if (raster != null && raster.chartLike())
                sb.append(" r").append(raster.gridCols).append('x').append(raster.gridRows);
            if (declaredDims != null) sb.append(" decl=").append(declaredDims[0]).append('x').append(declaredDims[1]);
            if (pageOfM != null) sb.append(" pg").append(pageOfM[0]).append('/').append(pageOfM[1]);
            sb.append(']');
            return sb.toString();
        }
    }

    // ---------------------------------------------------------------------
    // Text probes
    // ---------------------------------------------------------------------

    private static final Pattern PAGE_OF   = Pattern.compile("page\\s*(\\d{1,3})\\s*of\\s*(\\d{1,3})");
    private static final Pattern DIMS_WH   = Pattern.compile("(?<!\\d)(\\d{2,4})\\s*w\\s*[x×]\\s*(\\d{2,4})\\s*h");
    private static final Pattern DIMS_HW   = Pattern.compile("(?<!\\d)(\\d{2,4})\\s*h\\s*[x×]\\s*(\\d{2,4})\\s*w");
    private static final Pattern DIMS_ST   = Pattern.compile("(?<!\\d)(\\d{2,4})\\s*[x×]\\s*(\\d{2,4})\\s*stitches");
    private static final Pattern DIMS_AREA = Pattern.compile("design\\s*area\\s*:?\\s*(\\d{2,4})\\s*[x×]\\s*(\\d{2,4})");

    // ---------------------------------------------------------------------
    // Profiling
    // ---------------------------------------------------------------------

    /** Profile one page. {@code analyzeRaster} enables image decoding (slower). */
    public static PageProfile profile(PDDocument doc, int pageIndex, boolean analyzeRaster) {
        PageProfile p = new PageProfile();
        p.index = pageIndex;

        PDPage page = doc.getPage(pageIndex);
        PDRectangle box = page.getMediaBox();
        p.width = box.getWidth();
        p.height = box.getHeight();
        p.rotation = page.getRotation();

        GraphicsStateParser gs = new GraphicsStateParser();
        DrawingOperatorParser draw = new DrawingOperatorParser(gs);
        ImageCollector imgs = new ImageCollector(gs);
        try {
            PdfParser.parse(page, gs, draw, imgs);
            p.geometry = draw.getGeometry();
            p.images = imgs.getImages();
        } catch (PdfParser.MockupPageException e) {
            p.mockupSkipped = true;
            p.geometry = new PatternGeometry();
        } catch (Exception e) {
            p.geometry = new PatternGeometry();
        }

        p.grids = LineGridDetector.detect(p.geometry, p.width, p.height);

        try {
            p.glyphs = GlyphExtractor.extract(doc, pageIndex);
        } catch (Exception ignored) { }
        p.flatText = GlyphExtractor.flatText(p.glyphs, 6000);

        Matcher m = PAGE_OF.matcher(p.flatText);
        if (m.find()) p.pageOfM = new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
        p.declaredDims = findDeclaredDims(p.flatText);

        float pageArea = p.width * p.height;
        float imgArea = 0;
        for (ImageCollector.PlacedImage im : p.images) imgArea += im.area();
        p.imageCoverage = Math.min(1f, imgArea / pageArea);

        // Vector chart: a big enough validated grid covering a real chunk of page
        LineGridDetector.GridInfo main = p.mainGrid();
        if (main != null) {
            float gridFrac = (main.width() * main.height()) / pageArea;
            p.vectorChart = main.nCols * main.nRows >= 300 && gridFrac >= 0.06f;
        }

        // Raster chart: only worth checking when there is no vector chart
        if (!p.vectorChart && analyzeRaster && p.imageCoverage >= 0.18f && !p.images.isEmpty()) {
            analyzeRasterBlock(p);
        }

        profileSymbolsAndSwatches(p);

        p.legendish = p.swatchCount >= 8
                && (p.flatText.contains("dmc") || p.flatText.contains("anchor")
                    || p.flatText.contains("madeira") || p.flatText.contains("floss")
                    || p.flatText.contains("color") || p.flatText.contains("colour"));
        return p;
    }

    private static int[] findDeclaredDims(String t) {
        Matcher m = DIMS_WH.matcher(t);
        if (m.find()) return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
        m = DIMS_HW.matcher(t);
        if (m.find()) return new int[]{Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1))};
        m = DIMS_ST.matcher(t);
        if (m.find()) return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
        m = DIMS_AREA.matcher(t);
        if (m.find()) return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
        return null;
    }

    // ---------------------------------------------------------------------
    // Raster block selection + analysis
    // ---------------------------------------------------------------------

    /**
     * Pick the dominant image block on the page: either the single largest
     * image, or a vertical stack of equal-width contiguous strips (book-style
     * chart pages are often rasterized as 3–4 full-width JPEG strips).
     * Decodes pixels and runs {@link RasterAnalysis}.
     */
    private static void analyzeRasterBlock(PageProfile p) {
        List<ImageCollector.PlacedImage> strips = findStripStack(p.images);
        try {
            BufferedImage img;
            List<ImageCollector.PlacedImage> block;
            if (strips.size() >= 2) {
                block = strips;
                img = mosaicVertically(strips);
            } else {
                ImageCollector.PlacedImage largest = null;
                for (ImageCollector.PlacedImage im : p.images) {
                    if (largest == null || im.area() > largest.area()) largest = im;
                }
                if (largest == null || largest.area() < p.width * p.height * 0.15f) return;
                if ((long) largest.pxWidth * largest.pxHeight > 90_000_000L) return;
                block = new ArrayList<>();
                block.add(largest);
                img = largest.image.getImage();
            }
            if (img == null) return;
            p.raster = RasterAnalysis.analyze(img);
            p.rasterBlock = block;
            p.rasterChart = p.raster.chartLike();
        } catch (Exception | OutOfMemoryError e) {
            // undecodable image — not a raster chart
        }
    }

    /** Find ≥2 same-width images stacked contiguously (top→bottom). */
    static List<ImageCollector.PlacedImage> findStripStack(List<ImageCollector.PlacedImage> images) {
        List<ImageCollector.PlacedImage> sorted = new ArrayList<>(images);
        sorted.sort(Comparator.comparingDouble(im -> -(im.y + im.height))); // top first (y-up space)
        List<ImageCollector.PlacedImage> best = new ArrayList<>();
        for (int s = 0; s < sorted.size(); s++) {
            List<ImageCollector.PlacedImage> run = new ArrayList<>();
            ImageCollector.PlacedImage prev = sorted.get(s);
            run.add(prev);
            for (int i = s + 1; i < sorted.size(); i++) {
                ImageCollector.PlacedImage im = sorted.get(i);
                boolean sameWidth = Math.abs(im.x - prev.x) < 2f
                        && Math.abs(im.width - prev.width) < 2f;
                boolean contiguous = Math.abs((prev.y) - (im.y + im.height)) < 3f;
                if (sameWidth && contiguous) {
                    run.add(im);
                    prev = im;
                }
            }
            if (run.size() > best.size()) best = run;
        }
        return best.size() >= 2 ? best : new ArrayList<ImageCollector.PlacedImage>();
    }

    /** Stack strip images into one tall image (scaled to common pixel width). */
    static BufferedImage mosaicVertically(List<ImageCollector.PlacedImage> strips) throws Exception {
        int width = strips.get(0).pxWidth;
        long totalH = 0;
        for (ImageCollector.PlacedImage s : strips) {
            totalH += Math.round(s.pxHeight * (width / (double) s.pxWidth));
        }
        if (totalH > 20000 || (long) width * totalH > 60_000_000L) {
            throw new IllegalStateException("mosaic too large");
        }
        BufferedImage out = new BufferedImage(width, (int) totalH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g2 = out.createGraphics();
        int y = 0;
        for (ImageCollector.PlacedImage s : strips) {
            BufferedImage im = s.image.getImage();
            int h = (int) Math.round(s.pxHeight * (width / (double) s.pxWidth));
            g2.drawImage(im, 0, y, width, h, null);
            y += h;
        }
        g2.dispose();
        return out;
    }

    // ---------------------------------------------------------------------
    // Symbol fonts and legend swatches
    // ---------------------------------------------------------------------

    private static void profileSymbolsAndSwatches(PageProfile p) {
        // Dominant small-text font (symbol glyphs come in the hundreds+)
        Map<String, Integer> fontCounts = new HashMap<>();
        for (GlyphExtractor.Glyph g : p.glyphs) {
            if (g.size <= 12) fontCounts.merge(g.font, 1, Integer::sum);
        }
        for (Map.Entry<String, Integer> e : fontCounts.entrySet()) {
            if (e.getValue() > p.dominantSymbolCount) {
                p.dominantSymbolCount = e.getValue();
                p.dominantSymbolFont = e.getKey();
            }
        }

        // Swatch groups: uniformly-sized colored fill rects outside the grid
        LineGridDetector.GridInfo grid = p.vectorChart ? p.mainGrid() : null;
        Map<String, List<PatternGeometry.Rect>> bySize = new HashMap<>();
        for (PatternGeometry.Rect r : p.geometry.getRectangles()) {
            if (r.fillColor == null) continue;
            float w = Math.abs(r.width), h = Math.abs(r.height);
            if (Math.min(w, h) < 3f || Math.max(w, h) > 80f) continue;
            if (grid != null
                    && r.x > grid.x0 - grid.cellW && r.x < grid.x1
                    && r.y > grid.y0 - grid.cellH && r.y < grid.y1) continue;
            String key = Math.round(w * 2) / 2f + "x" + Math.round(h * 2) / 2f;
            bySize.computeIfAbsent(key, k -> new ArrayList<>()).add(r);
        }
        for (List<PatternGeometry.Rect> group : bySize.values()) {
            if (group.size() < 4) continue;
            Set<String> colors = new HashSet<>();
            for (PatternGeometry.Rect r : group) colors.add(r.fillColor);
            if (colors.size() >= 4 && group.size() > p.swatchCount) {
                p.swatchCount = group.size();
            }
        }
    }
}
