package com.patternparser;

import org.apache.pdfbox.contentstream.PDContentStream;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.util.Matrix;

import java.awt.geom.Point2D;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Extracts geometric primitives (rectangles and paths) from PDF drawing
 * operators and stores them in a {@link PatternGeometry} result object.
 *
 * <h2>Color</h2>
 * Colors are NOT snapshotted at path-construction time; they are snapshotted
 * at the painting operator ({@code f}, {@code S}, {@code B}, etc.) from
 * {@link GraphicsStateParser}. This matches how PDF actually works: you build
 * the path, then paint it with whatever color is current at that moment.
 *
 * <h2>Rectangle handling</h2>
 * {@code re} appends to a {@code pendingRects} list (not immediately added to
 * geometry). Paint operators flush that list alongside the current path.
 */
public class DrawingOperatorParser extends PdfParser {

    private final GraphicsStateParser gsParser;
    private PatternGeometry geometry;

    /** Current open path (m/l/c/v/y/h segments). */
    private PatternGeometry.Path currentPath;

    /**
     * Rectangles accumulated from {@code re} operators that have not yet been
     * painted. Each entry is {x, y, w, h} in page space.
     */
    private final List<float[]> pendingRects = new ArrayList<>();

    public DrawingOperatorParser(GraphicsStateParser gsParser) {
        this.gsParser = gsParser;
    }

    // -------------------------------------------------------------------------
    // PdfParser lifecycle
    // -------------------------------------------------------------------------

    @Override
    public void begin(PDContentStream stream) throws IOException {
        geometry    = new PatternGeometry();
        currentPath = null;
        pendingRects.clear();
    }

