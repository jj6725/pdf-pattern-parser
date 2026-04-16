package com.patternparser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Collects all geometric primitives and text extracted from one PDF page.
 *
 * Coordinates are in PDF user-space units (points, 1 pt = 1/72 inch),
 * with the origin at the bottom-left of the MediaBox unless a CTM shifts it.
 * Text element coordinates are already in canvas space (y from top).
 */
public class PatternGeometry {

    // -------------------------------------------------------------------------
    // Rect
    // -------------------------------------------------------------------------

    public static class Rect {
        public final float x, y, width, height;
        /** CSS fill color, or {@code null} for no fill. */
        public final String fillColor;
        /** CSS stroke color, or {@code null} for no stroke. */
        public final String strokeColor;

        public Rect(float x, float y, float width, float height,
                    String fillColor, String strokeColor) {
            this.x           = x;
            this.y           = y;
            this.width       = width;
            this.height      = height;
            this.fillColor   = fillColor;
            this.strokeColor = strokeColor;
        }

        @Override public String toString() {
            return String.format("Rect[%.2f, %.2f, %.2f x %.2f fill=%s stroke=%s]",
                    x, y, width, height, fillColor, strokeColor);
        }
    }

    // -------------------------------------------------------------------------
    // Path
    // -------------------------------------------------------------------------

    /** A sequence of path segments. Colors are snapshotted at paint time. */
    public static class Path {
        public final List<String> segments   = new ArrayList<>();
        /** CSS fill color, or {@code null} for no fill. */
        public String fillColor   = null;
        /** CSS stroke color, or {@code null} for no stroke. */
        public String strokeColor = "rgb(0,0,0)";

        @Override public String toString() { return "Path" + segments; }
    }

    // -------------------------------------------------------------------------
    // TextElement
    // -------------------------------------------------------------------------

    /**
     * A single text run positioned in canvas coordinates (y from top of page).
     * Extracted via PDFBox's {@code PDFTextStripper}.
     */
    public static class TextElement {
        /** X from left of page, in points. */
        public final float x;
        /** Y from TOP of page, in points (canvas coordinate system). */
        public final float y;
        public final String text;
        public final float fontSize;
        /** CSS color for rendering. */
        public final String color;

        public TextElement(float x, float y, String text, float fontSize, String color) {
            this.x        = x;
            this.y        = y;
            this.text     = text;
            this.fontSize = fontSize;
            this.color    = color;
        }

        @Override public String toString() {
            return String.format("Text[%.1f,%.1f sz=%.1f %s]", x, y, fontSize, text);
        }
    }

    // -------------------------------------------------------------------------
    // Storage
    // -------------------------------------------------------------------------

    private final List<Rect>        rectangles   = new ArrayList<>();
    private final List<Path>        paths        = new ArrayList<>();
    private final List<TextElement> textElements = new ArrayList<>();

    // -------------------------------------------------------------------------
    // Mutation (called by parsers)
    // -------------------------------------------------------------------------

    public void addRectangle(float x, float y, float width, float height,
                             String fillColor, String strokeColor) {
        rectangles.add(new Rect(x, y, width, height, fillColor, strokeColor));
    }

    public void addPath(Path path) {
        paths.add(path);
    }

    public void addTextElement(TextElement el) {
        textElements.add(el);
    }

    // -------------------------------------------------------------------------
    // Read access
    // -------------------------------------------------------------------------

    public List<Rect>        getRectangles()   { return Collections.unmodifiableList(rectangles); }
    public List<Path>        getPaths()        { return Collections.unmodifiableList(paths); }
    public List<TextElement> getTextElements() { return Collections.unmodifiableList(textElements); }

    @Override
    public String toString() {
        return "PatternGeometry{rects=" + rectangles.size()
                + ", paths=" + paths.size()
                + ", text=" + textElements.size() + "}";
    }
}
