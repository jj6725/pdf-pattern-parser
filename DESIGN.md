# Cross-Stitch PDF Parser — Design Document

Working design for the parser pipeline: project-type classification, per-type grid
extraction, DMC legend extraction, and the `ParsedPattern` output model.
Grounded in content-stream inspection of the sample corpus in `resources/`
(tooling: `PdfInspector`, `RenderPages`).

Scope decisions (agreed 2026-06-10):

- Design doc **and** working prototype, validated against `resources/`.
- `ParsedPattern` models all stitch types; v1 extraction = full crosses + backstitch.
- Symbol identity = Unicode when the font maps cleanly, else stable ID `g:<font>/<code>`.
- Gson for JSON serialization; no `java.awt` types in the model.

---

## Step 1 — Inspection findings

### resources/HP-US-standard-unnamed.pdf — the MULTI_PAGE_TILED exemplar

12 pages, A4 portrait (595.3 × 841.9 pt), generator TCPDF.

| Pages | Content |
|-------|---------|
| 1 | Cover: PNG preview (510×756 px) + logo JPG + title text |
| 2–10 | 9 chart pages, header "page N of 9" |
| 11 | DMC legend, 50 colors, two-column table |
| 12 | Page map ("789 / 456 / 123") + TCPDF footer |

Chart page anatomy:

- **Grid:** stroked 2-point `m`/`l` lines (one path per line), cell pitch exactly
  **7.10 pt**. Full page = 76 vertical × 91 horizontal grid lines → 75 × 90 cells.
  Right-column pages have 21 vlines (20 cols); bottom-band pages 73 hlines (72 rows).
  Assembled: 3×3 page layout, **170 × 252 stitches** total.
- **Symbols:** one text glyph per occupied cell, font `Font_generated_by_IcoMoon` @7 pt
  (~6,750 glyphs/page). ToUnicode maps to printable ASCII — same chars appear in the
  legend, so symbol↔color join works through text.
- **Edge labels (high value):** absolute stitch coordinates printed every 10 cells along
  the edges: page 1 shows `1 11 21 … 71` (cols 1–75), page 2 `81 91 … 141`, page 3
  `151 161`. These give each page's global grid offset directly — far more robust than
  inferring arrangement from gridMinY bands + GCD.
- Decorative header/footer lines live in the same 2-pt-line population (different X span
  than the grid — the existing span filter handles them).
- No backstitch in this pattern (0 diagonal lines).

Legend page anatomy (p11): per entry — IcoMoon symbol glyph + 7.1×7.1 pt symbol box +
28.3×8.5 pt color swatch (`B` fill+stroke) + Times-Roman text `<number> <name>`
("1150 Dusty Rose Ultra Very Dark"). Two table columns per page; header row
"Color Number Colorcode".

Page map page (p12): nine 34×51 pt rects labeled 1–9 bottom-up ("789/456/123" top to
bottom) — confirms 3-column tiling; readable as a cross-check.

### resources/GilmoreGirlsHoop_PDFforScreen.pdf — the SINGLE_PAGE exemplar

4 pages, US Letter, **all pages rotation=90** (landscape). Generator: StitchArea.

- **Page 1** cover: PNG preview + metadata text **"Palette: DMC. Colors: 14. Stitches:
  179w X 180h"** — stitch dimensions in plain text.
- **Page 2** = entire 179×180 chart on one page, cell pitch **~2.59 pt** (screen format,
  meant for zooming):
  - per stitched cell: filled rect (19×19 raw) + outlined rect (20×20 raw) + symbol
    glyph (`CrossStitch3` @2 pt) — 11,484 of each ≈ 36% cell coverage; unstitched
    cells are empty.
  - grid drawn as separate 2-pt lines (2.50 pt gap mode).
  - **backstitch: 1,590 diagonal 2-point lines** plus polylines/curves.
- **Page 3**: project-info text + cross-stitch legend: 14 `CrossStitch3` @8 pt symbols,
  swatch rects, Tahoma labels (`DMC 310 Black`).
