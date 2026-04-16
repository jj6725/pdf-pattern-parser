package com.patternparser;

import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSNumber;

import java.util.ArrayList;
import java.util.List;

/**
 * Holds the operand stack for a single PDF content stream operator.
 *
 * In a PDF content stream, operands always appear before their operator, e.g.:
 *   100 200 m   (moveto x=100 y=200)
 *   300 400 l   (lineto x=300 y=400)
 *
 * PDFStreamParser accumulates those raw values here, then dispatches the
 * operator to every registered PdfParser with this list attached.  After
 * dispatch the list is cleared so it is ready for the next operator.
 *
 * Mirrors the obfuscated `p021b3.Parameters` / `InterfaceC0843f` pair from
 * the original APK.
 */
public class Parameters {

    /** Raw operands in order of appearance. */
    public final List<Object> values = new ArrayList<>();

    /**
     * Returns the operand at {@code index}.  Negative indices count from the
     * end, so {@code get(-1)} is the last (most-recently-pushed) operand —
     * the same convention used by the original {@code mo6715a(-1)} call when
     * resolving a {@code Do} operator's XObject name.
     */
    public Object get(int index) {
        if (index < 0) {
            index = values.size() + index;
        }
        return values.get(index);
    }

    /** Convenience: last operand as a {@link COSName}. */
    public COSName lastName() {
        return (COSName) get(-1);
    }

    /** Convenience: operand at {@code index} as a float. */
    public float getFloat(int index) {
        Object v = get(index);
        if (v instanceof COSNumber) return ((COSNumber) v).floatValue();
        if (v instanceof Number) return ((Number) v).floatValue();
        throw new IllegalArgumentException("Operand at " + index + " is not a number: " + v);
    }

    public int size() {
        return values.size();
    }
}
