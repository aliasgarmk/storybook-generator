# Storybook Generator

Batch-generates KDP-ready 6x9in (1800x2700px @ 300 DPI) storybook page images
from `storybook_kitchen_10_stories.md`, using a **local ComfyUI** instance —
no paid API required. Each of the 10 stories is its own standalone book, not
a shared anthology: every story gets its own front cover and its own PDF.
For each story it:

1. Generates a **character reference illustration** (plain SDXL txt2img) from
   the story's page 1 prompt, which is always a solo portrait of the main
   character. Page 1's own output reuses this image directly.
2. Generates a **front cover**: an illustration from the story's
   `Cover prompt` (via IPAdapter, conditioned on the same character
   reference), with the book title and the author byline
   (`STORYBOOK_COVER_AUTHOR`, default `"Storybook Kitchen"`) drawn directly
   over the artwork - no cropping, no opaque band - see "Front cover" below.
3. For every other page, classifies it as **solo** (exactly one recognized
   animal type mentioned - this also covers several characters of the *same*
   species, e.g. three rabbits) or **multi-character** (two or more
   *different* animal types):
   - Solo pages are generated with **IPAdapter**, conditioned on the
     character reference, so the main character looks visually consistent
     across the book (same coloring, face, style). The prompt is also
     prefixed with a **character anchor** (the story's page 1 prompt text,
     reused verbatim) - see "Character anchor text" below.
   - Multi-character pages go through **scene compositing**: the prompt is
     decomposed into a background plus one description per character (via a
     local Ollama model), each character is generated and cut out in
     isolation, and all of them are composited onto the background in Java -
     see "Multi-character scene compositing" below for why this exists and
     what it does and doesn't fix.
4. Splits the page's story text into two roughly equal halves.
5. Composites the final page in Java: illustration cover-scaled and
   center-cropped to fill the full 6x9in canvas, with an opaque cream band at
   the top (first half of text) and bottom (second half of text), font
   auto-shrunk to fit.
6. Saves a print-ready PNG (with 300 DPI metadata embedded) per page, grouped
   into per-story folders under `output/`.
7. After every run, compiles each story's cover plus whatever page images
   exist on disk for it (not just the ones just generated) into that story's
   own PDF, named after its book title, one image filling each page exactly -
   see "PDF export" below.

All generated artwork is restricted to a **soft pastel color palette**
(pastel pink/blue/lavender/peach/mint/yellow) via the prompt and negative
prompt - vibrant, saturated, and neon colors are explicitly excluded, to keep
the low-visual-stimulation, kid-friendly look consistent across the book.

Text is rendered locally with Java's `Graphics2D`, not by the image model —
AI image generators reliably garble paragraph-length text, so accuracy and
legibility come from real font rendering instead. Image prompts never
mention character names (they say "a small squirrel", not "Pippa"), so
page routing is done by matching known animal-type words, not names.

## Documentation

This README is the user-facing setup/usage/troubleshooting guide. For
architecture and implementation detail:
- [`docs/HLD.md`](docs/HLD.md) — high-level design: system context, component
  diagram, data flow, and the rationale behind the major design decisions.
- [`docs/LLD.md`](docs/LLD.md) — low-level design: class-by-class
  responsibilities, the exact ComfyUI node graphs each client builds, and the
  key algorithms (mask compositing, content-bbox cropping, text wrapping).

## Why multi-character pages don't use IPAdapter

IPAdapter's reference conditioning is a *global* image embedding — it biases
the whole generated frame toward matching the reference character. Tested
empirically against a squirrel reference: at high weight it reproduced the
reference pose almost verbatim and ignored the prompt's scene entirely; even
tuned down (weight 0.35, active only during steps 0.1-0.5) it kept the
character's identity recognizable and let the *environment* respond to the
prompt, but a second, distinct character (e.g. a mouse) still never appeared
in frame. Regional prompting (masked text/IPAdapter conditioning split
left/right in a single pass) was tried next and made it worse in a different
way - it rendered one blended chimera creature instead of two, since a single
denoising pass naturally forms one coherent subject early on. So pages with
two or more different animal types in the prompt go through the scene
compositing pipeline instead (below), which generates each character as a
genuinely separate image rather than trying to get one diffusion pass to
render two distinct subjects.

