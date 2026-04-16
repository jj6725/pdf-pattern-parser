package com.patternparser;

import org.apache.pdfbox.contentstream.PDContentStream;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;

import java.io.IOException;

/**
 * Abstract base for PDF content stream parsers.
 *
 * This is a faithful reimplementation of
 * {@code app.patternkeeper.android.chartimport.parser.PdfParser} from the
 * original APK, translated from the Android/tom_roush PDFBox API to the
 * standard Apache PDFBox 2.x API.
 *
 * <h2>Design</h2>
 * PDF content streams are sequences of operands followed by an operator, e.g.:
 * <pre>
 *   100 200 m    % moveto
 *   300 400 l    % lineto
 *   S            % stroke
 * </pre>
 * {@link #parse(PDPage, PdfParser...)} drives the token loop.  For each
 * operator it calls {@link #processOperator} on every registered parser.
 * Parsers may be composed freely — the static helpers run them all in one
 * pass over the stream.
 *
 * <h2>Special cases</h2>
 * <ul>
 *   <li>{@code Do} — inline XObject reference.  If the named XObject is a
 *       {@link PDFormXObject} (i.e. a nested drawing stream) the parser
 *       recurses into it, wrapping the call in synthetic {@code q}/{@code Q}
 *       (save/restore graphics state) operators so parsers can track state
 *       correctly.</li>
 *   <li>{@code re} — rectangle operator.  If it appears more than 120 000
 *       times on a single page a {@link MockupPageException} is thrown.  The
 *       original app used this to reject non-chart "mockup" PDFs.</li>
 * </ul>
 */
public abstract class PdfParser {

    // -------------------------------------------------------------------------
    // Exception
    // -------------------------------------------------------------------------

    /**
     * Thrown when a page contains more than 120 000 {@code re} (rectangle)
     * operators, which the original app used as a heuristic to detect PDFs
     * that are template mockups rather than actual cross-stitch charts.
     */
    public static class MockupPageException extends Exception {
        public MockupPageException() {
            super("Page exceeds 120 000 rectangle operators — likely a mockup PDF");
        }
    }

    // -------------------------------------------------------------------------
    // Static entry points (mirror m6847c / m6846d / m6845e)
    // -------------------------------------------------------------------------

    /**
     * Entry point: process a single {@link PDPage} through all supplied parsers.
     */
    public static void parse(PDPage page, PdfParser... parsers) throws IOException, MockupPageException {
        parseContentStream(page, parsers);
    }

    /**
     * Process a {@link PDContentStream} (page or form XObject) through all parsers.
     */
    public static void parseContentStream(PDContentStream stream, PdfParser... parsers)
            throws IOException, MockupPageException {
        for (PdfParser p : parsers) {
            p.begin(stream);
        }
        runTokenLoop(new PDFStreamParser(stream), stream.getResources(), parsers);
        for (PdfParser p : parsers) {
            p.end();
        }
    }

    /**
     * Core token loop: reads tokens from {@code streamParser}, accumulates
     * operands in a {@link Parameters} list, and dispatches each operator to
     * every parser.
     *
     * Mirrors the original {@code m6845e}.
     */
    public static void runTokenLoop(PDFStreamParser streamParser,
                                    PDResources resources,
                                    PdfParser... parsers)
            throws IOException, MockupPageException {

        Parameters params = new Parameters();
        int rectangleCount = 0;

        Object token;
        while ((token = streamParser.parseNextToken()) != null) {
            if (token instanceof Operator) {
                Operator op = (Operator) token;
                String name = op.getName();

                if ("Do".equals(name)) {
                    // Inline XObject — recurse if it is a form (nested stream).
                    try {
                        PDXObject xobj = resources.getXObject(params.lastName());
                        if (xobj instanceof PDFormXObject) {
                            PDFormXObject form = (PDFormXObject) xobj;
                            // Synthetic save-state before entering nested stream
                            for (PdfParser p : parsers) {
                                p.processOperator(Operator.getOperator("q"), params, resources);
                            }
                            runTokenLoop(new PDFStreamParser(form), form.getResources(), parsers);
                            // Synthetic restore-state after nested stream
                            for (PdfParser p : parsers) {
                                p.processOperator(Operator.getOperator("Q"), params, resources);
                            }
                        } else {
                            // Image XObject or other — pass through as-is
                            for (PdfParser p : parsers) {
                                p.processOperator(op, params, resources);
                            }
                        }
                    } catch (Exception ignored) {
                        // If XObject lookup fails, skip silently (matches original behaviour)
                    }

                } else {
                    if ("re".equals(name) && ++rectangleCount > 120_000) {
                        throw new MockupPageException();
                    }
                    for (PdfParser p : parsers) {
                        p.processOperator(op, params, resources);
                    }
                }

                params.values.clear();

            } else {
                // Operand — push onto the parameter stack
                params.values.add(token);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Abstract hooks (mirror mo633f / mo634b / mo635a)
    // -------------------------------------------------------------------------

    /**
     * Called once before any operators are dispatched for {@code stream}.
     * Implementations should initialise per-stream state here.
     */
    public abstract void begin(PDContentStream stream) throws IOException;

    /**
     * Called for every operator in the content stream (including synthetic
     * {@code q}/{@code Q} operators inserted around form XObjects).
     *
     * @param operator  the PDF operator
     * @param params    the operands that preceded the operator
     * @param resources the resource dictionary for the current stream
     */
    public abstract void processOperator(Operator operator, Parameters params, PDResources resources)
            throws IOException;

    /**
     * Called once after the last operator has been dispatched.
     * Implementations should finalise and emit their results here.
     */
    public abstract void end() throws IOException;
}
