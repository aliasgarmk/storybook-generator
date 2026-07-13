# Low-Level Design — Storybook Generator

Companion to `docs/HLD.md`. This document goes class-by-class: exact
responsibilities, method signatures worth knowing, the ComfyUI node graphs
each client builds, and the non-obvious algorithms. Package root:
`com.storybook`.

---

## 1. Data model (`com.storybook.model`)

### `Story`
```java
class Story {
    int number; String title; String theme;
    String bookTitle; String coverPrompt;      // parsed from the new markdown fields
    List<Page> pages;

    String slug();          // "01_Pippa_and_the_Last_Acorn" - folder name, zero-padded
    String bookBaseName();  // "Pippa and the Last Acorn" - PDF filename base, spaces/punctuation preserved
}
```
`slug()` and `bookBaseName()` serve different purposes: `slug()` is
filesystem-folder-safe and sortable (`output/<slug>/`), `bookBaseName()` is
the human-readable, shareable PDF filename (falls back to `title`, then to
`slug()`, if `bookTitle` is blank).

### `Page`
Immutable: `number`, `text` (story prose for this page), `imagePrompt` (the
`*Image prompt: ...*` line, empty string if absent).

---

## 2. Markdown parsing (`StoryParser`)

Line-oriented state machine over `Files.readAllLines`. Recognizes, per line
(trimmed):

| Pattern | Regex | Effect |
|---|---|---|
| Story header | `^##\s*Story\s+(\d+):\s*(.+)$` | Flushes any in-progress page, starts a new `Story` |
| Theme | `^\*\*Theme:\s*(.+?)\*\*$` | Sets `theme` — only while `pages` is still empty |
| Book title | `^\*\*Book Title:\s*(.+?)\*\*$` | Sets `bookTitle` — only while `pages` is still empty |
| Cover prompt | `^\*Cover prompt:\s*(.+?)\*?$` | Sets `coverPrompt` (trailing `*` stripped) — only while `pages` is still empty |
| Page header | `^\*\*Page\s+(\d+)\*\*$` | Flushes previous page, starts a new page number |
| Image prompt | `^\*Image prompt:\s*(.+?)\*?$` | Sets the pending page's image prompt (trailing `*` stripped) |
| Anything else non-blank, non-`---` | — | Appended (space-joined) to the pending page's story text |

The "only while `pages` is still empty" guard on `Theme`/`Book Title`/`Cover
prompt` is what stops a story-body line that happens to start with `**` from
being misparsed as metadata after page content has started.

`flushPage(story, pageNumber, text, imagePrompt)` is a no-op if there's no
current story/page number, or if both text and image prompt are empty
(guards against spurious flushes between header lines).

Expected file shape:
```
## Story 1: Pippa and the Last Acorn
**Theme: Sharing**
**Book Title: Pippa and the Last Acorn**
*Cover prompt: A small, round-cheeked cartoon squirrel...*

**Page 1**
<story prose for page 1, one or more lines>

*Image prompt: A small, round-cheeked cartoon squirrel...*

**Page 2**
...
```

---

## 3. Orchestration (`Main`)

### CLI (`Main.Args`)
`--input <path>` (default `../storybook_kitchen_10_stories.md`), `--output
<dir>` (default `output`), `--story <n>`, `--page <n>` (requires
`--story`), `--force`, `--dry-run`.

