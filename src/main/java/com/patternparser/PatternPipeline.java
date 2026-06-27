package com.patternparser;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.apache.pdfbox.pdmodel.PDDocument;

import java.io.File;
import java.io.FileWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * End-to-end pipeline: classify → extract per type → join legend → emit
 * {@link ParsedPattern.ParseResult}.
 *
 * Run: {@code java -cp pdf-pattern-parser.jar com.patternparser.PatternPipeline
 * file.pdf [...]} — writes {@code <name>.pattern.json} next to each PDF.
 */
public class PatternPipeline {

    public static ParsedPattern.ParseResult parse(File pdf) throws Exception {
        try (PDDocument doc = PDDocument.load(pdf)) {
            PatternTypeClassifier.Result cls = PatternTypeClassifier.classify(doc);

            ParsedPattern.ParseResult result = new ParsedPattern.ParseResult();
            result.sourceFile = pdf.getName();
            result.documentType = cls.type.name();

            switch (cls.type) {
                case MULTI_PAGE_TILED:
                case SINGLE_PAGE:
                    result.patterns.add(extractVector(doc, pdf.getName(), cls));
                    break;

                case IMAGE_EMBEDDED:
                    result.patterns.add(extractBestRaster(cls, pdf.getName()));
                    break;

                case MULTI_MINI:
                    extractMultiMini(doc, cls, result);
                    break;

                default:
                    result.warnings.add("no stitch grid found: " + cls.note);
            }
            return result;
        }
    }

    // =====================================================================
    // Vector (tiled + single page, including renditions)
    // =====================================================================

