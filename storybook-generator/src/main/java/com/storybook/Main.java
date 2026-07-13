package com.storybook;

import com.storybook.character.CharacterClassifier;
import com.storybook.comfyui.ComfyUiImageClient;
import com.storybook.comfyui.IPAdapterCharacterClient;
import com.storybook.compose.CoverComposer;
import com.storybook.compose.PageComposer;
import com.storybook.compose.TextSplitter;
import com.storybook.config.AppConfig;
import com.storybook.export.PdfBookExporter;
import com.storybook.model.Page;
import com.storybook.model.Story;
import com.storybook.ollama.PromptDecomposer;
import com.storybook.scene.MultiCharacterSceneGenerator;
import com.storybook.scene.StoryContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Batch-generates KDP-ready 6x9in storybook page images from a markdown file
 * of stories/pages/image-prompts (see storybook_kitchen_10_stories.md). Each
 * story is its own standalone book: a front cover plus interior pages,
 * compiled into its own PDF, one image per page.
 *
 * Each story is generated in three phases:
 *   1. A character reference illustration is generated (plain SDXL) from the
 *      story's page 1 prompt, which is always a solo portrait of the main
 *      character. Page 1's own output reuses this image directly.
 *   2. A front cover is generated from the story's Cover prompt (IPAdapter,
 *      conditioned on the same character reference) with the book title and
 *      author drawn directly over the artwork, cached as front_cover.png.
 *   3. Every other page is classified as solo (one recognized animal
 *      mentioned) or multi-character. Solo pages are generated with IPAdapter
 *      conditioned on the character reference, for visual consistency.
 *      Multi-character pages fall back to plain SDXL: IPAdapter's reference
 *      conditioning is a global image embedding that strongly biases the
 *      whole frame toward the reference character, so it struggles to render
 *      a second, visually distinct character in the same scene.
 *
 * Once all requested stories are processed, each story's cover + interior
 * pages already on disk are compiled into their own per-book PDF.
 *
 * Usage:
 *   java -jar storybook-generator.jar --input ../storybook_kitchen_10_stories.md [options]
 *
 * Options:
 *   --input <path>     Path to the source markdown file (default: ../storybook_kitchen_10_stories.md)
 *   --output <dir>     Output directory (default: output)
 *   --story <n>        Only process story number n
 *   --page <n>         Only process page number n (requires --story)
 *   --force            Regenerate pages (and the character reference) even if already on disk
 *   --dry-run          Parse and report what would be generated, without calling ComfyUI
 */
public class Main {

    private static final Logger log = LoggerFactory.getLogger(Main.class);