### Per-story loop (simplified)
```
for story in stories (filtered by --story):
    storyDir      = output/<story.slug()>
    coverFile     = storyDir/front_cover.png
    coverNeedsWork = force || !coverFile.exists()
    pagesInScope   = story.pages filtered by --page
    anyPageNeedsWork = any(force || !pageFile(p).exists() for p in pagesInScope)

    if !anyPageNeedsWork && !coverNeedsWork:
        log "already exists, skipping" for each page; continue   # fully cached, skip story entirely

    firstPage        = story.pages[0]                # always a solo main-character portrait
    characterAnchor  = firstPage.imagePrompt          # reused verbatim as a text anchor everywhere
    mainCharacterType = the one animal type in characterAnchor, if exactly one
    storyContext     = new StoryContext(story.number, storyDir, force)

    (referenceImage, referenceFilename) = obtainCharacterReference(...)  # generates or loads cache, uploads to ComfyUI
       # on failure: log, count all pagesInScope as failed, continue to next story

    if coverNeedsWork:
        if story.coverPrompt is blank: log "no Cover prompt", skip
        else:
            fullPrompt = characterAnchor + ". " + coverPrompt + styleSuffix
            coverIllustration = ipAdapterClient.generateIllustration(referenceFilename, fullPrompt)
            composedCover = coverComposer.compose(coverIllustration, bookTitle, coverAuthorName)
            coverComposer.save(composedCover, coverFile)
            # on failure: log, failed++ (does not abort the story)

    for page in pagesInScope:
        if !force && pageFile(page).exists(): log "already exists"; skipped++; continue
        illustration =
            page.number == 1                              -> referenceImage (reuse, no new call)
            classifier.isSoloCharacterPage(page.prompt)    -> ipAdapterClient.generateIllustration(ref, anchor+". "+prompt+styleSuffix)
            classifier.distinctCharacters(page.prompt).isEmpty() -> same IPAdapter solo path (no animal word matched -> fall back rather than produce an empty scene)
            else                                           -> sceneGenerator.generate(prompt, characterTypes, mainCharacterType, referenceFilename, characterAnchor, storyContext)
        halves = TextSplitter.split(page.text)
        finalPage = PageComposer.compose(illustration, halves.top, halves.bottom)
        PageComposer.save(finalPage, pageFile(page))
        # on failure: log, failed++ (does not abort the story)

# after ALL stories in scope are processed:
for story in stories (filtered by --story):
    pdfFile = output/<story.bookBaseName()>.pdf
    exporter.exportBook(story, storyDir, pdfFile)   # no-op / returns false if nothing to export yet
```

Two points worth remembering if you touch this method:
- The **retrofit fix**: the early-exit guard checks *both*
  `anyPageNeedsWork` and `coverNeedsWork` — a story with all 10 pages
  already generated but no cover yet must still fall through to cover
  generation. This was a real bug (fixed): the guard originally checked
  only `anyPageNeedsWork`, so already-complete stories silently never got a
  cover when the feature was added.
- Cover generation and page generation both increment `failed` on exception
  but never abort the whole story — a broken cover shouldn't prevent pages
  from generating and vice versa.

### `obtainCharacterReference`
```java
private static BufferedImage obtainCharacterReference(Page firstPage, Path storyDir, boolean force, ComfyUiImageClient plainClient, AppConfig config)
```
Disk-caches `storyDir/character_reference.png`. If present and not `force`,
loads and returns it (skipping generation entirely). Otherwise generates via
`plainClient.generateIllustration(firstPage.imagePrompt + config.styleSuffix)`
(plain SDXL, no reference — this image *becomes* the reference), writes it
to disk, and returns it. The caller is responsible for uploading it to
ComfyUI via `IPAdapterCharacterClient.uploadReference(...)` to get the
filename IPAdapter needs.

---

## 4. Character-type detection (`CharacterClassifier`)

Pure text heuristic — image prompts never use character names ("a small
squirrel", never "Pippa"), so detection is a fixed vocabulary of ~34 animal
words matched with a `\b<word>s?\b` regex per word (handles simple
pluralization only).

- `distinctCharacters(prompt) -> Set<String>`: every matched word, insertion
  order preserved (`LinkedHashSet`).
- `isSoloCharacterPage(prompt) -> boolean`: true iff exactly one distinct
  word matched. **Zero matches is *not* solo** — a page like "a gathering of
  woodland animals" has no matchable word and is deliberately treated as
  needing the multi-character path's fallback (see `Main`'s empty-set
  branch), not defaulted to IPAdapter with no character-specific text.