- **Page 4**: backstitch legend ("Floss Used for Back Stitches:" — strands/type/number/
  color rows, no symbols).

**Confirmed bug with real impact:** `DrawingOperatorParser` CTM-transforms only the rect
*origin*; width/height are stored raw. On this file a ~0.131-scale `cm` is active when
cell rects are drawn, so rects are recorded as 19×19 pt when their true placed size is
~2.5 pt. Any rect-based grid logic must fix this first (transform the opposite corner
through the CTM and take deltas).

**Rotation anomaly:** PDFTextStripper normalizes text coordinates for page rotation, but
the geometry parsers work in unrotated user space — text and vectors are in *different
frames* on rotated pages. Geometry must be rotation-normalized before correlating.

### resources/MinimasterpiecesJanuaryEtsy.pdf — the MULTI_MINI exemplar (raster!)

146 pages, US Letter. A "book" of ~28 mini patterns (famous artworks).

- **Zero text glyphs in the whole document** — every visible word is filled vector
  outlines (no `Tj`), so text extraction yields nothing. No `re` rects and no stroke
  operators anywhere either.
- Structure: pages 1–8 front matter (cover, ToC listing patterns at odd pages 9, 11, …,
  instructions); then **each pattern = page pair**: odd page = framed mockup preview,
  even page = chart.
- **Chart pages are rasterized**: the full chart incl. its legend is embedded as 3–4
  full-width JPEG strips (993 px wide, ~1.95 px/pt) stacked contiguously. Grid ≈ 46×52
  cells, ~9 pt cell pitch on page (~17 px in raster). DMC legend = table inside the
  raster at the bottom (symbol + "DMC" + number columns).
- Implication: this "multi-mini" is **raster multi-mini** — handled as image-embedded
  with page-pair segmentation and strip reassembly, not vector splitting.

### resources/VariegatedSnowflakePattern.pdf — the IMAGE_EMBEDDED exemplar

6 pages, A4. Personal-designer PDF (FuzzyFox).

- Pages 1–4: cover + real-text instruction pages (no geometry).
- **Page 5 = main chart as one JPG** (1285×1384 px placed at 420.9×453.5 pt → ~21 px
  per cell). B/W symbol chart, single color, coordinate labels every 10 cells inside
  the raster. Page text states: **"Grid Size: 65H x 60W / Design Area: 62 x 55
  stitches / Colours Required: 1 DMC skein … I used 4511"**.
- Page 6 = second chart variant (rounder version, 66×55) as another JPG.
- No DMC table (single-color, free text only). Backstitch + 36 French knots exist but
  only inside the raster.
- Anomalies: two chart variants in one file (must not be misread as two patterns to
  stitch together); "Grid Size" (65×60, incl. margin cells) disagrees with "Design
  Area" (62×55).

### Cross-cutting observations

1. **Symbols are text glyphs in custom fonts** (`IcoMoon`, `CrossStitch3`) on vector
   charts. Extraction must keep font name + char code (for stable fallback IDs), not
   just the Unicode string.
2. **Printed coordinates are the best assembly signal.** Edge labels every 10 cells
   (HP, Snowflake-raster), "Stitches: 179w X 180h" (Gilmore), "Design Area: 62 x 55"
   (Snowflake). Generator-stable, and they give *global* grid positions per page.
3. **Three grid-drawing styles in just four files:** stroked 2-pt lines (HP); lines +
   per-cell fill/outline rects + glyphs (Gilmore); raster strips (Mini, Snowflake).
   The classifier cannot key on a single primitive.
4. The rect width/height CTM bug is real and must be fixed (see Gilmore).
5. Page rotation must be normalized before text↔geometry correlation.
6. Generator families (TCPDF/WinStitch, StitchArea, book-export, hand-made) explain
   most structural variance; the corpus likely clusters into a handful of families.

---

## Step 2 — Project-type classifier

