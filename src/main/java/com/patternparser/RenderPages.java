package com.patternparser;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;

/**
 * Diagnostic: render selected PDF pages to PNG for visual inspection.
 *
 * Usage:
 *   java -cp pdf-pattern-parser.jar com.patternparser.RenderPages file.pdf outDir dpi page1 [page2 ...]
 */
public class RenderPages {
    public static void main(String[] args) throws Exception {
        File pdf = new File(args[0]);
        File outDir = new File(args[1]);
        float dpi = Float.parseFloat(args[2]);
        outDir.mkdirs();
        try (PDDocument doc = PDDocument.load(pdf)) {
            PDFRenderer renderer = new PDFRenderer(doc);
            for (int i = 3; i < args.length; i++) {
                int page = Integer.parseInt(args[i]); // 1-based
                BufferedImage img = renderer.renderImageWithDPI(page - 1, dpi);
                File out = new File(outDir, String.format("p%03d.png", page));
                ImageIO.write(img, "png", out);
                System.out.println("wrote " + out + " (" + img.getWidth() + "x" + img.getHeight() + ")");
            }
        }
    }
}
