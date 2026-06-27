Task: Design a robust cross-stitch PDF parser algorithm

  Context

  I'm building a Java library (pdf-pattern-parser) that reads cross-stitch pattern PDFs and extracts the stitch grid so
  it can be displayed in an iOS tracking app (similar to PatternKeeper). The library uses Apache PDFBox 2.0.31 on the JVM
  and will eventually be called from the iOS side via a server or a transpiled/compiled layer.
  
  The codebase already exists. Here is what's in it:

  - PdfParser — abstract base; drives the PDF content-stream token loop, recurses into form XObjects (Do operator), and
  guards against mockup pages (>120k re ops)
  - GraphicsStateParser — tracks CTM stack (q/Q/cm) and fill/stroke color operators (RGB, Gray, CMYK, sc/SC)
  - DrawingOperatorParser — collects Rect and Path primitives from paint operators; color is snapshotted at paint time
  - PatternGeometry — per-page bag: List<Rect>, List<Path>, List<TextElement>
  - TextExtractor — PDFTextStripper-based positioned-text extraction per page
  - ChartAssembler — attempts multi-page stitching:
    - Scans paths for simple M→L vertical/horizontal lines to find grid bounds and cell size
    - Classifies chart vs. legend pages with the heuristic rects > paths * 3 → skip
    - Groups pages by quantized gridMinY, detects column count via GCD of band sizes
    - Computes per-page canvas offsets (translateX/Y)
  - HtmlCanvasExporter — renders the result to an HTML5 Canvas file for visual inspection

  The PDF population

  I have ~60 real-world cross-stitch pattern PDFs covering at least four structural types:

  ┌────────────────┬───────────────────────────────────┬─────────────────────────────────────────────────────────────┐
  │      Type      │           Example file            │                         Description                         │
  ├────────────────┼───────────────────────────────────┼─────────────────────────────────────────────────────────────┤
  │ Multi-page     │ HP-US-standard-unnamed.pdf        │ One large pattern split across many pages that must be      │
  │ tiled          │                                   │ stitched together edge-to-edge at grid boundaries           │
  ├────────────────┼───────────────────────────────────┼─────────────────────────────────────────────────────────────┤
  │ Single-page    │ GilmoreGirlsHoop_PDFforScreen.pdf │ Entire pattern on one page (possibly tablet/screen format)  │
  ├────────────────┼───────────────────────────────────┼─────────────────────────────────────────────────────────────┤
  │ Multi-mini     │ MinimasterpiecesJanuaryEtsy.pdf   │ One PDF contains several distinct small patterns, each with │
  │                │                                   │  its own grid, that should be parsed as separate patterns   │
  ├────────────────┼───────────────────────────────────┼─────────────────────────────────────────────────────────────┤
  │ Image-embedded │ VariegatedSnowflakePattern.pdf    │ No vector drawing ops — the pattern grid is a JPG/PNG       │
  │                │                                   │ XObject embedded in the PDF                                 │
  └────────────────┴───────────────────────────────────┴─────────────────────────────────────────────────────────────┘

  Most patterns also include a DMC color chart (a table mapping symbol → DMC thread number → color name → RGB), usually
  on a separate page or in a sidebar. This needs to be extracted separately.

  The current algorithm's weaknesses

  1. Image-based patterns silently produce zero geometry — the DrawingOperatorParser collects nothing, ChartAssembler
  finds no grid, and the pattern is lost.
  2. Legend classification is fragile — the rects > paths * 3 heuristic misclassifies some chart pages and passes some
  legend pages through.
  3. GCD-based column detection breaks for irregular layouts (different-width columns, asymmetric padding, partial last
  rows).
  4. No cell content extraction — we detect that a grid exists but don't extract what's in each cell (symbol, fill
  color).
  5. No multi-mini detection — no logic to split a page into N independent sub-patterns.
  6. No DMC chart extraction — text is extracted character-by-character but never grouped into color-chart rows.
  7. No project-type classification — downstream (iOS app) needs to know which structural type it's dealing with before
  it can render correctly.
  8. Output is HTML only — the iOS app needs a structured data model (JSON or a domain object), not a canvas script.

  What I need from you

  Please do the following steps in order:

  Step 1 — Inspect the example PDFs

  Using PDFBox (or any PDF inspection tool you have access to), look at the following files and report what you find at
  the content-stream level:

  - resources/HP-US-standard-unnamed.pdf (multi-page tiled)
  - resources/GilmoreGirlsHoop_PDFforScreen.pdf (single-page)
  - resources/MinimasterpiecesJanuaryEtsy.pdf (multi-mini)
  - resources/VariegatedSnowflakePattern.pdf (image-embedded)

  For each file, report:
  - Number of pages, page dimensions
  - What drawing primitives are present (vector paths, re rectangles, image XObjects)
  - Whether a recognizable grid is present, and if so, approximate cell size and grid dimensions
  - Whether a DMC color chart is visible in the text or geometry
  - Any structural anomalies
  
  Step 2 — Design the project-type classifier

  Propose an algorithm (pseudocode or Java) that examines a PDDocument and classifies it as one of:
  - MULTI_PAGE_TILED — pages are pieces of one larger grid
  - SINGLE_PAGE — entire grid on one page
  - MULTI_MINI — multiple independent grids on one or more pages
  - IMAGE_EMBEDDED — grid is a raster image, not vector
  
  The classifier should be robust to the heuristic failures described above. Explain the signals you use for each class
  and the decision order.

  Step 3 — Design the grid extractor for each type

  For each project type, propose an algorithm to extract:
  1. A 2D logical grid: GridCell[rows][cols] where each cell holds a fill color (as RGB) and/or a symbol character
  2. The grid's stitch dimensions (N columns × M rows)
  3. The detected cell size in PDF points
  
  For IMAGE_EMBEDDED, describe how to use PDFBox's PDImageXObject API to extract the raster image, and propose an
  image-analysis approach (pixel sampling, color quantization, or template matching) to reconstruct the logical grid.

  For MULTI_MINI, describe how to detect sub-pattern bounding boxes on a shared page and split them.

  Step 4 — Design the DMC color chart extractor

  Propose an algorithm to find and parse the DMC color table from PatternGeometry's TextElement list and color
  rectangles. The output should be:

  List<DmcEntry> {
      String symbol;       // the stitch symbol (e.g. "X", "●", "▲")
      int    dmcNumber;    // e.g. 321
      String colorName;    // e.g. "Red"
      int    rgbHex;       // e.g. 0xFF0000
  }

  Step 5 — Propose the output data model

  Design a ParsedPattern data class (Java) that captures everything the iOS app needs: project type, grid cells, color
  legend, dimensions, and metadata. The iOS app ultimately wants to show a zoomable grid where each cell can be tapped to
  mark it as stitched — so think about what granularity and indexing the model needs.
  
  Step 6 — Identify the riskiest parts and open questions

  List the 3–5 hardest problems in this pipeline that are likely to cause failures on real-world PDFs, and for each one
  suggest a fallback or graceful-degradation strategy.

  Constraints and preferences

  - Language: Java 8+, Apache PDFBox 2.0.31 (already in the build)
  - No new heavy dependencies unless absolutely necessary (e.g. a small image-processing library for the raster case is
  fine)
  - Don't rewrite what works — the CTM tracking, color parsing, and content-stream loop in the existing classes are
  solid; build on them
  - The multi-page tiled case is the most common and most important — prioritize getting that right over the
  image-embedded case
  - Code over pseudocode where possible; I can adapt Java directly

