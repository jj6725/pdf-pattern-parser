package com.patternparser;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/**
 * v1 raster chart extraction: reconstruct the color grid from the chart image
 * by sampling cell interiors on the fitted lattice and quantizing the colors
 * into a palette.
 *
 * Symbols inside raster cells are NOT extracted in v1 (that needs per-cell
 * template clustering / OCR — see DESIGN.md); symbol-only B/W raster charts
 * therefore come out as a dark/empty occupancy grid with low confidence.
 */
public class RasterGridExtractor {

    /** Max RGB distance (Euclidean) for two samples to share a palette slot. */
    private static final int QUANT_DIST = 42;

    public static ParsedPattern extract(PageProfiler.PageProfile p, String sourceName) {
        ParsedPattern out = new ParsedPattern();
        out.sourceFile = sourceName;
        out.projectType = ProjectType.IMAGE_EMBEDDED.name();
        out.cellSizeUnit = "px";
        out.confidence = 0.6f;
        out.metadata.put("extraction", "raster-color-sampling");
        out.metadata.put("page", String.valueOf(p.index + 1));

        try {
            BufferedImage img;
            if (p.rasterBlock != null && p.rasterBlock.size() >= 2) {
                img = PageProfiler.mosaicVertically(p.rasterBlock);
            } else if (p.rasterBlock != null && p.rasterBlock.size() == 1) {
                img = p.rasterBlock.get(0).image.getImage();
            } else {
                out.metadata.put("warning", "no raster block");
                out.confidence = 0;
                return out;
            }

            RasterAnalysis.Result r = p.raster;
            float x0 = r.px0, x1 = r.px1, y0 = r.py0, y1 = r.py1, cell = r.cellPx;
            if (x0 < 0) {
                // lattice came from a center crop of a huge image: assume the
                // grid spans the whole image (true for full-design exports)
                x0 = 0; y0 = 0; x1 = img.getWidth(); y1 = img.getHeight();
                out.metadata.put("warning", "grid bounds extrapolated from crop lattice");
                out.confidence = 0.4f;
            }
            int cols = Math.round((x1 - x0) / cell);
            int rows = Math.round((y1 - y0) / cell);
            out.columns = cols;
            out.rows = rows;
            out.cellSize = cell;

            List<int[]> palette = new ArrayList<>();   // {r,g,b,count}
            int[][] cellColor = new int[rows][cols];

            for (int row = 0; row < rows; row++) {
                for (int col = 0; col < cols; col++) {
                    int rgb = sampleCell(img, x0 + col * cell, y0 + row * cell, cell);
                    cellColor[row][col] = rgb;
                }
            }

            // Quantize: background (near-white) cells are empty
            for (int row = 0; row < rows; row++) {
                for (int col = 0; col < cols; col++) {
                    int rgb = cellColor[row][col];
                    int rr = (rgb >> 16) & 0xFF, gg = (rgb >> 8) & 0xFF, bb = rgb & 0xFF;
                    if (rr > 215 && gg > 215 && bb > 215) continue;   // empty
                    int pi = matchPalette(palette, rr, gg, bb);
                    out.cells.add(new ParsedPattern.Cell(col, row, pi));
                }
            }

            for (int[] c : palette) {
                ParsedPattern.PaletteEntry e = new ParsedPattern.PaletteEntry();
                e.rgb = (c[0] << 16) | (c[1] << 8) | c[2];
                e.fromLegend = false;
                out.palette.add(e);
            }

            ParsedPattern.PagePlacement pp = new ParsedPattern.PagePlacement();
            pp.pageIndex = p.index;
            pp.cols = cols;
            pp.rows = rows;
            pp.method = "raster";
            out.sourcePages.add(pp);
        } catch (Exception | OutOfMemoryError e) {
            out.metadata.put("error", String.valueOf(e));
            out.confidence = 0;
        }
        return out;
    }

    /**
     * Median-ish sample of the central region of one cell (avoids grid lines
     * and symbol strokes dominating): samples a 3×3 pattern at 25–75% of the
     * cell and returns the brightest-quartile average, so a dark symbol on a
     * colored field reports the field color.
     */
    private static int sampleCell(BufferedImage img, float cx0, float cy0, float cell) {
        List<Integer> lumas = new ArrayList<>(9);
        List<Integer> rgbs = new ArrayList<>(9);
        for (int sy = 0; sy < 3; sy++) {
            for (int sx = 0; sx < 3; sx++) {
                int x = (int) (cx0 + cell * (0.3f + 0.2f * sx));
                int y = (int) (cy0 + cell * (0.3f + 0.2f * sy));
                if (x < 0 || y < 0 || x >= img.getWidth() || y >= img.getHeight()) continue;
                int rgb = img.getRGB(x, y) & 0xFFFFFF;
                int luma = (((rgb >> 16) & 0xFF) * 3 + ((rgb >> 8) & 0xFF) * 6 + (rgb & 0xFF)) / 10;
                rgbs.add(rgb);
                lumas.add(luma);
            }
        }
        if (rgbs.isEmpty()) return 0xFFFFFF;
        // average of the brightest 4 samples
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i < rgbs.size(); i++) idx.add(i);
        idx.sort((a, b) -> Integer.compare(lumas.get(b), lumas.get(a)));
        int n = Math.min(4, idx.size());
        int r = 0, g = 0, b = 0;
        for (int i = 0; i < n; i++) {
            int rgb = rgbs.get(idx.get(i));
            r += (rgb >> 16) & 0xFF;
            g += (rgb >> 8) & 0xFF;
            b += rgb & 0xFF;
        }
        return ((r / n) << 16) | ((g / n) << 8) | (b / n);
    }

    private static int matchPalette(List<int[]> palette, int r, int g, int b) {
        int bestI = -1;
        long bestD = Long.MAX_VALUE;
        for (int i = 0; i < palette.size(); i++) {
            int[] c = palette.get(i);
            long d = (long) (c[0] - r) * (c[0] - r) + (long) (c[1] - g) * (c[1] - g)
                   + (long) (c[2] - b) * (c[2] - b);
            if (d < bestD) { bestD = d; bestI = i; }
        }
        if (bestI >= 0 && bestD <= (long) QUANT_DIST * QUANT_DIST) {
            int[] c = palette.get(bestI);
            // running average keeps the centroid honest
            int cnt = c[3];
            c[0] = (c[0] * cnt + r) / (cnt + 1);
            c[1] = (c[1] * cnt + g) / (cnt + 1);
            c[2] = (c[2] * cnt + b) / (cnt + 1);
            c[3] = cnt + 1;
            return bestI;
        }
        palette.add(new int[]{r, g, b, 1});
        return palette.size() - 1;
    }
}