    public static void main(String[] args) throws Exception {
        Args parsed = Args.parse(args);
        AppConfig config = new AppConfig();
        if (parsed.outputDir != null) {
            config.outputDir = Path.of(parsed.outputDir);
        }

        List<Story> stories = new StoryParser().parse(Path.of(parsed.inputPath));
        int totalPages = stories.stream().mapToInt(s -> s.getPages().size()).sum();
        log.info("Parsed {} stories, {} pages from {}", stories.size(), totalPages, parsed.inputPath);

        if (parsed.dryRun) {
            CharacterClassifier classifier = new CharacterClassifier();
            for (Story story : stories) {
                if (parsed.storyFilter != null && story.getNumber() != parsed.storyFilter) {
                    continue;
                }
                log.info("Story {}: {} ({}) - {} pages",
                    story.getNumber(), story.getTitle(), story.getTheme(), story.getPages().size());
                for (Page page : story.getPages()) {
                    String route = page.getNumber() == 1 ? "reference"
                        : classifier.isSoloCharacterPage(page.getImagePrompt()) ? "IPAdapter (solo)"
                        : "multi-character scene (decompose + composite)";
                    log.info("  Page {}: {}", page.getNumber(), route);
                }
            }
            log.info("Dry run complete. No images generated, no API calls made.");
            return;
        }

        ComfyUiImageClient plainClient = new ComfyUiImageClient(config);
        IPAdapterCharacterClient ipAdapterClient = new IPAdapterCharacterClient(config);
        PromptDecomposer decomposer = new PromptDecomposer(config);
        MultiCharacterSceneGenerator sceneGenerator = new MultiCharacterSceneGenerator(config, plainClient, ipAdapterClient, decomposer);
        CharacterClassifier classifier = new CharacterClassifier();
        TextSplitter splitter = new TextSplitter();
        PageComposer composer = new PageComposer(config);
        CoverComposer coverComposer = new CoverComposer(config);
        PdfBookExporter exporter = new PdfBookExporter(config);

        int generated = 0;
        int skipped = 0;
        int failed = 0;

        for (Story story : stories) {
            if (parsed.storyFilter != null && story.getNumber() != parsed.storyFilter) {
                continue;
            }
            Path storyDir = config.outputDir.resolve(story.slug());
            Path coverFile = storyDir.resolve("front_cover.png");
            boolean coverNeedsWork = parsed.force || !coverFile.toFile().exists();

            List<Page> pagesInScope = story.getPages().stream()
                .filter(p -> parsed.pageFilter == null || p.getNumber() == parsed.pageFilter)
                .toList();
            boolean anyPageNeedsWork = pagesInScope.stream()
                .anyMatch(p -> parsed.force || !pageOutputFile(storyDir, p).toFile().exists());

            if (!anyPageNeedsWork && !coverNeedsWork) {
                for (Page page : pagesInScope) {
                    log.info("Story {} Page {}: already exists, skipping (use --force to regenerate)",
                        story.getNumber(), page.getNumber());
                    skipped++;
                }
                continue;
            }

            Page firstPage = story.getPages().stream()
                .filter(p -> p.getNumber() == 1)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Story " + story.getNumber() + " has no page 1"));
            // Page 1's prompt is always a solo character description - reusing its text on every
            // other page (regardless of workflow) keeps species/coloring/features consistent even
            // on multi-character pages, where IPAdapter's image conditioning can't be used.
            String characterAnchor = firstPage.getImagePrompt();
            Set<String> mainCharacterTypes = classifier.distinctCharacters(characterAnchor);
            String mainCharacterType = mainCharacterTypes.size() == 1 ? mainCharacterTypes.iterator().next() : null;
            StoryContext storyContext = new StoryContext(story.getNumber(), storyDir, parsed.force);

            BufferedImage referenceImage;
            String referenceFilename;
            try {
                referenceImage = obtainCharacterReference(firstPage, storyDir, parsed.force, plainClient, config);
                referenceFilename = ipAdapterClient.uploadReference(referenceImage, "char_ref_story" + story.getNumber() + ".png");
                log.info("Story {}: character reference ready ({})", story.getNumber(), referenceFilename);
            } catch (Exception e) {
                log.error("Story {}: FAILED to prepare character reference - {}", story.getNumber(), e.getMessage());
                failed += pagesInScope.size();
                continue;
            }

            if (coverNeedsWork) {
                String coverPrompt = story.getCoverPrompt();
                if (coverPrompt == null || coverPrompt.isBlank()) {
                    log.info("Story {}: no Cover prompt in markdown, skipping front cover", story.getNumber());
                } else {
                    try {
                        String fullPrompt = characterAnchor + ". " + coverPrompt + config.styleSuffix;
                        log.info("Story {}: requesting front cover illustration...", story.getNumber());
                        BufferedImage coverIllustration = ipAdapterClient.generateIllustration(referenceFilename, fullPrompt);

                        String bookTitle = story.getBookTitle() != null && !story.getBookTitle().isBlank()
                            ? story.getBookTitle() : story.getTitle();
                        BufferedImage composedCover = coverComposer.compose(coverIllustration, bookTitle, config.coverAuthorName);
                        coverComposer.save(composedCover, coverFile);

                        log.info("Story {}: saved front cover {}", story.getNumber(), coverFile);
                    } catch (Exception e) {
                        log.error("Story {}: FAILED to generate front cover - {}", story.getNumber(), e.getMessage());
                        failed++;
                    }
                }
            }

            for (Page page : pagesInScope) {
                Path outFile = pageOutputFile(storyDir, page);
                String label = String.format("Story %d Page %d", story.getNumber(), page.getNumber());

                if (!parsed.force && outFile.toFile().exists()) {
                    log.info("{}: already exists, skipping (use --force to regenerate)", label);
                    skipped++;
                    continue;
                }

                try {
                    BufferedImage illustration;
                    if (page.getNumber() == 1) {
                        log.info("{}: reusing character reference as illustration", label);
                        illustration = referenceImage;
                    } else if (classifier.isSoloCharacterPage(page.getImagePrompt())) {
                        String prompt = characterAnchor + ". " + page.getImagePrompt() + config.styleSuffix;
                        log.info("{}: requesting illustration (IPAdapter, consistent character)...", label);
                        illustration = ipAdapterClient.generateIllustration(referenceFilename, prompt);
                    } else {
                        Set<String> pageCharacterTypes = classifier.distinctCharacters(page.getImagePrompt());
                        if (pageCharacterTypes.isEmpty()) {
                            // No recognized animal-type word (e.g. "a gathering of woodland animals") -
                            // the scene generator has nothing to place, so fall back to a single
                            // IPAdapter generation (like a solo page) instead of silently producing a
                            // background with no characters.
                            String prompt = characterAnchor + ". " + page.getImagePrompt() + config.styleSuffix;
                            log.info("{}: requesting illustration (IPAdapter, no specific animal words detected)...", label);
                            illustration = ipAdapterClient.generateIllustration(referenceFilename, prompt);
                        } else {
                            log.info("{}: requesting multi-character scene (decompose + composite)...", label);
                            illustration = sceneGenerator.generate(page.getImagePrompt(), pageCharacterTypes, mainCharacterType, referenceFilename, characterAnchor, storyContext);
                        }
                    }

                    TextSplitter.Halves halves = splitter.split(page.getText());
                    BufferedImage finalPage = composer.compose(illustration, halves.top(), halves.bottom());
                    composer.save(finalPage, outFile);

                    log.info("{}: saved {}", label, outFile);
                    generated++;
                } catch (Exception e) {
                    log.error("{}: FAILED - {}", label, e.getMessage());
                    failed++;
                }
            }
        }

        log.info("Done. Generated {}, skipped {}, failed {}.", generated, skipped, failed);

        for (Story story : stories) {
            if (parsed.storyFilter != null && story.getNumber() != parsed.storyFilter) {
                continue;
            }
            Path storyDir = config.outputDir.resolve(story.slug());
            Path pdfFile = config.outputDir.resolve(story.bookBaseName() + ".pdf");
            try {
                boolean wrote = exporter.exportBook(story, storyDir, pdfFile);
                if (wrote) {
                    log.info("Compiled {} into {}", story.bookBaseName(), pdfFile);
                }
            } catch (IOException e) {
                log.error("Story {}: failed to compile PDF - {}", story.getNumber(), e.getMessage());
            }
        }

        if (failed > 0) {
            System.exit(1);
        }
    }