---

# SESSION STATUS — 2026-06-11: Steps 1–6 COMPLETE (design + working prototype)

The full design lives in **DESIGN.md** (inspection findings, classifier, extractors, DMC legend parsing, the
`ParsedPattern` model, risk list). The prototype is implemented and validated against the whole `resources/`
corpus (66 files, zero crashes; ~30 assemble exactly, the rest degrade with warnings + lowered confidence).

## User decisions honored (do not re-ask)

1. Scope: design doc + working prototype, validated against `resources/`.
2. Stitch types: schema models crosses/backstitch/fractionals/knots; v1 extracts crosses + backstitch.
3. Symbol identity: Unicode, else stable `g:<font>/<code>` ID. No bitmaps in output.
4. Serialization: Gson (added to build.gradle). Plain-field model, no awt types.

## What was built (new classes in `com.patternparser`)

- `PdfInspector`, `RenderPages` — Step 1 diagnostics.
- `LineGridDetector` (lattice-walk grid finder, page-clipped), `GlyphExtractor` (font/char-code/color aware),
  `ImageCollector`, `RasterAnalysis`, `PageProfiler`, `PatternTypeClassifier`, `ClassifyCorpus` — Step 2.
- `PageTransform` (rotation-calibrated display↔page mapping), `CellContentExtractor` (symbols/fills/backstitch/
  stroke-drawn symbols), `TiledAssembler` (edge-label voting in BOTH directions per axis — generators number rows
  bottom-up and columns right-to-left!), `RasterGridExtractor` — Step 3.
- `DmcLegendExtractor` (swatch-anchored, display-space row bands) — Step 4.
- `ParsedPattern` (+`ParseResult`), `PatternPipeline` (end-to-end → `<name>.pattern.json`) — Step 5.
- Fixed in existing code: `DrawingOperatorParser` `re` rects now CTM-transform all corners (the suspected
  width/height bug was real — Gilmore draws 19×19 rects under a 0.131 scale).

Run: `gradle jar` then `java -cp build/libs/pdf-pattern-parser.jar com.patternparser.PatternPipeline <pdf>`.
Debug flags: `-Dgrid.debug`, `-Dassembler.debug`, `-Dlegend.debug`.

## Known gaps (= DESIGN.md Step 6 risk list)

CountryMagicStitch-family tile placement (labels defeat voting → conf 0.6 + warning); filled-vector-outline
symbols read as empty cells (N-067, HYGGE, 854.Floral); raster symbol identity (occupancy only); legend text
parsing fails on ~⅓ of files (palette synthesized from fills instead); `.pattern.json` outputs sit next to the
PDFs in `resources/` (not committed).