One known gap: `CharacterClassifier` counts distinct *animal-type words*, not
individuals, so a page with several characters of the *same* species (e.g.
three rabbits) is still classified "solo" and routed to IPAdapter. The
character anchor text below largely fixes this specific case.

## Character anchor text

Every page's prompt (both IPAdapter and plain SDXL) is prefixed with the
story's page 1 prompt text verbatim, e.g. `"A small, round-cheeked cartoon
squirrel with a fluffy striped tail... . <page N's own prompt> <style
suffix>"`. This is a second, purely text-based consistency mechanism,
independent of IPAdapter's image conditioning - tested empirically on story 3
(the rabbit/raccoon story) with a clear split result:

- **Same-species multi-character pages: fixed.** A page with three rabbits
  (Bramble + two friends), which previously rendered two rabbits in
  unrelated grayish colors, now renders all of them in the reference's
  tan/white coloring - a real, visible improvement.
- **Different-species multi-character pages: not fixed, just shifted.** A
  page with both the rabbit and a raccoon previously rendered only the
  raccoon (no rabbit). With the anchor text prefixed, it flipped to
  rendering only the rabbit (no raccoon). SDXL still renders one dominant
  character per image regardless of whether the bias comes from an image
  embedding (IPAdapter) or from prominent repeated text describing one
  character - the anchor text didn't get both characters to co-exist, it
  just moved which one wins.
- **Solo IPAdapter pages: no regression,** and arguably a mild improvement in
  color match, since the text now reinforces what the image conditioning is
  already doing.

Net effect: kept, since it's a clear win for same-species scenes and neutral
elsewhere. Getting two *different* characters to reliably co-appear needed a
further technique - see the next section.

## Front cover

Each story in the markdown carries two extra lines, right after its
`**Theme: ...**` line:

```
**Book Title: Pippa and the Last Acorn**
*Cover prompt: A small, round-cheeked cartoon squirrel with a fluffy striped
tail, standing proudly and waving beside a stack of acorns under a big oak
tree, warm autumn colors, flat-vector children's book illustration style,
joyful welcoming pose, soft morning light.*
```

