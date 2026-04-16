package com.patternparser;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Extracts positioned text from a single PDF page using PDFBox's
 * {@link PDFTextStripper}.
 *
 * <h2>Coordinate system</h2>
 * {@code PDFTextStripper} delivers {@link TextPosition} objects in a coordinate
 * system where (0,0) is the <em>top-left</em> of the page and Y increases
 * downward — i.e. the same orientation as HTML Canvas.  So
 * {@link TextPosition#getX()} and {@link TextPosition#getY()} can be used
 * directly as canvas coordinates without any Y-flip.
 *
 * <h2>Colors</h2>
 * {@code PDFTextStripper} does not expose the current text color, so all
 * extracted elements use black as a placeholder.  The canvas exporter renders
 * them in a semi-transparent dark color so they overlay the grid without
 * dominating it.
 */
public class TextExtractor {

    /**
     * Extract all positioned text characters on {@code pageIndex} (0-based).
     *
     * @param doc       the open PDF document (must stay open for the call)
     * @param pageIndex 0-based page number
     * @return list of {@link PatternGeometry.TextElement}, one per character cluster
     */
    public static List<PatternGeometry.TextElement> extractPage(PDDocument doc, int pageIndex)
            throws IOException {

        final List<PatternGeometry.TextElement> elements = new ArrayList<>();

        PDFTextStripper stripper = new PDFTextStripper() {
            @Override
            protected void processTextPosition(TextPosition text) {
                String unicode = text.getUnicode();
                if (unicode == null) return;

                // Skip pure whitespace — those are just spacing glyphs
                if (unicode.trim().isEmpty()) return;

                float fontSize = text.getFontSizeInPt();
                if (fontSize <= 0) fontSize = text.getHeight();
                if (fontSize <= 0) fontSize = 8;

                // TextPosition coordinates are already in canvas space (y-down)
                elements.add(new PatternGeometry.TextElement(
                        text.getX(),
                        text.getY(),
                        unicode,
                        fontSize,
                        "rgb(0,0,0)"
                ));
            }
        };

        stripper.setSortByPosition(false);
        stripper.setStartPage(pageIndex + 1); // PDFTextStripper uses 1-based pages
        stripper.setEndPage(pageIndex + 1);
        stripper.getText(doc);                // triggers processTextPosition callbacks

        return elements;
    }
}
