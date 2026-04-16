package com.patternparser;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Standalone entry point.
 *
 * Usage:
 *   java -jar pdf-pattern-parser.jar path/to/pattern.pdf [output.html]
 *
 * If an output path is not given, an HTML file is written next to the PDF
 * with the same base name.
 */
public class Main {

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("Usage: pdf-pattern-parser <path-to-pdf> [output.html]");
            System.exit(1);
        }

        File pdfFile = new File(args[0]);
        if (!pdfFile.exists()) {
            System.err.println("File not found: " + pdfFile.getAbsolutePath());
            System.exit(1);
        }

        // Derive output HTML path
        String htmlPath = args.length >= 2 ? args[1]
                : pdfFile.getAbsolutePath().replaceAll("(?i)\\.pdf$", "") + ".html";
        File htmlFile = new File(htmlPath);

        System.out.println("Loading: " + pdfFile.getAbsolutePath());

        List<PatternGeometry> allPages = new ArrayList<>();
        List<Float>           widths   = new ArrayList<>();
        List<Float>           heights  = new ArrayList<>();

        try (PDDocument doc = PDDocument.load(pdfFile)) {
            int pageCount = doc.getNumberOfPages();
            System.out.println("Pages: " + pageCount);

            for (int i = 0; i < pageCount; i++) {
                System.out.println("\n=== Page " + (i + 1) + " ===");
                PDPage page = doc.getPage(i);
                PDRectangle mediaBox = page.getMediaBox();

                float W = mediaBox.getWidth();
                float H = mediaBox.getHeight();
                widths.add(W);
                heights.add(H);
                System.out.printf("  Size: %.1f x %.1f pt%n", W, H);

                // GraphicsStateParser must come first so CTM is updated before
                // DrawingOperatorParser reads it for the same operator.
                GraphicsStateParser   gsParser   = new GraphicsStateParser();
                DrawingOperatorParser drawParser = new DrawingOperatorParser(gsParser);

                try {
                    PdfParser.parse(page, gsParser, drawParser);
                } catch (PdfParser.MockupPageException e) {
                    System.out.println("  [SKIPPED] " + e.getMessage());
                    allPages.add(new PatternGeometry()); // empty placeholder keeps page index intact
                    continue;
                }

                PatternGeometry geo = drawParser.getGeometry();

                // Extract positioned text and merge into geometry
                List<PatternGeometry.TextElement> textEls = TextExtractor.extractPage(doc, i);
                for (PatternGeometry.TextElement el : textEls) {
                    geo.addTextElement(el);
                }

                allPages.add(geo);
                System.out.println("  " + geo);

                // Brief console sample
                List<PatternGeometry.Rect> rects = geo.getRectangles();
                int rs = Math.min(rects.size(), 5);
                if (rs > 0) {
                    System.out.println("  First " + rs + " of " + rects.size() + " rectangles:");
                    for (int r = 0; r < rs; r++) System.out.println("    " + rects.get(r));
                }
                List<PatternGeometry.Path> paths = geo.getPaths();
                int ps = Math.min(paths.size(), 5);
                if (ps > 0) {
                    System.out.println("  First " + ps + " of " + paths.size() + " paths:");
                    for (int p = 0; p < ps; p++) System.out.println("    " + paths.get(p));
                }
            }
        }

        System.out.println("\nWriting HTML to: " + htmlFile.getAbsolutePath());
        HtmlCanvasExporter.export(allPages, widths, heights, htmlFile);

        // Simple merged view (all pages tiled in a grid, no grid alignment)
        String mergedPath = htmlPath.replaceAll("(?i)\\.html$", "") + "-merged.html";
        File mergedFile = new File(mergedPath);
        System.out.println("Writing merged HTML to: " + mergedFile.getAbsolutePath());
        HtmlCanvasExporter.exportMerged(allPages, widths, heights, 0, mergedFile);

        // Grid-aligned assembled view (chart pages only, joined on grid boundaries)
        System.out.println("\nRunning chart assembler...");
        ChartAssembler.AssemblyResult assembly =
                ChartAssembler.assemble(allPages, widths, heights);
        if (assembly != null) {
            String assembledPath = htmlPath.replaceAll("(?i)\\.html$", "") + "-assembled.html";
            File assembledFile = new File(assembledPath);
            System.out.println("\nWriting assembled HTML to: " + assembledFile.getAbsolutePath());
            HtmlCanvasExporter.exportAssembled(allPages, widths, heights, assembly, assembledFile);
        }

        System.out.println("Done.");
    }
}