    static ParsedPattern extractVector(PDDocument doc, String name,
                                       PatternTypeClassifier.Result cls) {
        ParsedPattern out = new ParsedPattern();
        out.sourceFile = name;
        out.title = stripExt(name);
        out.projectType = cls.type.name();

        List<PageProfiler.PageProfile> chartPages = new ArrayList<>();
        Map<Integer, LineGridDetector.GridInfo> grids = new HashMap<>();
        Map<Integer, PageTransform> tfs = new HashMap<>();
        String symbolFont = null;
        int symbolFontN = 0;

        for (int idx : cls.chartPages) {
            PageProfiler.PageProfile p = cls.profiles.get(idx);
            chartPages.add(p);
            grids.put(idx, p.mainGrid());
            tfs.put(idx, PageTransform.forPage(p.rotation, p.width, p.height, p.glyphs, p.mainGrid()));
            if (p.dominantSymbolCount > symbolFontN) {
                symbolFontN = p.dominantSymbolCount;
                symbolFont = p.dominantSymbolFont;
            }
        }

        int[] declared = PatternTypeClassifier.declaredDims(cls.profiles);
        if (declared != null) {
            out.metadata.put("declaredDims", declared[0] + "x" + declared[1]);
        }

        // --- Placement ---
        List<TiledAssembler.Placement> placements;
        if (cls.type == ProjectType.SINGLE_PAGE && chartPages.size() > 1) {
            // renditions: all tiles at origin, content merged
            placements = new ArrayList<>();
            for (PageProfiler.PageProfile p : chartPages) {
                TiledAssembler.Placement pl = new TiledAssembler.Placement(
                        p.index, grids.get(p.index).nCols, grids.get(p.index).nRows);
                pl.method = "rendition";
                placements.add(pl);
            }
        } else if (chartPages.size() == 1) {
            PageProfiler.PageProfile p = chartPages.get(0);
            TiledAssembler.Placement pl = new TiledAssembler.Placement(
                    p.index, grids.get(p.index).nCols, grids.get(p.index).nRows);
            pl.method = "single";
            placements = new ArrayList<>();
            placements.add(pl);
        } else {
            placements = TiledAssembler.place(chartPages, grids, tfs, declared);
        }

        // --- Merge cell content ---
        Map<Long, CellContentExtractor.CellData> global = new LinkedHashMap<>();
        List<CellContentExtractor.BackSeg> backs = new ArrayList<>();
        int cols = 0, rows = 0;
        float cellSize = 0;
        int conflicts = 0;
        boolean lowConfidencePlacement = false;

        for (TiledAssembler.Placement pl : placements) {
            PageProfiler.PageProfile p = cls.profiles.get(pl.pageIndex);
            LineGridDetector.GridInfo g = grids.get(pl.pageIndex);
            CellContentExtractor.Content content =
                    CellContentExtractor.extract(p, g, tfs.get(pl.pageIndex));

            for (Map.Entry<Long, CellContentExtractor.CellData> e : content.cells.entrySet()) {
                int row = (int) (e.getKey() / 100000L) + pl.rowOff;
                int col = (int) (e.getKey() % 100000L) + pl.colOff;
                long key = row * 100000L + col;
                CellContentExtractor.CellData prev = global.get(key);
                CellContentExtractor.CellData cd = e.getValue();
                if (prev == null) {
                    global.put(key, cd);
                } else {
                    // merge renditions/overlaps: symbols + fills complement
                    if (prev.symbolId == null) prev.symbolId = cd.symbolId;
                    else if (cd.symbolId != null && !cd.symbolId.equals(prev.symbolId)) conflicts++;
                    if (prev.fillRgb < 0) prev.fillRgb = cd.fillRgb;
                }
            }
            for (CellContentExtractor.BackSeg b : content.backstitch) {
                backs.add(new CellContentExtractor.BackSeg(
                        b.x1 + pl.colOff, b.y1 + pl.rowOff,
                        b.x2 + pl.colOff, b.y2 + pl.rowOff, b.rgb));
            }

            cols = Math.max(cols, pl.colOff + pl.cols);
            rows = Math.max(rows, pl.rowOff + pl.rows);
            cellSize = Math.max(cellSize, g.cellW);
            if (!"edge-labels".equals(pl.method) && !"single".equals(pl.method)
                    && !"rendition".equals(pl.method)) {
                lowConfidencePlacement = true;
            }

            ParsedPattern.PagePlacement pp = new ParsedPattern.PagePlacement();
            pp.pageIndex = pl.pageIndex;
            pp.colOffset = pl.colOff;
            pp.rowOffset = pl.rowOff;
            pp.cols = pl.cols;
            pp.rows = pl.rows;
            pp.method = pl.method;
            out.sourcePages.add(pp);
        }

        // Snap to declared dims when the lattice over-spanned: edge ticks or a
        // sidebar legend can add phantom border lines (with sparse stray
        // content). Trim low-density edge columns/rows until dims match.
        if (declared != null && (cols > declared[0] || rows > declared[1])
                && cols >= declared[0] && rows >= declared[1] && !global.isEmpty()) {
            int[] colDen = new int[cols];
            int[] rowDen = new int[rows];
            for (Long key : global.keySet()) {
                int row = (int) (key / 100000L), col = (int) (key % 100000L);
                if (col >= 0 && col < cols) colDen[col]++;
                if (row >= 0 && row < rows) rowDen[row]++;
            }
            int c0 = 0, c1 = cols - 1, r0 = 0, r1 = rows - 1;
            float colMed = median(colDen), rowMed = median(rowDen);
            while (c1 - c0 + 1 > declared[0]) {
                boolean trimLeft = colDen[c0] <= colDen[c1];
                int d = trimLeft ? colDen[c0] : colDen[c1];
                if (d > colMed * 0.4f) break;            // edge looks like real content
                if (trimLeft) c0++; else c1--;
            }
            while (r1 - r0 + 1 > declared[1]) {
                boolean trimTop = rowDen[r0] <= rowDen[r1];
                int d = trimTop ? rowDen[r0] : rowDen[r1];
                if (d > rowMed * 0.4f) break;
                if (trimTop) r0++; else r1--;
            }
            if (c1 - c0 + 1 == declared[0] && r1 - r0 + 1 == declared[1]) {
                Map<Long, CellContentExtractor.CellData> shifted = new LinkedHashMap<>();
                for (Map.Entry<Long, CellContentExtractor.CellData> e : global.entrySet()) {
                    int row = (int) (e.getKey() / 100000L), col = (int) (e.getKey() % 100000L);
                    if (col < c0 || col > c1 || row < r0 || row > r1) continue;
                    shifted.put((row - r0) * 100000L + (col - c0), e.getValue());
                }
                global = shifted;
                List<CellContentExtractor.BackSeg> shiftedB = new ArrayList<>();
                for (CellContentExtractor.BackSeg b : backs) {
                    if (b.x1 < c0 - 1 || b.x1 > c1 + 2 || b.y1 < r0 - 1 || b.y1 > r1 + 2) continue;
                    shiftedB.add(new CellContentExtractor.BackSeg(
                            b.x1 - c0, b.y1 - r0, b.x2 - c0, b.y2 - r0, b.rgb));
                }
                backs = shiftedB;
                cols = declared[0];
                rows = declared[1];
                out.metadata.put("snappedToDeclared", "true");
            }
        }

        out.columns = cols;
        out.rows = rows;
        out.cellSize = cellSize;
        if (conflicts > 0) out.metadata.put("cellConflicts", String.valueOf(conflicts));
        if (lowConfidencePlacement) out.confidence = 0.7f;
        if (declared != null && (Math.abs(declared[0] - cols) > 2 || Math.abs(declared[1] - rows) > 2)) {
            out.metadata.put("warning",
                    "assembled " + cols + "x" + rows + " != declared " + declared[0] + "x" + declared[1]);
            out.confidence = Math.min(out.confidence, 0.6f);
        }

        // --- Legend ---
        List<ParsedPattern.PaletteEntry> legend = new ArrayList<>();
        for (PageProfiler.PageProfile p : cls.profiles) {
            PageTransform tf = tfs.containsKey(p.index) ? tfs.get(p.index)
                    : PageTransform.forPage(p.rotation, p.width, p.height, p.glyphs, null, p.geometry);
            LineGridDetector.GridInfo grid = grids.get(p.index);
            List<ParsedPattern.PaletteEntry> found =
                    DmcLegendExtractor.extract(p, tf, symbolFont, grid);
            if (found.size() > legend.size()) legend = found;   // best single source
        }

        // --- Palette resolution ---
        Map<String, Integer> bySymbol = new HashMap<>();
        Map<Integer, Integer> byRgb = new HashMap<>();
        for (ParsedPattern.PaletteEntry e : legend) {
            int i = out.palette.size();
            out.palette.add(e);
            if (e.symbol != null) bySymbol.put(e.symbol, i);
            byRgb.put(e.rgb, i);
        }

        for (Map.Entry<Long, CellContentExtractor.CellData> e : global.entrySet()) {
            int row = (int) (e.getKey() / 100000L);
            int col = (int) (e.getKey() % 100000L);
            CellContentExtractor.CellData cd = e.getValue();

            Integer pi = cd.symbolId != null ? bySymbol.get(cd.symbolId) : null;
            if (pi == null && cd.fillRgb >= 0) pi = byRgb.get(cd.fillRgb);
            if (pi == null) {
                ParsedPattern.PaletteEntry pe = new ParsedPattern.PaletteEntry();
                pe.symbol = cd.symbolId;
                pe.rgb = cd.fillRgb >= 0 ? cd.fillRgb : cd.symbolRgb;
                pe.fromLegend = false;
                pi = out.palette.size();
                out.palette.add(pe);
                if (cd.symbolId != null) bySymbol.put(cd.symbolId, pi);
                else if (cd.fillRgb >= 0) byRgb.put(cd.fillRgb, pi);
            }
            out.cells.add(new ParsedPattern.Cell(col, row, pi));
        }

        for (CellContentExtractor.BackSeg b : backs) {
            ParsedPattern.Backstitch bs = new ParsedPattern.Backstitch();
            bs.x1 = b.x1; bs.y1 = b.y1; bs.x2 = b.x2; bs.y2 = b.y2;
            bs.rgb = b.rgb;
            Integer pi = byRgb.get(b.rgb);
            if (pi != null) bs.p = pi;
            out.backstitches.add(bs);
        }
        out.metadata.put("legendEntries", String.valueOf(legend.size()));
        return out;
    }

