# High-Level Design — Storybook Generator

## 1. Purpose

Turn a single markdown manuscript (`storybook_kitchen_10_stories.md`, 10
stories x 10 pages) into 10 standalone, KDP-ready 6x9in (1800x2700px @ 300
DPI) print-quality storybooks — front cover + interior pages, illustrated,
laid out, and exported as one PDF per book — using only locally-hosted AI
models. No paid API is used anywhere in the pipeline; this was a hard
constraint from the start of the project.

## 2. System context

```mermaid
flowchart LR
    MD[storybook_kitchen_10_stories.md] --> APP[Storybook Generator\n(Java 17, this repo)]
    APP <-->|HTTP :8188\nSDXL / IPAdapter / BiRefNet| COMFY[ComfyUI]
    APP <-->|HTTP :11434\nqwen2.5:14b| OLLAMA[Ollama]
    APP --> OUT[output/\nper-story PNGs + PDFs]
    OUT --> KDP[Amazon KDP\n(manual upload)]
```

- **ComfyUI** (`localhost:8188` by default) hosts the actual image models:
  an SDXL checkpoint for txt2img, IPAdapter Plus for character-reference
  conditioning, and BiRefNet for background removal. The app talks to it
  purely over its HTTP API (`/prompt`, `/history`, `/view`, `/upload/image`)
  by submitting hand-built ComfyUI "API format" node graphs — there is no
  ComfyUI UI interaction involved.
- **Ollama** (`localhost:11434`) hosts a local LLM (`qwen2.5:14b`) used for
  exactly one task: decomposing a multi-character page's prose image prompt
  into a background description plus one description per character, so each
  can be illustrated independently (see §5).
- Everything else — parsing, prompt construction, compositing, page layout,
  text rendering, PDF assembly — happens in-process in Java, with no other
  external services.

## 3. Component overview

```mermaid
flowchart TB
    subgraph Input
        SP[StoryParser]
    end
    subgraph Orchestration
        MAIN[Main]
    end
    subgraph Generation
        CC[ComfyUiImageClient\nplain SDXL]
        IPC[IPAdapterCharacterClient\nreference-conditioned]
        PD[PromptDecomposer\nOllama]
        MCS[MultiCharacterSceneGenerator]
        CLS[CharacterClassifier]
    end
    subgraph Composition
        CCOMP[CharacterCompositor]
        PGC[PageComposer]
        CVC[CoverComposer]
        PNGIO[PngIo / TextLayout]
    end
    subgraph Export
        PDF[PdfBookExporter]
    end

    SP --> MAIN
    MAIN --> CLS
    MAIN --> CC
    MAIN --> IPC
    MAIN --> MCS
    MCS --> PD
    MCS --> CC
    MCS --> IPC
    MCS --> CCOMP
    MAIN --> PGC
    MAIN --> CVC
    PGC --> PNGIO
    CVC --> PNGIO
    MAIN --> PDF
```

Package layout (`com.storybook.*`):

| Package | Responsibility |
|---|---|
| `com.storybook` (root) | `Main` (orchestration/CLI), `StoryParser` |
| `com.storybook.model` | `Story`, `Page` — plain data |
| `com.storybook.character` | `CharacterClassifier` — animal-word detection |
| `com.storybook.comfyui` | HTTP clients talking to ComfyUI |
| `com.storybook.ollama` | `PromptDecomposer` — talks to Ollama |
| `com.storybook.scene` | `MultiCharacterSceneGenerator`, `StoryContext` |
| `com.storybook.compose` | Image compositing and page/cover layout |
| `com.storybook.export` | `PdfBookExporter` |
| `com.storybook.config` | `AppConfig` — every tunable in one place |

## 4. End-to-end data flow

For each story, in order:

1. **Parse** the markdown into a `Story` (title, theme, book title, cover
   prompt) containing ordered `Page`s (story text + image prompt).
2. **Character reference**: generate (or load cached) a solo portrait of the
   main character from page 1's prompt — this becomes both page 1's
   illustration and the IPAdapter reference for every later page.
3. **Front cover**: generate an illustration from the story's `Cover prompt`
   (IPAdapter-conditioned on the same reference), then composite the title
   + author directly onto it (no crop, no band).
4. **Per page**, route to one of three generation strategies based on how
   many distinct animal types the page prompt mentions (§5):
   - **Reference reuse** (page 1 only).
   - **IPAdapter solo**: one character, reference-conditioned generation.
   - **Multi-character scene**: decompose → generate background + each
     character in isolation → cut out → composite in Java.
5. **Compose**: overlay the page's story text (auto-split top/bottom, font
   auto-shrunk to fit) onto the illustration, save as a 300-DPI PNG.
