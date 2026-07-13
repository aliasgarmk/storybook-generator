# CLAUDE.md

Instructions for AI coding agents (Claude Code and others) working in this
repository.

## What this is

A Java 17/Maven CLI (`storybook-generator/`) that turns
`storybook_kitchen_10_stories.md` (10 children's stories, 10 pages each)
into 10 standalone, KDP-ready 6x9in (1800x2700px @ 300 DPI) storybooks — a
front cover plus interior pages per book, each exported as its own PDF.
Illustration and text-composition happens through a **fully local** stack:
**ComfyUI** (SDXL + IPAdapter Plus + BiRefNet) for image generation, and
**Ollama** (`qwen2.5:14b`) for multi-character prompt decomposition.

**No paid API is used anywhere.** This is a hard, explicit constraint from
the project owner, not a default to reconsider — do not suggest or wire up
OpenAI/Gemini/other paid image or LLM APIs.

## Read these first

- `storybook-generator/docs/HLD.md` — architecture, data flow, and *why* the
  major decisions were made the way they were (especially §5: why
  multi-character scenes are composited in Java rather than generated in
  one diffusion pass — this is load-bearing, not incidental).
- `storybook-generator/docs/LLD.md` — class-by-class design, the exact
  ComfyUI node graphs each client builds, and the key algorithms.
- `storybook-generator/README.md` — user-facing setup/usage/environment
  variables, plus a full narrative of empirically-discovered bugs and their
  fixes (worth reading before touching `MultiCharacterSceneGenerator` or
  `AppConfig`'s prompt-suffix fields — several of their exact wordings exist
  *because* an earlier, more "obvious" wording produced a confirmed visual
  defect).

## Repo layout

```
StoryBook Generator/                      <- repo root (this file lives here)
  storybook_kitchen_10_stories.md         <- source manuscript (10 stories)
  storybook-generator/                    <- the Java project
    src/main/java/com/storybook/...
    docs/HLD.md, docs/LLD.md
    README.md
    pom.xml
    output/                               <- generated PNGs + PDFs (gitignored-style working dir)
```

This is **not a git repository** (`is a git repository: false`). Don't run
git commands expecting a repo to exist; if a user asks you to commit,
`git init` first and confirm with them before doing so.

## Build / run

```bash
cd storybook-generator
mvn -q package -DskipTests        # produces target/storybook-generator.jar

# Dry run (no ComfyUI/Ollama calls, just shows routing decisions):
java -jar target/storybook-generator.jar --input ../storybook_kitchen_10_stories.md --dry-run

# Full run:
java -jar target/storybook-generator.jar --input ../storybook_kitchen_10_stories.md

# Narrow run while testing a change (always prefer this over a full run):
java -jar target/storybook-generator.jar --input ../storybook_kitchen_10_stories.md --story 1 --page 2 --force
```

Requires a running ComfyUI (`localhost:8188` by default) with an SDXL
checkpoint, `ComfyUI_IPAdapter_plus`, and BiRefNet configured, plus a
running Ollama (`localhost:11434`) with `qwen2.5:14b` pulled — see
`README.md`'s Setup section for exact model files/paths. Before doing any
generation work, verify both are up:
```bash
curl -s -m 5 http://localhost:8188/system_stats -o /dev/null -w "ComfyUI HTTP: %{http_code}\n"
curl -s -m 5 http://localhost:11434/api/tags -o /dev/null -w "Ollama HTTP: %{http_code}\n"
```

## Working conventions for this project

- **Never suggest a paid API** as a fix for anything (image generation,
  LLM calls, etc.) — the whole point of this pipeline is that it's free/local.
- **Test narrow, not full.** Use `--story <n> --page <n> --force` to
  validate a change against one page before considering a wider run. A full
  10-book run is 45-70 minutes of ComfyUI/Ollama calls — don't trigger one
  casually, and ask the user before regenerating already-generated content
  in bulk.
- **Verify fixes visually, not just by compiling.** Every real bug in this
  project's history showed up in pixels (wrong style, wrong species, color
  drift, compositing ghosts), never in a stack trace. After changing
  anything in `AppConfig`'s prompt suffixes, `MultiCharacterSceneGenerator`,
  `CharacterCompositor`, `CoverComposer`, or `PageComposer`, regenerate at
  least one affected page and actually look at the resulting PNG before
  reporting the fix as done.
- **Caching is load-bearing, not just an optimization.** `character_reference.png`,
  `character_reference_<type>.png`, and `front_cover.png` are all skip-if-
  exists unless `--force`. If you change a prompt/style default, existing
  cached references will *not* pick up the change until regenerated — a
  fixed bug can still look unfixed in already-generated output because the
  fix only applies going forward. Ask the user whether to regenerate
  existing affected pages after a prompt/algorithm fix.
- **Don't casually simplify the IPAdapter weight pairs.** Solo full-scene
  pages and isolated-character pages use deliberately different, empirically
  tuned `IPAdapterAdvanced` weight/start/end values (see LLD §5's table) —
  they trade off scene-fidelity vs. identity-fidelity in opposite
  directions. Collapsing them to one shared value was not tried casually;
  don't re-introduce that without re-testing both use cases.
- **`isolationSuffix` wording matters more than it looks.** It's fought over
  by two competing goals (BiRefNet segmentation reliability vs. flat-vector
  style enforcement) and one past wording choice ("studio product
  photography backdrop") caused a confirmed style-leakage bug. If you edit
  it, regenerate and visually check a secondary character's *first*
  appearance in a story specifically (that's the case with zero IPAdapter
  anchoring, i.e. the one most exposed to prompt wording).

## Known environment gotchas

- ComfyUI's `/app/custom_nodes` is **not** a persistent Docker volume
  (unlike `/app/models`) — a container recreation wipes
  `ComfyUI_IPAdapter_plus` and it needs re-cloning. Model files survive.
- Ollama can silently truncate its JSON response on longer multi-character
  decompositions if `options.num_predict` isn't capped generously — already
  handled (`PromptDecomposer`, `num_predict: 700`, 2 retries), but worth
  knowing if you see "malformed/truncated JSON" errors from Ollama.
