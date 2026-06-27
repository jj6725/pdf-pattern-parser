package com.patternparser;

import org.apache.pdfbox.contentstream.PDContentStream;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.util.Matrix;

import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.List;

/**
 * Collects image XObject placements (with the CTM applied) during the
 * content-stream pass. Keeps a reference to the {@link PDImageXObject} so the
 * raster can be decoded later without re-walking the stream.
 */
public class ImageCollector extends PdfParser {

    /** One drawn image: placed bounding box in page space + the XObject. */
    public static class PlacedImage {
        public final String name;
        public final int pxWidth, pxHeight;
        public final float x, y, width, height;   // page-space bbox (y-up)
        public final PDImageXObject image;

        PlacedImage(String name, int pxWidth, int pxHeight,
                    float x, float y, float width, float height, PDImageXObject image) {
            this.name = name;
            this.pxWidth = pxWidth;
            this.pxHeight = pxHeight;
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            this.image = image;
        }

        public float area() { return width * height; }

        @Override public String toString() {
            return String.format(java.util.Locale.US, "Img[%s %dx%dpx @%.1f,%.1f %.1fx%.1fpt]",
                    name, pxWidth, pxHeight, x, y, width, height);
        }
    }

    private final GraphicsStateParser gs;
    private final List<PlacedImage> images = new ArrayList<>();

    public ImageCollector(GraphicsStateParser gs) {
        this.gs = gs;
    }

    @Override public void begin(PDContentStream stream) { }

    @Override
    public void processOperator(Operator operator, Parameters params, PDResources resources) {
        if (!"Do".equals(operator.getName())) return;
        try {
            PDXObject xobj = resources.getXObject(params.lastName());
            if (!(xobj instanceof PDImageXObject)) return;
            PDImageXObject img = (PDImageXObject) xobj;
            Matrix ctm = gs.getCurrentMatrix();
            Point2D.Float p0 = ctm.transformPoint(0, 0);
            Point2D.Float p1 = ctm.transformPoint(1, 0);
            Point2D.Float p2 = ctm.transformPoint(0, 1);
            Point2D.Float p3 = ctm.transformPoint(1, 1);
            float minX = Math.min(Math.min(p0.x, p1.x), Math.min(p2.x, p3.x));
            float maxX = Math.max(Math.max(p0.x, p1.x), Math.max(p2.x, p3.x));
            float minY = Math.min(Math.min(p0.y, p1.y), Math.min(p2.y, p3.y));
            float maxY = Math.max(Math.max(p0.y, p1.y), Math.max(p2.y, p3.y));
            images.add(new PlacedImage(params.lastName().getName(),
                    img.getWidth(), img.getHeight(),
                    minX, minY, maxX - minX, maxY - minY, img));
        } catch (Exception ignored) { }
    }

    @Override public void end() { }

    public List<PlacedImage> getImages() { return images; }
}