Known limitation (by design, documented, not a bug): this counts distinct
*species words*, not individuals — three rabbits on one page is still
"solo" and routed to IPAdapter. The character-anchor-text mechanism (§6 of
the HLD) is what keeps that specific case visually consistent anyway.

---

## 5. ComfyUI integration (`com.storybook.comfyui`)

### `ComfyUiHttp` (package-private plumbing, shared by both clients)
- `newNode(classType) -> ObjectNode` / `ref(nodeId, outputIndex) -> ArrayNode`:
  tiny builders for ComfyUI's API-format JSON (`{"<node id>": {"class_type":
  ..., "inputs": {...}}}`, with input references as `[nodeId, outputIndex]`
  tuples).
- `submitAndFetch(workflow, saveImageNodeId) -> BufferedImage`: POSTs to
  `/prompt`, polls `/history/{prompt_id}` every 1s (up to 180 attempts = 3
  min) until the required node's `outputs` contains images, then fetches the
  image bytes via `/view`.
- `submitAndFetchWithMask(workflow, saveImageNodeId, maskSaveNodeId) ->
  ImageWithMask`: same, but waits for and fetches two output images (the
  color image and a mask-as-image).
- `record ImageWithMask(BufferedImage image, BufferedImage mask)`.
- `appendCutoutNodes(workflow, imageRef, bgRemovalModelFile, erodePx) ->
  String`: appends `LoadBackgroundRemovalModel -> RemoveBackground ->
  GrowMask(expand = -erodePx) -> MaskToImage -> SaveImage` at fixed node ids
  `90`-`94` (chosen high to avoid colliding with a caller's own low ids),
  returns `"94"` as the mask's `SaveImage` node id to pass to
  `submitAndFetchWithMask`. `GrowMask`'s negative `expand` is what shrinks
  (erodes) the mask a few px to trim edge-fringe halos.
- `uploadImage(image, filename) -> String`: hand-rolled
  `multipart/form-data` POST to `/upload/image` (`type=input`,
  `overwrite=true`), returns the server-assigned filename to reference from
  a `LoadImage` node.

### `ComfyUiImageClient` — plain SDXL, no reference conditioning
Builds a minimal `CheckpointLoaderSimple -> EmptyLatentImage +
CLIPTextEncode(+/-) -> KSampler -> VAEDecode -> SaveImage` graph (node ids
`3`-`9`). Three entry points, differing only in prompt/negative-prompt
construction:
- `generateIllustration(prompt[, width, height])` — used for the main
  character's reference image and (as the "no reference" fallback) for
  secondary characters' first appearance.
- `generateBackgroundOnly(prompt, width, height)` — negative prompt gets
  `config.backgroundOnlyNegativePrompt` appended; caller is responsible for
  appending `config.backgroundOnlySuffix` to the positive prompt.
- `generateIsolatedCharacter(prompt, width, height) -> ImageWithMask` —
  negative prompt gets `config.isolationNegativePrompt` appended; also calls
  `appendCutoutNodes` so the result includes a cutout mask. Caller appends
  `config.isolationSuffix` to the positive prompt.

### `IPAdapterCharacterClient` — reference-conditioned generation
Builds `CheckpointLoaderSimple + LoadImage(reference) + IPAdapterModelLoader
+ CLIPVisionLoader -> IPAdapterAdvanced -> CLIPTextEncode(+/-) ->
EmptyLatentImage -> KSampler -> VAEDecode -> SaveImage` (node ids `1`-`11`).
`IPAdapterAdvanced` is parameterized per call site:

| Entry point | weight | start_at | end_at | Use |
|---|---|---|---|---|
| `generateIllustration` | `ipAdapterWeight` (0.35) | `ipAdapterStartAt` (0.1) | `ipAdapterEndAt` (0.5) | Full-scene solo pages — low weight / short window so the prompt's scene/pose still drives the composition, identity rides along |
| `generateIsolatedCharacter` | `ipAdapterIsolatedWeight` (0.85) | `ipAdapterIsolatedStartAt` (0.0) | `ipAdapterIsolatedEndAt` (0.9) | Isolated-character shots (multi-character scene compositing) — no complex scene to protect, so identity can be pushed much harder |

Both weight pairs were tuned empirically (see HLD §6 / project memory) — do
not "simplify" them to a single shared weight without re-testing; the two
use cases have opposite requirements (scene fidelity vs. identity fidelity).

`uploadReference(image, suggestedFilename)` delegates to
`ComfyUiHttp.uploadImage` — call once per reference, reuse the returned
filename across every subsequent generation for that character.

---

## 6. Prompt decomposition (`PromptDecomposer`, Ollama)

`decompose(pageImagePrompt, characterTypes) -> Decomposition(background,
Map<type, description>)`.

Sends a single `/api/generate` request (`format: "json"`, `stream: false`,
`options.num_predict: 700` — the cap exists because Ollama's default
generation length can truncate the JSON mid-string on pages with several
characters, which previously surfaced as a Jackson parse error) with an
instruction asking for:
```json
{
  "background": "setting only, no animals/characters mentioned",
  "characters": { "<type>": "standalone visual description, no other animals mentioned", ... }
}
```
Retries up to `MAX_RETRIES = 2` additional times on any `IOException`
(malformed JSON, incomplete response, HTTP error) — a fresh request usually
succeeds since Ollama's output length varies run to run. Throws the last
error if all attempts fail.

---

## 7. Multi-character scene generation (`MultiCharacterSceneGenerator`)

```java
BufferedImage generate(pageImagePrompt, characterTypes, mainCharacterType, mainReferenceFilename, mainCharacterAnchor, storyContext)
```

1. **Decompose** the page prompt via `PromptDecomposer`.
2. **Generate the background** — plain SDXL,
   `decomposition.background() + backgroundOnlySuffix`.
3. **Order characters**, main character first (`orderWithMainCharacterFirst`
   — pulls it to index 0 if present, otherwise leaves discovery order).
4. **For each character type**, in order:
   - Resolve its reference: the main character always uses
     `mainReferenceFilename`; a secondary character uses
     `resolveSecondaryReference(type, storyContext)`, which checks (a) the
     in-memory `StoryContext` cache, then (b) disk
     (`storyDir/character_reference_<type>.png`, uploading it if found and
     not `force`), returning `null` if neither has it yet (first
     appearance in this story).
   - Build the prompt: `"A " + type + ". " + [mainCharacterAnchor + ". " if
     main character] + description + isolationSuffix`. The literal species
     word up front exists because Ollama's phrasing alone wasn't always
     enough to stop SDXL confusing visually-similar species (an otter once
     rendered as a second fox).
   - `generateIsolatedCharacterWithRetry(type, prompt, referenceOrNull)`:
     calls `ipAdapterClient.generateIsolatedCharacter` if a reference
     exists, else `plainClient.generateIsolatedCharacter`; if the resulting
     mask covers more than `maxPlausibleCutoutCoverage` (85%) of the canvas
     (background removal likely grabbed a whole backdrop panel instead of
     just the character — a known BiRefNet failure mode), retries with a
     fresh seed up to `cutoutMaxRetries` (2) times.
   - **`cropToContent(result)`** *(bug fix, see below)* — crops the returned
     image+mask pair to the bounding box of mask pixels above
     `maskLowThreshold`, plus a ~1% padding margin.
   - If this was a secondary character's first appearance
     (`referenceToUse == null`), cache the cropped cutout:
     `cacheNewSecondaryReference` writes it to
     `storyDir/character_reference_<type>.png` *and* uploads it, storing the
     filename in `StoryContext` for reuse on later pages/characters of the
     same type.
5. **Composite**: `buildPlacements(cutouts)` computes where each (now
   content-cropped) cutout goes, then `CharacterCompositor.composite(...)`
   draws them onto the background.

### `buildPlacements` — the overlap bug and its fix

```java
targetHeight = canvasHeight * CHARACTER_HEIGHT_FRACTION (0.55)   // same for every character
targetWidth  = targetHeight * (cutout.width / cutout.height)      // aspect-preserving
slotCenterX  = canvasWidth * (i + 0.5) / n                        // n equal horizontal slots
x = slotCenterX - targetWidth / 2
y = groundLineY - targetHeight                                    // groundLineY = canvasHeight * 0.85
```

**Bug (fixed)**: before `cropToContent` existed, `cutout.image()` was
always the *full* `genWidth x genHeight` (832x1216) generation canvas
regardless of how much of it the character's silhouette actually occupied —
its aspect ratio is essentially constant (~0.68) no matter the species or
pose. That made `targetWidth` a near-constant ~458px for every character,
while an `n`-way split of an 832px canvas gives each character only
`832/n` px of slot — e.g. 277px for `n=3`. Every multi-character page was
therefore placing characters ~65% wider than their slot, guaranteeing heavy
overlap. Since `CharacterCompositor.composite` draws placements in list
order, each blending its own mask as alpha *over* whatever's already on the
canvas, a later character's semi-transparent mask edges (or any imperfect
background-removal fringe) would alpha-blend directly on top of an
already-drawn earlier character — visible as a translucent "ghost"
double-exposure artifact.

`cropToContent` fixes this at the source: by cropping each cutout to its
actual content bounding box immediately after generation, `targetWidth` in
`buildPlacements` now reflects the character's real footprint, not the
mostly-empty canvas around it, so slot overlap only happens for genuinely
wide poses (arms outstretched, etc.) rather than every single character on
every multi-character page.

### `isMaskCoverageExcessive(mask) -> boolean`
Full pixel scan counting pixels with `gray > maskLowThreshold`; flags if the
foreground fraction exceeds `maxPlausibleCutoutCoverage`. Same threshold
convention as the compositor's own alpha cutoff (see §8) — kept consistent
deliberately.

---

## 8. Compositing (`com.storybook.compose`)

### `CharacterCompositor`
```java
record Placement(BufferedImage image, BufferedImage mask, int targetWidth, int targetHeight, int x, int y)
BufferedImage composite(BufferedImage background, List<Placement> placements)
```
Draws the background onto a fresh `TYPE_INT_RGB` canvas, then for each
placement (in order — order matters, see §7): scales image+mask to
`targetWidth x targetHeight` (bicubic), then `blendOnto` alpha-blends
pixel-by-pixel using **contrast-stretched** mask values as alpha:
```
alpha(gray) = 0                                              if gray <= maskLowThreshold
            = 1                                              if gray >= maskHighThreshold
            = (gray - maskLowThreshold) / (maskHighThreshold - maskLowThreshold)   otherwise (linear ramp)