Implemented in `PatternTypeClassifier` (+ `PageProfiler`, `LineGridDetector`,
`RasterAnalysis`). Validated over the full 66-file corpus: zero crashes, every
file lands on a sensible type (`ClassifyCorpus` is the harness).

### Per-page signals

`PageProfiler` builds one profile per page:

- **Vector grid** (`LineGridDetector`): axis-aligned segments harvested from
  2-pt lines, polyline runs, thin filled rects, and stroked cell outlines;
  *clipped to the page box* (several generators draw the whole multi-page
  lattice on every page and rely on clipping); positions clustered, then a
  **lattice walk** from a modal-gap anchor outward, tolerant of off-lattice
  noise (backstitch, decorations) and isolated missing lines. A grid validates
  with ≥300 cells, ≥6% page area, near-square cells, both axes crossing.
- **Raster chart** (`RasterAnalysis`, only when no vector grid and image
  coverage ≥18%): per-column/row dark-pixel profiles → dark line bands →
  same lattice fit in pixel space. Two luma thresholds (150, 208) catch black
  and light-gray gridlines; huge images get a native-resolution center-crop
  pass because subsampling destroys 1–3 px gridlines. Book-style chart pages
  rasterized as equal-width JPEG strips are mosaicked first.
- **Text probes** on a reading-order flat string: declared dims
  ("179w x 180h", "133x133 stitches", "design area: 62 x 55"), "page N of M",
  DMC keywords.
- **Legend-ish**: a uniform-size colored-rect group (≥8, ≥4 colors) outside
  the grid plus thread keywords.

### Decision order (and why)

1. **Vector beats raster** — cover pages routinely embed large raster
   *previews* of the very same pattern; if any page has a validated vector
   grid, raster pages are previews/mockups by default.
2. **MULTI_MINI (vector)**: some page has ≥2 disjoint validated grids.
3. **SINGLE_PAGE**: one vector chart page — or several pages with *identical*
   grid dims matching the declared pattern size (color + symbols-only
   **renditions** of one chart, e.g. GlacierNationalPark).
4. **MULTI_PAGE_TILED**: ≥2 vector chart pages otherwise.
5. Raster fallback: chart-like raster pages grouped into *designs* by column
   count (row fits are less stable). ≥3 designs or ≥8 raster pages →
   **MULTI_MINI** (pattern book); 1–2 designs → **IMAGE_EMBEDDED** (variants/
   renditions, e.g. Snowflake's two shapes, happylife's color+symbol pairs);
   none → **UNKNOWN**.

This replaces the old `rects > paths*3` legend heuristic entirely: legend
pages simply never produce a validated stitch lattice (the swatch table fails
the cell-count/area/aspect tests), so they can't be misclassified as charts,
and chart pages with many cell-fill rects can't be dropped as legends.

## Step 3 — Grid extractors

### Vector charts (tiled + single page) — `CellContentExtractor` + `TiledAssembler`

Per page, on the detected lattice (rows re-indexed top-down):

- **Symbols**: glyphs ≤1.8×cell whose center falls in a cell, via the
  calibrated display→page transform (`PageTransform`; rotated pages pick the
  axis mapping that lands the most glyphs inside the grid). Identity =
  `Glyph.symbolId()` (Unicode, else `g:<font>/<code>`).
- **Fills**: cell-sized filled rects (CTM-corrected — see the `re` fix in
  `DrawingOperatorParser`), white = empty.
- **Backstitch**: stroked segments inside the grid that are not lattice lines
  (diagonals; short or off-lattice axis-aligned runs), in fractional stitch
  units. When a page strokes every cell border individually, on-lattice
  fragments are suppressed wholesale (count threshold).
- **Stroke-drawn symbols**: when a chart has almost no glyph/fill cells but
  ≥100 sub-cell strokes (X/+/tick marks drawn as vectors — OtterLove,
  Narwhal), those strokes convert to cross stitches by midpoint cell.