6. **Export**: once all requested stories/pages are processed, compile each
   story's cover + whatever interior pages exist on disk into that story's
   own PDF, one image filling each page exactly.

Every generated artifact (character references, per-character-type
references, cover, page PNGs) is cached on disk under
`output/<NN>_<Story_Slug>/` and skipped on subsequent runs unless `--force`
is passed — the whole pipeline is designed to be safely re-run/resumed at
any granularity (`--story`, `--story --page`).

## 5. Key design decision: why multi-character scenes are composited, not generated in one pass

This is the single most consequential architectural decision in the
project, and it was **not** the first approach tried. In order:

1. **IPAdapter alone** (single reference image driving the whole frame) —
   the reference conditioning is a *global* embedding; it biases the entire
   generated frame toward the reference character and a second, distinct
   character essentially never appears.
2. **Regional/masked prompting** (text conditioning split by canvas region)
   — produces one blended "chimera" creature (e.g., one character's face
   fused onto another's body), not two distinct characters. A single
   denoising pass forms one coherent subject early in generation regardless
   of per-region text hints.
3. **Two chained `IPAdapterAdvanced` patches**, each with its own reference
   image *and* spatial mask — same chimera failure, this time with real
   image-level identity anchoring on both sides. This confirmed the failure
   is structural to single-pass diffusion, not a conditioning-strength
   problem.

**Adopted approach**: generate the background and every character as
*separate* images (each on an isolated backdrop), cut each character out
with BiRefNet background removal, and alpha-composite them onto the
background entirely in Java (`CharacterCompositor`). This trades generation
count (`1 + N` calls per page instead of 1) for reliability — it's the only
approach tested that reliably produces N visually distinct characters in one
scene. See `docs/LLD.md` §"MultiCharacterSceneGenerator" for the algorithm,
and `problems_and_fixes` project memory / this repo's git history for the
empirical trail.

## 6. Character consistency strategy

Two independent, stacked mechanisms keep a character looking the same
across a book:

1. **IPAdapter reference conditioning** — every page featuring a character
   is generated conditioned on that character's cached reference image
   (uploaded once to ComfyUI, reused by filename). This applies to the main
   character on every page, and to secondary/recurring characters from
   their second appearance onward (`StoryContext` caches each secondary
   character's first-generated cutout as its reference).
2. **Character anchor text** — every prompt (solo or per-character-in-scene)
   is prefixed with the story's page-1 description of that character
   verbatim. This is a second, purely text-based consistency signal,
   independent of image conditioning, and is what keeps *same-species*
   multi-character pages (e.g. three rabbits) visually coherent even though
   they're classified as a single "solo" IPAdapter generation.

## 7. Output format decision: PDF, not Word

The project originally exported a combined Word document (`WordBookExporter`
/ Apache POI), later split into one `.docx` per book. Both were **fully
removed** and replaced with `PdfBookExporter` (Apache PDFBox) per explicit
requirement: one PDF per book, cover first, then interior pages, with every
PDF page sized to *exactly* match the source PNG (432x648pt = 6in x 9in @
72pt/in, i.e. the same 1800x2700px @ 300 DPI canvas) so each page holds
exactly one image, full-bleed, with no scaling, cropping, or margins.

## 8. Non-functional characteristics

- **Idempotent / resumable**: every expensive artifact is cached on disk and
  skipped unless `--force`; a failed or interrupted run can simply be
  re-invoked.
- **No paid services**: hard constraint — ComfyUI and Ollama are both
  self-hosted, reachable over plain HTTP on localhost by default
  (configurable via env vars for a remote/different host).
- **Performance**: solo/reference pages are one ComfyUI generation
  (~15-25s on a consumer GPU); multi-character pages are `1 + N`
  generations plus one Ollama call. A full 100-page/10-book run takes
  roughly 45-70 minutes depending on cast size per page.
- **Kid-safety / style guardrails**: every prompt is suffixed with an
  explicit pastel-only, flat-vector, low-visual-stimulation style
  description, reinforced by a matching negative prompt — enforced at the
  prompt level, not post-processed.
- **Known limitation**: character placement in multi-character composites
  uses a simple evenly-spaced-slots + fixed-ground-line heuristic, not real
  perspective/lighting matching (acceptable for the flat-vector style
  target; documented as a deliberate scope boundary, not a bug).

## 9. Related documents

- `docs/LLD.md` — class-by-class low-level design, ComfyUI node-graph
  shapes, algorithms, and the full `AppConfig` reference.
- `README.md` — user-facing setup/usage/environment-variable documentation.
- `CLAUDE.md` (repo root) — instructions for AI coding agents working in
  this repo.