```
This exists (vs. using the raw 0-255 mask as alpha directly) to drop
low-confidence background remnants (a faint vignette/secondary-color blob
BiRefNet sometimes half-classifies as foreground) while keeping a smooth
anti-aliased edge on the genuine character silhouette. `maskLowThreshold`
(110) / `maskHighThreshold` (170) are the tuned defaults.

### `PageComposer`
```java
BufferedImage compose(BufferedImage illustration, String topText, String bottomText)
void save(BufferedImage composed, Path outFile)   // delegates to PngIo.writePngWithDpi
```
`compose()`: draws the illustration via `drawCoverFit` (scale by
`Math.max(targetW/srcW, targetH/srcH)`, i.e. **cover-and-center-crop** —
fills the canvas completely, cropping any overflow, since interior pages
have no obligation to show the entire generated image), then paints opaque
top/bottom bands (`bandColorHex`, heights = `topBandFraction`/
`bottomBandFraction` of canvas height) and calls `drawFittedText` twice.

`drawFittedText`: tries font sizes from `maxFontSizePx` down to
`minFontSizePx` (step -2), wrapping via `TextLayout.wrapText` at each size,
stopping at the first size whose wrapped block height fits the band (or
falling back to `minFontSizePx` if none fit); centers the resulting lines
both horizontally and vertically within the band.

### `CoverComposer`
```java
BufferedImage compose(BufferedImage illustration, String bookTitle, String authorName)
void save(BufferedImage composed, Path outFile)   // delegates to PngIo.writePngWithDpi
```
Key difference from `PageComposer`: uses `drawContainFit` (scale by
`Math.min(...)`, centered, **never crops**) — a cover must show the entire
illustration. Title (`drawShadowedFittedText`, top ~5%-23% of height, up to
2 lines, auto-shrink loop like `PageComposer`) and author (single line,
fixed size) are drawn with a **drop-shadow technique**
(`drawShadowedLine`): the same text is drawn twice, first offset by
`coverShadowOffsetPx` in a semi-transparent dark color
(`coverShadowColorHex` + `coverShadowAlpha`), then again at the true
position in solid `coverTitleColorHex` (white) — this keeps text legible
directly over busy artwork without an opaque band.

### `PngIo` / `TextLayout`
Extracted, context-free utilities shared by both composers:
- `PngIo.writePngWithDpi(image, outFile, dpi)`: writes a PNG with
  `HorizontalPixelSize`/`VerticalPixelSize` embedded under the
  `javax_imageio_1.0` metadata tree (`dpi / 25.4` dots/mm) — this is what
  makes KDP recognize the file as true 300 DPI instead of assuming 72.
  Creates parent directories if needed.
- `TextLayout.wrapText(text, fontMetrics, maxWidth)`: greedy word-wrap,
  returns `List<String>` of lines that each fit `maxWidth` per
  `fontMetrics.stringWidth`.

### `TextSplitter`
```java
record Halves(String top, String bottom)
Halves split(String text)
```
Splits on sentence boundaries (`(?<=[.!?])\s+`), greedily accumulating
sentences into `top` until adding the next would push its word count past
half of the total, then puts the remainder in `bottom`. Falls back to a
raw word-count midpoint split (`splitSingleSentenceByWords`) if the text is
a single sentence, or if one sentence alone dominates so much that a
sentence-boundary split would leave `bottom` empty.

---

## 9. Export (`PdfBookExporter`)

```java
PdfBookExporter(AppConfig config)   // precomputes pageWidthPt/pageHeightPt = pageWidthPx/pageHeightPx * 72 / dpi
boolean exportBook(Story story, Path storyDir, Path targetPdfFile) throws IOException
```
Returns `false` (writes nothing) if neither `front_cover.png` nor any
`page_NN.png` exist yet for the story. Otherwise builds a fresh `PDDocument`
via PDFBox: `addImagePage` creates one `PDPage` sized to exactly
`pageWidthPt x pageHeightPt` (432 x 648 for the standard 1800x2700px/300DPI
canvas) per image, embeds the source PNG unmodified via
`PDImageXObject.createFromFile`, and draws it at `(0, 0)` filling the
entire page — no scaling math needed since every source PNG is already
pixel-exact to the target canvas. Cover is added first (if present), then
every interior page image that exists, **in page-number order** (via
`story.pages` iteration, not directory listing).

---

## 10. Configuration reference (`AppConfig`)

Every tunable lives here as a public field, most overridable via
`STORYBOOK_*` environment variables (see `envOr`). Grouped sections, in file
order: ComfyUI connection/checkpoint/sampler, IPAdapter weights (solo vs.
isolated — see §5 table), multi-character compositing (Ollama, background
removal, mask thresholds, cutout retry/coverage), page geometry (KDP
constants), text styling, front-cover styling, global style-guardrail
suffix, I/O (`outputDir`). Full field-by-field descriptions with defaults
are kept in `README.md`'s "Environment variables" table rather than
duplicated here — that table is the source of truth for defaults; this
document is the source of truth for *why* the non-obvious ones (IPAdapter
weight pairs, mask thresholds, `isolationSuffix` wording) are shaped the way
they are.