**Tile placement** (`TiledAssembler`), in order of trust:

1. **Edge coordinate labels** — printed stitch numbers every 10 cells.
   Each label votes `offset = (value−1) − localIndex`; the mode wins (≥2
   agreeing + majority). Crucially, **both directions are voted per axis**:
   rows may be numbered bottom-up (WinStitch/TCPDF family — their PDF page
   order is even bottom-band-first) and columns right-to-left (Valley
   family). Direction is chosen document-wide by vote mass, mirrored offsets
   converted via the labeled total. Small negative offsets (phantom lattice
   edge lines) are tolerated and rebased. Exact even with overlapping tiles
   (854.Floral2: 4 overlapping tiles → 140×140, zero conflicts).
2. **Declared dims chaining** — wrap tiles at the declared width.
3. **Bare chaining** — single band, confidence 0.7.

Post-merge, if assembly over-spans the declared dims, low-density edge
columns/rows are trimmed (sidebar legends/ticks create phantom cells:
Gilmore 184×183 → exactly 179×180).

### IMAGE_EMBEDDED — `RasterGridExtractor`

`PDImageXObject.getImage()` (or the strip mosaic) on the raster lattice; per
cell, a 3×3 sample of the cell interior at 25–75%, brightest-quartile average
(so symbol ink doesn't poison the field color); near-white = empty; running-
centroid color quantization (RGB distance ≤42) builds the palette.
Confidence 0.6 (0.4 when the lattice came from a center-crop and bounds are
extrapolated). **Raster symbol identification is out of scope for v1** —
symbol-only B/W rasters come out as occupancy grids. The v2 path is template
clustering: cut each cell bitmap, normalize, cluster by normalized
cross-correlation, assign synthetic IDs per cluster (no OCR dependency
needed; legends inside the raster need the same trick plus digit OCR).

### MULTI_MINI

- **Raster books** (both Minimasterpieces, 146/138 pages): chart pages are
  page-paired with mockup pages; each *distinct design* (column-count
  grouping) becomes its own `ParsedPattern` via the raster extractor. Titles
  are page-indexed; the ToC text exists only as vector outlines (no text), so
  real titles would need OCR — deferred.
- **Vector multi-mini** (≥2 grids on a page): each big grid extracts
  independently with per-grid palettes.

## Step 4 — DMC legend extractor

`DmcLegendExtractor`. Anchor on **swatches, not text**: every observed layout
prints one colored rect per thread, uniform-sized within a legend. Steps:

1. Find the largest uniform-size colored fill-rect group outside the chart
   grid (≥4 rects, ≥3 distinct colors, 3–80 pt sides).
2. Work entirely in **display space** (rows are horizontal there regardless
   of page rotation — this matters: on rotated pages, "same y in page space"
   is a visual *column*). Swatch centers map through the inverse transform.
3. Per swatch row band (±0.75×swatch height): symbol = glyph in the chart's
   dominant symbol font (else any non-text-font glyph); DMC code = first
   standalone `\d{2,5}` / `B\d{3,4}` / Ecru / Blanc token, skipping strand
   counts and the literal "DMC"; color name = following alpha tokens; RGB =
   swatch fill. Dedupe by symbol.

Validated: HP 50/50 entries with names ("1150 Dusty Rose Ultra Very Dark"),
Gilmore 19 (14 cross + backstitch list), Hobbiton 62, Nikki 11–16 = full sets.
Output feeds `ParsedPattern.palette`; grid symbols resolve to palette indices,
unmatched symbols get synthesized entries (`fromLegend=false`).

Known gaps: legends where swatch and text alignment is more exotic
(Valley/854 families read 0 entries — cells still get synthesized palette
colors from fills, so rendering survives); only the best single page is used
rather than merging cross-stitch + backstitch legend pages.

## Step 5 — Output data model

`ParsedPattern` (Gson-ready, plain fields, no awt — serialized by
`PatternPipeline` to `<name>.pattern.json`, multi-pattern documents emit
`ParseResult{patterns[]}`):

- Identity: `sourceFile, title, projectType, columns, rows, cellSize(+unit)`.
- `palette[]`: `{symbol, dmcCode, dmcNumber, colorName, rgb, fromLegend}` —
  `dmcCode` is a string because real codes include "B5200"/"Ecru" (the spec's
  `int dmcNumber` is kept alongside, −1 when non-numeric).
- `cells[]`: sparse `{col,row,p}` (full crosses; ~42k entries for HP ≈ fine).
  Cell key for the iOS progress store: `row*columns+col`.
- `backstitches[]`: `{x1,y1,x2,y2,p|rgb}` in fractional stitch units,
  top-left origin (cell (0,0)'s corner = (0.0,0.0)).
- `fractionals[]`, `knots[]`: reserved (schema-stable for v2 extraction).
- `sourcePages[]`: per-tile placement + method ("edge-labels"…) — provenance
  for debugging and for re-rendering page crops.
- `metadata` + `confidence`: declared dims, warnings, conflicts; the iOS app
  should surface low-confidence imports for user review.

The zoomable/tappable UI needs: O(1) cell lookup (sparse list → dictionary on
load), palette indirection for progress-by-color, and stable cell keys —
all provided. Renditions (color + symbol versions) merge into *one* pattern.

## Step 6 — Riskiest parts, observed failures, fallbacks

Corpus scoreboard (66 files): ~30 assemble exactly (dims match declared/known
truth, confidence 1.0) including all PatternKeeper-targeted generators; the
rest degrade with explicit warnings, never crash.

1. **Tile arrangement without usable labels** (CountryMagicStitch family:
   Totoro/hp015–017/Zion at conf 0.6; Antique/Lighthouse/dinospace with no
   declared dims). Their label scheme (full-lattice clipped labels, phantom
   edges) defeats voting; chaining can't recover overlapping tiles.
   *Fallback*: declared-dims wrap + explicit dims-mismatch warning +
   confidence 0.6 so the app can ask the user. *Next lever*: per-tile
   cross-correlation of seam content (match last/first 2 columns of symbols
   between candidate neighbors) — generator-independent.
2. **Symbols drawn as vector art, not text** (N-067, 854.Floral, HYGGE,
   Flowersimpression read 0–70 cells). Stroke-symbols are handled; *filled*
   glyph outlines are not. *Fallback*: cells stay empty but grid dims are
   right; warning emitted. *Next lever*: treat small filled curve-paths with
   cell-sized bboxes as occupancy + shape-hash for identity (same template
   trick as raster symbols).
3. **Raster symbol identity** — color sampling only; B/W raster charts are
   occupancy-only (Snowflake, half the Minis). *Fallback*: low confidence +
   palette from quantization. *Next lever*: per-cell template clustering.
4. **Legend layout drift** — text-anchored parsing fails on ~⅓ of files
   (0 entries) though swatch-RGB always survives via synthesized palette.
   *Next lever*: merge multi-page legends; learn per-generator column orders
   from the header row ("Symbol Strands Type Number Color"); embed a static
   DMC table to recover names/codes from swatch RGB by nearest match.
5. **Generator fingerprint drift** — every quirk here (bottom-up rows,
   right-to-left columns, off-page lattices, strip rasterization, broken
   `getFontSizeInPt`) is one generator family's signature, and new families
   will bring new ones. *Mitigation*: every inference is voted/validated
   against redundant signals (labels ↔ declared dims ↔ lattice ↔ content
   density), disagreements lower `confidence` instead of guessing silently.

### Tooling

- `ClassifyCorpus` — classification over `resources/` (one line per file).
- `PatternPipeline <pdf>` — full parse → `.pattern.json`.
- `PdfInspector` / `RenderPages` — content-stream and visual diagnostics.
- Debug flags: `-Dgrid.debug=true`, `-Dassembler.debug=true`,
  `-Dlegend.debug=true`.