`StoryParser` reads these into `Story.bookTitle` / `Story.coverPrompt`. The
cover illustration is generated the same way a solo IPAdapter page is: the
character anchor (page 1's prompt) is prefixed to the cover prompt and the
whole thing is conditioned on the story's character reference, so the cover
character matches the interior pages.

`CoverComposer` (`com/storybook/compose/`) then composes the final cover:
unlike interior pages (which cover-scale and center-*crop* to fill the
canvas), the cover illustration is **contain-fit** - scaled to show the
*entire* image with no cropping, since a KDP cover shouldn't cut off part of
the artwork. The book title (auto-shrunk across up to 2 lines) and the
author byline are drawn directly over the artwork using a drop-shadow
technique (a dark, semi-transparent offset copy of the text drawn first,
then the actual text on top in white) rather than an opaque band, so the
full illustration stays visible behind the text.

The cover is cached as `front_cover.png` in the story's output folder and
skipped on later runs unless `--force` is passed, the same way
`character_reference.png` is. If a story's markdown entry has no
`Cover prompt` yet, cover generation is skipped for that story with a log
message rather than failing the run.

## Multi-character scene compositing

For pages with two or more different animal types, `MultiCharacterSceneGenerator`
(`com/storybook/scene/`) does the following, per page:

1. **Decompose.** `PromptDecomposer` (`com/storybook/ollama/`) sends the
   page's image prompt plus the list of detected animal types to a local
   Ollama model (`qwen2.5:14b` by default), asking for strict JSON: a
   background description with no animals, and one standalone visual
   description per character. Example: `"A sly-looking raccoon... smiling
   widely at a small rabbit near the edge of a meadow..."` becomes
   `{"background": "A meadow near dense trees...", "characters": {"raccoon":
   "A sly-looking raccoon wearing a shiny collar, smiling widely...",
   "rabbit": "A small rabbit with a cautious expression..."}}`.
2. **Generate the background** (plain SDXL, no characters, via
   `ComfyUiImageClient.generateBackgroundOnly`).
3. **Generate each character in isolation**, on a pure solid white studio
   backdrop (`config.isolationSuffix`) rather than a normal scene backdrop -
   the standard, best-supported case for background-removal models. The
   prompt is prefixed with the literal species word (`"A raccoon. ..."`) so
   the correct animal stays unambiguous even when Ollama's phrasing alone
   isn't distinctive enough. The main character's prompt also gets the
   story's page 1 description prefixed (the same character anchor used on
   solo pages) and uses a **higher IPAdapter weight** than solo pages
   (`STORYBOOK_IPADAPTER_ISOLATED_WEIGHT`, default 0.85 vs 0.35) - there's no
   complex scene to balance prompt adherence against here, just the
   character alone, so identity can be pushed harder. The main character
   goes through `IPAdapterCharacterClient.generateIsolatedCharacter`; every
   other character goes through `ComfyUiImageClient.generateIsolatedCharacter`
   (plain, no reference - there isn't one for secondary characters).
4. **Cut out each character** via ComfyUI's built-in `RemoveBackground` node
   (a BiRefNet model), shrunk a few px with `GrowMask` to trim edge fringe,
   then converted back to a fetchable image with `MaskToImage`. If the
   resulting mask covers more than `STORYBOOK_MAX_CUTOUT_COVERAGE` (default
   85%) of the canvas, background removal likely grabbed the whole backdrop
   instead of just the character - the generation is retried with a fresh
   seed, up to `STORYBOOK_CUTOUT_MAX_RETRIES` times.
5. **Composite in Java** (`CharacterCompositor`): each cutout is scaled to a
   consistent height (55% of canvas height) preserving its own aspect ratio,
   placed in evenly-spaced horizontal slots (main character first/leftmost),
   bottom-anchored on a shared ground line, and alpha-blended onto the
   background pixel-by-pixel. The mask is **contrast-stretched** before use
   (0 below `STORYBOOK_MASK_LOW_THRESHOLD`, 255 above
   `STORYBOOK_MASK_HIGH_THRESHOLD`, linear ramp between) rather than used as
   a raw 0-255 alpha, to drop low-confidence stray regions while keeping a
   smooth edge on the real silhouette.

### The first version of this looked fine on one test page and then broke at book scale

The first version (two-tone backdrop, no retry, no species prefix, shared
IPAdapter weight, `plain SDXL` fallback for zero detected characters) was
validated on a single story 3 page and looked clean. Running it across a
full story surfaced real, frequent problems - 7 of 8 multi-character pages
sampled across 3 different stories had a visible defect:

- **Hard rectangular cutout artifacts** on most pages - `RemoveBackground`
  sometimes included a whole backdrop panel as foreground (not a thin
  fringe), which read as a pasted-sticker box in the final composite.
- **A page with zero recognized animal words** ("a gathering of small
  woodland animals") rendered with **no characters at all** - a real code
  bug: the scene generator had nothing to place and silently produced just
  the background.
- **A secondary character rendered semi-photorealistic** while the rest of
  the cast stayed flat-vector - no style anchor for characters with no
  reference image.
- **The main character's color drifted** (the reference squirrel's orange
  rendered as gray on one page) - weight 0.35, tuned for solo full-scene
  pages, wasn't reliably strong enough for isolated generation too.
- **A secondary character rendered as the wrong species** (an otter rendered
  as a second fox) - confirmed via direct testing that Ollama's text
  decomposition was correct ("An otter sitting beside the fox...") so the
  failure was SDXL's own species recognition on a fairly generic
  description, not the decomposition step.

Each of the five fixes above (pure white backdrop, coverage-check retry,
species-word prefix, higher isolated-generation IPAdapter weight + anchor
text, and the zero-character fallback now routing through IPAdapter instead
of plain SDXL) was applied and then re-verified on the *exact* pages that
had failed. All five specific failures were resolved on retest. This has
**not** been re-validated at full-book scale after the fixes, so treat it as
substantially more reliable than the first version, not as guaranteed
artifact-free - spot-check pages after a full run.

### Two more defects found via visual spot-check after full-book generation

The caveat above ("not re-validated at full-book scale, spot-check pages
after a full run") turned out to matter: two further defects were found this
way, both fixed.

**Secondary characters rendered photorealistic/3D instead of flat-vector.**
`AppConfig.isolationSuffix` (the prompt suffix appended to every isolated-
character generation) opened with `"(plain studio product photography
backdrop)"` - a strong photography/render cue that fights the
"flat-vector" instruction later in the *same* prompt string. The main
character is shielded from this because IPAdapter's reference-image
conditioning anchors its style, but a secondary character's first
appearance has no reference image yet, so the text-only prompt lost that
tug-of-war - confirmed visually, a cached secondary-character reference had
come out as an actual nature photograph (depth of field, whiskers, a rock
burrow), not an illustration at all; another came out as an airbrushed
painterly render with volumetric fur shading. Fixed by rewording
`isolationSuffix` to lead with the same flat-vector style phrase already
proven to work (`styleSuffix`), dropping the photography framing entirely,
and adding explicit anti-3D/anti-photorealism terms to both the positive and
negative prompts.

**Multi-character composites showed a translucent "ghost" double-exposure
artifact.** `MultiCharacterSceneGenerator.buildPlacements` computed each
character's placement width from the *full generation canvas's* aspect
ratio (832x1216, effectively constant regardless of species/pose) rather
than the character's actual silhouette size. Since an isolated character
only occupies a fraction of that canvas, this drastically overestimated
placement width - with 3 characters splitting the canvas into equal slots,
each was placed roughly 65% wider than its slot, forcing heavy overlap.
`CharacterCompositor` draws placements in order, alpha-blending each one
over whatever's already drawn, so a later character's semi-transparent mask
edges landed directly on top of an already-drawn earlier character. Fixed
by adding `cropToContent()`, which crops each cutout to the bounding box of
its actual mask content (small padding margin) immediately after
generation, so placement sizing reflects the character's real footprint
instead of the empty canvas around it.

Both fixes are in `AppConfig.isolationSuffix`/`isolationNegativePrompt` and
`MultiCharacterSceneGenerator`, respectively - see `docs/LLD.md` §7 for the
full algorithm walkthrough.

### Multi-reference IPAdapter (one pass, two character images) was tried and also failed

Before building per-character reference caching, the more direct-sounding
idea was tested first: pass *multiple* character reference images into a
single generation, so one pass renders both characters correctly. Two
variants were tried:

- **Batched/combined embeddings** (IPAdapter's `combine_embeds` option) -
  this is designed for combining several photos of the *same* subject into
  one more robust identity, not for placing two *different* subjects in one
  frame.
- **Two chained `IPAdapterAdvanced` patches**, each with its own reference
  image *and* its own spatial mask (left half conditioned on character A's
  image + text, right half on character B's) - a stronger version of the
  earlier regional-prompting attempt, this time with real image-level
  identity anchoring on both sides, not just masked text.

Both produced the same failure mode as the original regional-prompting test:
one blended chimera creature (one character's face fused with the other's
body/tail), not two distinct characters. This confirms it's a structural
limitation of single-pass diffusion, not a conditioning-strength problem - a
single denoising pass forms one coherent subject early in the process, and
no combination of per-region text or image conditioning tried here reliably
overrides that. Generating each character as a genuinely separate image (the
approach this project uses) remains the only reliable way found to get
distinct characters in the same scene.

### Per-character reference caching (extending consistency to secondary characters)

Every character now gets a persistent reference, not just the story's main
character. The first time a given animal type is generated within a story,
its isolated cutout is cached - both on disk
(`character_reference_<type>.png` in the story's output folder) and uploaded
to ComfyUI - and reused via IPAdapter on every later page featuring that same
type, the same way the main character's reference already worked. This means
a recurring side character (e.g. Mrs. Otter appearing across several pages)
should now stay visually consistent too, not just the protagonist.

Implementation: `StoryContext` (`com/storybook/scene/StoryContext.java`)
holds per-story state - the story's output directory, whether `--force` was
passed, and an in-memory map of character type to already-uploaded reference
filename. `MultiCharacterSceneGenerator` checks this cache (then disk, then
generates fresh) for every non-main character before deciding whether to use
`IPAdapterCharacterClient` (cached reference exists) or plain generation
(first appearance - and its result becomes the reference for next time).

**Known limitations that remain by design, not by bug:**
- **Placement is a simple heuristic**, not real perspective/lighting
  matching - evenly-spaced slots and a fixed ground line, no shadow casting,
  no lighting-direction matching between characters and background. Verified
  visually acceptable for a flat-vector children's book style, where minor
  lighting mismatches read as normal stylization rather than as an error.
  Cutouts are cropped to their actual content bounding box before placement
  (see "Two more defects found via visual spot-check" above), which prevents
  the systematic overlap that used to occur, but a genuinely wide pose
  (arms/wings spread) can still overlap an adjacent slot on a crowded page.
- **Cost**: roughly `1 + N` ComfyUI generations per multi-character page
  (one background plus one per character, more with any coverage-check
  retries) versus 1 for solo pages, plus one Ollama call - see Timing below.

## Setup

1. Requires Java 17+ and Maven.
2. A running [ComfyUI](https://github.com/comfyanonymous/ComfyUI) instance
   reachable at `http://localhost:8188` (configurable), with:
   - An SDXL checkpoint loaded (default assumes `sd_xl_base_1.0.safetensors`).
   - The [ComfyUI_IPAdapter_plus](https://github.com/cubiq/ComfyUI_IPAdapter_plus)
     custom node cloned into `custom_nodes/`.
   - `ip-adapter-plus_sdxl_vit-h.safetensors` in `models/ipadapter/` and the
     matching CLIP-ViT-H image encoder (`h94/IP-Adapter` repo,
     `models/image_encoder/model.safetensors`) in `models/clip_vision/`.
   - `birefnet.safetensors` ([ZhengPeng7/BiRefNet](https://huggingface.co/ZhengPeng7/BiRefNet)
     on Hugging Face) in `models/background_removal/` - used by ComfyUI's
     built-in `RemoveBackground` node for multi-character scene cutouts.
   - ComfyUI restarted after adding files so the custom node and new models
     register.
3. A running [Ollama](https://ollama.com) instance reachable at
   `http://localhost:11434` (configurable) with the `qwen2.5:14b` model
   pulled (`ollama pull qwen2.5:14b`) - used to decompose multi-character
   page prompts into background + per-character descriptions.
4. Build:
   ```
   mvn package
   ```
   This produces `target/storybook-generator.jar`.

## Usage

Dry run (parses the markdown and shows how each page would be routed —
reference / IPAdapter / multi-character scene compositing — with no ComfyUI
or Ollama calls):
```
java -jar target/storybook-generator.jar --input ../storybook_kitchen_10_stories.md --dry-run
```

Generate everything (100 images):
```
java -jar target/storybook-generator.jar --input ../storybook_kitchen_10_stories.md
```

Generate just one story:
```
java -jar target/storybook-generator.jar --input ../storybook_kitchen_10_stories.md --story 1
```

Generate (or regenerate) just one page:
```
java -jar target/storybook-generator.jar --input ../storybook_kitchen_10_stories.md --story 1 --page 3 --force
```

### Options

| Flag | Description |
|---|---|
| `--input <path>` | Path to the source markdown file (default `../storybook_kitchen_10_stories.md`) |
| `--output <dir>` | Output directory (default `output`) |
| `--story <n>` | Only process story number `n` |
| `--page <n>` | Only process page number `n` (requires `--story`) |
| `--force` | Regenerate a page (and the story's character reference) even if already on disk |
| `--dry-run` | Parse and report routing only; makes no ComfyUI or Ollama calls |

Re-running without `--force` skips pages whose output file already exists, so
an interrupted or partially-failed batch run can simply be re-run to pick up
where it left off. The per-story `character_reference.png` is cached the same
way and reused across runs unless `--force` is passed.

### Environment variables

| Variable | Default | Purpose |
|---|---|---|
| `STORYBOOK_COMFYUI_URL` | `http://localhost:8188` | Base URL of your ComfyUI server |
| `STORYBOOK_CHECKPOINT` | `sd_xl_base_1.0.safetensors` | SDXL checkpoint filename |
| `STORYBOOK_SAMPLER` | `dpmpp_2m` | KSampler sampler name |
| `STORYBOOK_SCHEDULER` | `karras` | KSampler scheduler |
| `STORYBOOK_SEED` | `-1` (random per page) | Set a fixed seed for reproducible output |
| `STORYBOOK_FONT` | `Comic Sans MS` | Any font installed on the machine running the jar |
| `STORYBOOK_IPADAPTER_FILE` | `ip-adapter-plus_sdxl_vit-h.safetensors` | IPAdapter model filename in `models/ipadapter/` |
| `STORYBOOK_CLIP_VISION_FILE` | `clip_vision_h.safetensors` | CLIP vision encoder filename in `models/clip_vision/` |
| `STORYBOOK_IPADAPTER_WEIGHT` | `0.35` | IPAdapter identity strength (higher = more identity, less prompt adherence) |
| `STORYBOOK_IPADAPTER_WEIGHT_TYPE` | `linear` | IPAdapter weighting scheme (see ComfyUI_IPAdapter_plus docs) |
| `STORYBOOK_IPADAPTER_START_AT` | `0.1` | Sampling step fraction where IPAdapter conditioning begins (solo pages) |
| `STORYBOOK_IPADAPTER_END_AT` | `0.5` | Sampling step fraction where IPAdapter conditioning ends (solo pages) |
| `STORYBOOK_IPADAPTER_ISOLATED_WEIGHT` | `0.85` | IPAdapter identity strength for isolated-character generation (multi-character scenes) - higher than solo pages since there's no scene to balance against |
| `STORYBOOK_IPADAPTER_ISOLATED_START_AT` | `0.0` | Sampling step fraction where IPAdapter conditioning begins (isolated generation) |
| `STORYBOOK_IPADAPTER_ISOLATED_END_AT` | `0.9` | Sampling step fraction where IPAdapter conditioning ends (isolated generation) |
| `STORYBOOK_OLLAMA_URL` | `http://localhost:11434` | Base URL of your Ollama server |
| `STORYBOOK_OLLAMA_MODEL` | `qwen2.5:14b` | Model used to decompose multi-character page prompts |
| `STORYBOOK_BG_REMOVAL_FILE` | `birefnet.safetensors` | Background-removal model filename in `models/background_removal/` |
| `STORYBOOK_CUTOUT_ERODE_PX` | `4` | Pixels the cutout mask is shrunk by before compositing |
| `STORYBOOK_MASK_LOW_THRESHOLD` | `110` | Mask values at/below this become fully transparent |
| `STORYBOOK_MASK_HIGH_THRESHOLD` | `170` | Mask values at/above this become fully opaque (linear ramp between the two thresholds) |
| `STORYBOOK_MAX_CUTOUT_COVERAGE` | `0.85` | If a cutout mask covers more than this fraction of the canvas, retry with a fresh seed (likely grabbed the whole backdrop) |
| `STORYBOOK_CUTOUT_MAX_RETRIES` | `2` | Max retries per character when cutout coverage is excessive |
| `STORYBOOK_COVER_AUTHOR` | `Storybook Kitchen` | Author byline drawn on every front cover |

Other front-cover tunables (title/author font sizes, band positions, padding,
drop-shadow offset/color) live as plain fields on `AppConfig` rather than
environment variables, consistent with `PageComposer`'s text-styling fields -
edit `AppConfig.java` directly if you need to adjust them.

The weight/start/end defaults were tuned empirically (see above) to balance
identity retention against prompt adherence — raise `STORYBOOK_IPADAPTER_WEIGHT`
or widen the start/end window for stronger consistency at the cost of the
prompt's scene/pose being followed less closely. The mask threshold defaults
were tuned to eliminate a visible halo artifact from an early test - narrow
the gap between the two thresholds for harder edges, widen it for softer
(but riskier) edges.

Generation resolution is fixed at 832x1216 (SDXL's native portrait bucket
closest to a 2:3 ratio) for both workflows; `PageComposer` cover-scales and
center-crops that to exactly fill the 1800x2700 canvas, so no
stretching/distortion occurs even though 832x1216 isn't pixel-exact 2:3.

## Timing

On a single consumer GPU (e.g. RTX 4070), each ComfyUI generation takes
roughly 15-25 seconds at the default 30 steps. Reference and solo/IPAdapter
pages are one generation each. Multi-character pages are `1 + N` generations
(one background plus one per character, e.g. ~60-75s for a two-character
page) plus a few seconds for the Ollama decomposition call. Across the full
100-page book this averages out to noticeably more than the roughly
30-45 minutes a single-generation-per-page pipeline would take - budget
more like 45-70 minutes depending on how many pages have multiple different
characters. Use `--story`/`--page` to test a handful of pages first before
committing to a full run.

## Output layout

```
output/
  01_Pippa_and_the_Last_Acorn/
    character_reference.png
    character_reference_mouse.png
    front_cover.png
    page_01.png
    page_02.png
    ...
  02_Tembo_Lends_a_Trunk/
    ...
  Pippa and the Last Acorn.pdf
  Tembo Lends a Trunk.pdf
  ...
```

Each page PNG (and `front_cover.png`) is exactly 1800x2700px with 300 DPI
metadata embedded, so it imports into KDP's 6x9in trim size at true size
with no scaling needed. `character_reference.png` (and any
`character_reference_<type>.png`) are working assets (not book pages) kept
for caching and reuse across runs.

## PDF export

`PdfBookExporter` (`com/storybook/export/`) runs automatically at the end
of every invocation (except `--dry-run`), once per story (respecting
`--story` if passed), and rebuilds that story's own PDF from scratch - named
after its book title, e.g. `output/Pippa and the Last Acorn.pdf`. It starts
with `front_cover.png` if that story has one generated, followed by whatever
interior page images already exist on disk for that story - not just the
ones this particular run touched. A story with nothing generated yet
(neither cover nor pages) is skipped entirely, so re-running always produces
an up-to-date snapshot of whatever has been generated so far for each book.

Every PDF page is sized to exactly match the source PNG (1800x2700px @ 300
DPI = 432x648pt = a true 6x9in page) and holds exactly one image, drawn
full-bleed with no scaling, cropping, or margins - the original
full-resolution PNGs are embedded directly, so what's in the PDF is
pixel-identical to what's on disk and what you'd submit to KDP.