    private static Path pageOutputFile(Path storyDir, Page page) {
        return storyDir.resolve(String.format("page_%02d.png", page.getNumber()));
    }

    /** Loads the cached character reference from disk, or generates and caches a fresh one from the story's page 1 prompt. */
    private static BufferedImage obtainCharacterReference(
        Page firstPage, Path storyDir, boolean force, ComfyUiImageClient plainClient, AppConfig config
    ) throws IOException, InterruptedException {
        Path referenceFile = storyDir.resolve("character_reference.png");
        if (!force && referenceFile.toFile().exists()) {
            BufferedImage cached = ImageIO.read(referenceFile.toFile());
            if (cached != null) {
                return cached;
            }
        }

        String prompt = firstPage.getImagePrompt() + config.styleSuffix;
        BufferedImage reference = plainClient.generateIllustration(prompt);

        Files.createDirectories(storyDir);
        ImageIO.write(reference, "png", referenceFile.toFile());
        return reference;
    }

    private static class Args {
        String inputPath = "../storybook_kitchen_10_stories.md";
        String outputDir;
        Integer storyFilter;
        Integer pageFilter;
        boolean force;
        boolean dryRun;

        static Args parse(String[] argv) {
            Args a = new Args();
            for (int i = 0; i < argv.length; i++) {
                switch (argv[i]) {
                    case "--input" -> a.inputPath = argv[++i];
                    case "--output" -> a.outputDir = argv[++i];
                    case "--story" -> a.storyFilter = Integer.parseInt(argv[++i]);
                    case "--page" -> a.pageFilter = Integer.parseInt(argv[++i]);
                    case "--force" -> a.force = true;
                    case "--dry-run" -> a.dryRun = true;
                    default -> throw new IllegalArgumentException("Unknown argument: " + argv[i]);
                }
            }
            if (a.pageFilter != null && a.storyFilter == null) {
                throw new IllegalArgumentException("--page requires --story");
            }
            return a;
        }
    }
}
