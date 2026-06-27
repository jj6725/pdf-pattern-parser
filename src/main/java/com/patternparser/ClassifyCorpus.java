package com.patternparser;

import org.apache.pdfbox.pdmodel.PDDocument;

import java.io.File;
import java.util.Arrays;
import java.util.Locale;

/**
 * Validation harness: classify every PDF in a directory (default: resources/)
 * and print one line per file. Pass file paths to restrict, or -v for
 * per-page detail.
 */
public class ClassifyCorpus {

    public static void main(String[] args) throws Exception {
        boolean verbose = false;
        java.util.List<File> files = new java.util.ArrayList<>();
        for (String a : args) {
            if ("-v".equals(a)) verbose = true;
            else files.add(new File(a));
        }
        if (files.isEmpty()) {
            File dir = new File("resources");
            File[] all = dir.listFiles((d, name) -> name.toLowerCase(Locale.ROOT).endsWith(".pdf"));
            if (all != null) {
                Arrays.sort(all);
                files.addAll(Arrays.asList(all));
            }
        }

        int ok = 0, fail = 0;
        for (File f : files) {
            long t0 = System.currentTimeMillis();
            try (PDDocument doc = PDDocument.load(f)) {
                PatternTypeClassifier.Result res = PatternTypeClassifier.classify(doc);
                long ms = System.currentTimeMillis() - t0;

                StringBuilder sb = new StringBuilder();
                sb.append(String.format(Locale.US, "%-55s %3dp %5dms  %-16s",
                        trim(f.getName(), 55), doc.getNumberOfPages(), ms, res.type));
                sb.append(" charts=").append(res.chartPages.size());
                sb.append(" legends=").append(res.legendPages.size());

                // headline grid info
                for (int idx : res.chartPages) {
                    PageProfiler.PageProfile p = res.profiles.get(idx);
                    if (p.mainGrid() != null) {
                        sb.append(String.format(Locale.US, "  grid=%dx%d@%.2fpt",
                                p.mainGrid().nCols, p.mainGrid().nRows, p.mainGrid().cellW));
                        break;
                    }
                    if (p.raster != null && p.raster.chartLike()) {
                        sb.append(String.format(Locale.US, "  raster=%dx%d@%.1fpx",
                                p.raster.gridCols, p.raster.gridRows, p.raster.cellPx));
                        break;
                    }
                }
                int[] dd = PatternTypeClassifier.declaredDims(res.profiles);
                if (dd != null) sb.append("  decl=").append(dd[0]).append('x').append(dd[1]);
                if (!res.note.isEmpty()) sb.append("  // ").append(res.note);
                System.out.println(sb);

                if (verbose) {
                    for (PageProfiler.PageProfile p : res.profiles) {
                        System.out.println("    " + p);
                    }
                }
                ok++;
            } catch (Throwable e) {
                System.out.printf(Locale.US, "%-55s ERROR %s%n", trim(f.getName(), 55), e);
                fail++;
            }
        }
        System.out.printf(Locale.US, "%n%d processed, %d failed%n", ok, fail);
    }

    private static String trim(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }
}