    // =====================================================================
    // Raster
    // =====================================================================

    static ParsedPattern extractBestRaster(PatternTypeClassifier.Result cls, String name) {
        PageProfiler.PageProfile best = null;
        for (int idx : cls.chartPages) {
            PageProfiler.PageProfile p = cls.profiles.get(idx);
            if (best == null
                    || p.raster.gridCols * p.raster.gridRows
                       > best.raster.gridCols * best.raster.gridRows) {
                best = p;
            }
        }
        ParsedPattern pat = RasterGridExtractor.extract(best, name);
        pat.title = stripExt(name);
        return pat;
    }

    static void extractMultiMini(PDDocument doc, PatternTypeClassifier.Result cls,
                                 ParsedPattern.ParseResult result) {
        // Raster book: one pattern per distinct design (grouped by column count)
        List<Integer> usedCols = new ArrayList<>();
        for (int idx : cls.chartPages) {
            PageProfiler.PageProfile p = cls.profiles.get(idx);
            if (p.raster == null) continue;
            boolean dup = false;
            for (int c : usedCols) {
                if (Math.abs(c - p.raster.gridCols) <= 2) { dup = true; break; }
            }
            if (dup) continue;
            usedCols.add(p.raster.gridCols);
            ParsedPattern pat = RasterGridExtractor.extract(p, result.sourceFile);
            pat.projectType = ProjectType.MULTI_MINI.name();
            pat.title = stripExt(result.sourceFile) + " — p" + (idx + 1);
            result.patterns.add(pat);
        }
        // Vector multi-mini (≥2 grids on one page) — extract each grid
        for (int idx : cls.chartPages) {
            PageProfiler.PageProfile p = cls.profiles.get(idx);
            if (p.raster != null || !p.vectorChart || p.grids.size() < 2) continue;
            PageTransform tf = PageTransform.forPage(p.rotation, p.width, p.height,
                    p.glyphs, p.mainGrid());
            for (LineGridDetector.GridInfo g : p.grids) {
                if (g.nCols * g.nRows < 300) continue;
                ParsedPattern pat = new ParsedPattern();
                pat.sourceFile = result.sourceFile;
                pat.projectType = ProjectType.MULTI_MINI.name();
                pat.title = stripExt(result.sourceFile) + " — p" + (idx + 1);
                pat.columns = g.nCols;
                pat.rows = g.nRows;
                pat.cellSize = g.cellW;
                CellContentExtractor.Content content = CellContentExtractor.extract(p, g, tf);
                Map<String, Integer> bySym = new HashMap<>();
                for (Map.Entry<Long, CellContentExtractor.CellData> e : content.cells.entrySet()) {
                    CellContentExtractor.CellData cd = e.getValue();
                    String key = cd.symbolId != null ? cd.symbolId : "rgb:" + cd.fillRgb;
                    Integer pi = bySym.get(key);
                    if (pi == null) {
                        ParsedPattern.PaletteEntry pe = new ParsedPattern.PaletteEntry();
                        pe.symbol = cd.symbolId;
                        pe.rgb = cd.fillRgb >= 0 ? cd.fillRgb : cd.symbolRgb;
                        pi = pat.palette.size();
                        pat.palette.add(pe);
                        bySym.put(key, pi);
                    }
                    pat.cells.add(new ParsedPattern.Cell(
                            (int) (e.getKey() % 100000L), (int) (e.getKey() / 100000L), pi));
                }
                result.patterns.add(pat);
            }
        }
    }

    // =====================================================================

    static String stripExt(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    static float median(int[] vals) {
        int[] s = vals.clone();
        java.util.Arrays.sort(s);
        return s[s.length / 2];
    }

    public static void main(String[] args) throws Exception {
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        for (String arg : args) {
            File pdf = new File(arg);
            long t0 = System.currentTimeMillis();
            ParsedPattern.ParseResult res = parse(pdf);
            long ms = System.currentTimeMillis() - t0;

            File jsonOut = new File(pdf.getParentFile(),
                    stripExt(pdf.getName()) + ".pattern.json");
            try (Writer w = new FileWriter(jsonOut)) {
                gson.toJson(res, w);
            }

            System.out.printf(java.util.Locale.US, "%s → %s (%d ms)%n",
                    pdf.getName(), res.documentType, ms);
            for (ParsedPattern pat : res.patterns) {
                System.out.printf(java.util.Locale.US,
                        "  %dx%d cells=%d palette=%d backstitch=%d conf=%.2f %s%n",
                        pat.columns, pat.rows, pat.cells.size(), pat.palette.size(),
                        pat.backstitches.size(), pat.confidence, pat.metadata);
            }
            System.out.println("  wrote " + jsonOut.getName());
        }
    }
}