    @Override
    public void processOperator(Operator operator, Parameters params, PDResources resources)
            throws IOException {

        switch (operator.getName()) {

            // ------------------------------------------------------------------
            // Path construction
            // ------------------------------------------------------------------

            case "m": {
                // Start a new subpath; flush any dangling open path first
                flushOpenPath();
                currentPath = new PatternGeometry.Path();
                if (params.size() >= 2) {
                    float[] pt = transform(params.getFloat(0), params.getFloat(1));
                    currentPath.segments.add(fmt("M", pt[0], pt[1]));
                }
                break;
            }

            case "l": {
                if (currentPath != null && params.size() >= 2) {
                    float[] pt = transform(params.getFloat(0), params.getFloat(1));
                    currentPath.segments.add(fmt("L", pt[0], pt[1]));
                }
                break;
            }

            case "c": {
                if (currentPath != null && params.size() >= 6) {
                    float[] p1 = transform(params.getFloat(0), params.getFloat(1));
                    float[] p2 = transform(params.getFloat(2), params.getFloat(3));
                    float[] p3 = transform(params.getFloat(4), params.getFloat(5));
                    currentPath.segments.add(String.format(
                            "C %.2f %.2f %.2f %.2f %.2f %.2f",
                            p1[0], p1[1], p2[0], p2[1], p3[0], p3[1]));
                }
                break;
            }

            case "v": {
                if (currentPath != null && params.size() >= 4) {
                    float[] p2 = transform(params.getFloat(0), params.getFloat(1));
                    float[] p3 = transform(params.getFloat(2), params.getFloat(3));
                    currentPath.segments.add(String.format(
                            "V %.2f %.2f %.2f %.2f", p2[0], p2[1], p3[0], p3[1]));
                }
                break;
            }

            case "y": {
                if (currentPath != null && params.size() >= 4) {
                    float[] p1 = transform(params.getFloat(0), params.getFloat(1));
                    float[] p3 = transform(params.getFloat(2), params.getFloat(3));
                    currentPath.segments.add(String.format(
                            "Y %.2f %.2f %.2f %.2f", p1[0], p1[1], p3[0], p3[1]));
                }
                break;
            }

            case "h": {
                if (currentPath != null) {
                    currentPath.segments.add("Z");
                }
                break;
            }

            case "re": {
                // Append rectangle — stored as pending until a paint op arrives.
                // All four corners go through the CTM (it may scale/rotate);
                // we store the axis-aligned bounding box of the result.
                if (params.size() >= 4) {
                    float x = params.getFloat(0);
                    float y = params.getFloat(1);
                    float w = params.getFloat(2);
                    float h = params.getFloat(3);
                    float[] p00 = transform(x, y);
                    float[] p10 = transform(x + w, y);
                    float[] p01 = transform(x, y + h);
                    float[] p11 = transform(x + w, y + h);
                    float minX = Math.min(Math.min(p00[0], p10[0]), Math.min(p01[0], p11[0]));
                    float maxX = Math.max(Math.max(p00[0], p10[0]), Math.max(p01[0], p11[0]));
                    float minY = Math.min(Math.min(p00[1], p10[1]), Math.min(p01[1], p11[1]));
                    float maxY = Math.max(Math.max(p00[1], p10[1]), Math.max(p01[1], p11[1]));
                    pendingRects.add(new float[]{minX, minY, maxX - minX, maxY - minY});
                }
                break;
            }

            // ------------------------------------------------------------------
            // Paint operators — snapshot colors here, then flush geometry
            // ------------------------------------------------------------------

            case "S": { // stroke path
                String sc = gsParser.getStrokeColor();
                flushRects(null, sc);
                if (currentPath != null) {
                    currentPath.strokeColor = sc;
                    currentPath.fillColor   = null;
                    geometry.addPath(currentPath);
                    currentPath = null;
                }
                break;
            }

            case "s": { // close + stroke
                if (currentPath != null) currentPath.segments.add("Z");
                String sc = gsParser.getStrokeColor();
                flushRects(null, sc);
                if (currentPath != null) {
                    currentPath.strokeColor = sc;
                    currentPath.fillColor   = null;
                    geometry.addPath(currentPath);
                    currentPath = null;
                }
                break;
            }

            case "f":
            case "F":
            case "f*": { // fill path (no stroke)
                String fc = gsParser.getFillColor();
                flushRects(fc, null);
                if (currentPath != null) {
                    currentPath.fillColor   = fc;
                    currentPath.strokeColor = null;
                    geometry.addPath(currentPath);
                    currentPath = null;
                }
                break;
            }

            case "B":
            case "B*": { // fill + stroke
                String fc = gsParser.getFillColor();
                String sc = gsParser.getStrokeColor();
                flushRects(fc, sc);
                if (currentPath != null) {
                    currentPath.fillColor   = fc;
                    currentPath.strokeColor = sc;
                    geometry.addPath(currentPath);
                    currentPath = null;
                }
                break;
            }

            case "b":
            case "b*": { // close + fill + stroke
                if (currentPath != null) currentPath.segments.add("Z");
                String fc = gsParser.getFillColor();
                String sc = gsParser.getStrokeColor();
                flushRects(fc, sc);
                if (currentPath != null) {
                    currentPath.fillColor   = fc;
                    currentPath.strokeColor = sc;
                    geometry.addPath(currentPath);
                    currentPath = null;
                }
                break;
            }

            case "n": { // end path without painting
                pendingRects.clear();
                currentPath = null;
                break;
            }

            default:
                break;
        }
    }

    @Override
    public void end() throws IOException {
        // Flush any dangling open path (no explicit paint op)
        flushOpenPath();
    }

    // -------------------------------------------------------------------------
    // Result access
    // -------------------------------------------------------------------------

    public PatternGeometry getGeometry() {
        return geometry;
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    /** Flush the pending rects list with the given fill/stroke colors. */
    private void flushRects(String fill, String stroke) {
        for (float[] r : pendingRects) {
            geometry.addRectangle(r[0], r[1], r[2], r[3], fill, stroke);
        }
        pendingRects.clear();
    }

    /** Flush a path that was started but never had a paint operator. */
    private void flushOpenPath() {
        if (currentPath != null && !currentPath.segments.isEmpty()) {
            geometry.addPath(currentPath);
        }
        currentPath = null;
    }

    private static String fmt(String op, float x, float y) {
        return String.format("%s %.2f %.2f", op, x, y);
    }

    private float[] transform(float x, float y) {
        Matrix ctm = gsParser.getCurrentMatrix();
        Point2D.Float pt = ctm.transformPoint(x, y);
        return new float[]{pt.x, pt.y};
    }
}
