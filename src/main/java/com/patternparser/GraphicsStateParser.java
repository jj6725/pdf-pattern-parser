package com.patternparser;

import org.apache.pdfbox.contentstream.PDContentStream;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.util.Matrix;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Tracks the Current Transformation Matrix (CTM) AND the current fill/stroke
 * colors across graphics-state save/restore pairs.
 *
 * Color operators handled:
 *   rg r g b        — set fill color  (DeviceRGB)
 *   RG r g b        — set stroke color (DeviceRGB)
 *   g  gray         — set fill color  (DeviceGray)
 *   G  gray         — set stroke color (DeviceGray)
 *   k  c m y k      — set fill color  (DeviceCMYK)
 *   K  c m y k      — set stroke color (DeviceCMYK)
 *   sc / scn        — set fill color  (current color space, simplified)
 *   SC / SCN        — set stroke color (current color space, simplified)
 *
 * Colors are stored as CSS rgb() strings so they can be embedded directly
 * in canvas JS without conversion.
 */
public class GraphicsStateParser extends PdfParser {

    // -------------------------------------------------------------------------
    // Saved graphics state snapshot
    // -------------------------------------------------------------------------

    private static class GState {
        Matrix ctm;
        String fillColor;
        String strokeColor;

        GState(Matrix ctm, String fill, String stroke) {
            this.ctm         = ctm;
            this.fillColor   = fill;
            this.strokeColor = stroke;
        }
    }

    // -------------------------------------------------------------------------
    // Live state
    // -------------------------------------------------------------------------

    private final Deque<GState> stack = new ArrayDeque<>();
    private Matrix current      = new Matrix();
    private String fillColor    = "rgb(0,0,0)";
    private String strokeColor  = "rgb(0,0,0)";

    // -------------------------------------------------------------------------
    // PdfParser lifecycle
    // -------------------------------------------------------------------------

    @Override
    public void begin(PDContentStream stream) throws IOException {
        stack.clear();
        current     = new Matrix();
        fillColor   = "rgb(0,0,0)";
        strokeColor = "rgb(0,0,0)";
    }

    @Override
    public void processOperator(Operator operator, Parameters params, PDResources resources)
            throws IOException {
        switch (operator.getName()) {

            // --- Graphics state stack ---

            case "q":
                stack.push(new GState(current.clone(), fillColor, strokeColor));
                break;

            case "Q":
                if (!stack.isEmpty()) {
                    GState gs = stack.pop();
                    current     = gs.ctm;
                    fillColor   = gs.fillColor;
                    strokeColor = gs.strokeColor;
                }
                break;

            // --- CTM ---

            case "cm":
                if (params.size() >= 6) {
                    Matrix cm = new Matrix(
                            params.getFloat(0), params.getFloat(1),
                            params.getFloat(2), params.getFloat(3),
                            params.getFloat(4), params.getFloat(5));
                    current = cm.multiply(current);
                }
                break;

            // --- Color: DeviceRGB ---

            case "rg": // fill
                if (params.size() >= 3) {
                    fillColor = rgb(params.getFloat(0), params.getFloat(1), params.getFloat(2));
                }
                break;

            case "RG": // stroke
                if (params.size() >= 3) {
                    strokeColor = rgb(params.getFloat(0), params.getFloat(1), params.getFloat(2));
                }
                break;

            // --- Color: DeviceGray ---

            case "g": // fill
                if (params.size() >= 1) {
                    float v = params.getFloat(0);
                    fillColor = rgb(v, v, v);
                }
                break;

            case "G": // stroke
                if (params.size() >= 1) {
                    float v = params.getFloat(0);
                    strokeColor = rgb(v, v, v);
                }
                break;

            // --- Color: DeviceCMYK ---

            case "k": // fill
                if (params.size() >= 4) {
                    fillColor = cmyk(params.getFloat(0), params.getFloat(1),
                                     params.getFloat(2), params.getFloat(3));
                }
                break;

            case "K": // stroke
                if (params.size() >= 4) {
                    strokeColor = cmyk(params.getFloat(0), params.getFloat(1),
                                       params.getFloat(2), params.getFloat(3));
                }
                break;

            // --- Color: generic (sc/SC/scn/SCN) ---
            // Simplified: treat operands as gray (1 value) or RGB (3 values).
            // CMYK (4 values) handled like k/K. Anything else → black.

            case "sc":
            case "scn":
                fillColor = genericColor(params);
                break;

            case "SC":
            case "SCN":
                strokeColor = genericColor(params);
                break;

            default:
                break;
        }
    }

    @Override
    public void end() throws IOException { }

    // -------------------------------------------------------------------------
    // Accessors
    // -------------------------------------------------------------------------

    public Matrix getCurrentMatrix() { return current; }
    public String getFillColor()     { return fillColor; }
    public String getStrokeColor()   { return strokeColor; }

    // -------------------------------------------------------------------------
    // Color helpers
    // -------------------------------------------------------------------------

    /** Convert 0–1 RGB components to a CSS rgb() string. */
    private static String rgb(float r, float g, float b) {
        return String.format("rgb(%d,%d,%d)", ch(r), ch(g), ch(b));
    }

    /** Convert 0–1 CMYK components to a CSS rgb() string. */
    private static String cmyk(float c, float m, float y, float k) {
        int r = ch((1 - c) * (1 - k));
        int g = ch((1 - m) * (1 - k));
        int b = ch((1 - y) * (1 - k));
        return String.format("rgb(%d,%d,%d)", r, g, b);
    }

    /** Clamp a 0–1 float to a 0–255 int channel value. */
    private static int ch(float v) {
        return Math.round(Math.max(0, Math.min(1, v)) * 255);
    }

    /**
     * Best-effort parse for sc/scn/SC/SCN where we don't track the current
     * color space. Handles 1 (gray), 3 (RGB), and 4 (CMYK) operands.
     */
    private static String genericColor(Parameters params) {
        int n = params.size();
        try {
            if (n >= 4) return cmyk(params.getFloat(0), params.getFloat(1),
                                    params.getFloat(2), params.getFloat(3));
            if (n == 3) return rgb(params.getFloat(0), params.getFloat(1), params.getFloat(2));
            if (n == 1) { float v = params.getFloat(0); return rgb(v, v, v); }
        } catch (Exception ignored) { }
        return "rgb(0,0,0)";
    }
}
