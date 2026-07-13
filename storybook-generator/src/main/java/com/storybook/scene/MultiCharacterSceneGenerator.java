package com.storybook.scene;

import com.storybook.comfyui.ComfyUiHttp;
import com.storybook.comfyui.ComfyUiImageClient;
import com.storybook.comfyui.IPAdapterCharacterClient;
import com.storybook.compose.CharacterCompositor;
import com.storybook.config.AppConfig;
import com.storybook.ollama.PromptDecomposer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Generates a multi-character page by decomposing the prompt into a
 * background plus one description per character (via a local Ollama model),
 * generating each in isolation, and compositing them onto the background in
 * Java. Used instead of a single blended generation because IPAdapter (and,
 * empirically, even plain SDXL with emphasized text, and even chained
 * per-region IPAdapter references) tends to render one dominant/blended
 * subject rather than genuinely distinct characters in a single pass - see
 * README for the tests that led here.
 *
 * Every character gets a persistent reference, not just the story's main
 * character: the first time a given animal type is generated in a story, its
 * isolated cutout is cached (on disk and uploaded to ComfyUI) and reused via
 * IPAdapter on every later page featuring that same type, so recurring side
 * characters (e.g. Mrs. Otter) stay visually consistent too.
 */
public class MultiCharacterSceneGenerator {

    private static final Logger log = LoggerFactory.getLogger(MultiCharacterSceneGenerator.class);

    private static final double CHARACTER_HEIGHT_FRACTION = 0.55;
    private static final double GROUND_LINE_FRACTION = 0.85;

    private final AppConfig config;
    private final ComfyUiImageClient plainClient;
    private final IPAdapterCharacterClient ipAdapterClient;
    private final PromptDecomposer decomposer;
    private final CharacterCompositor compositor;

    public MultiCharacterSceneGenerator(
        AppConfig config, ComfyUiImageClient plainClient, IPAdapterCharacterClient ipAdapterClient, PromptDecomposer decomposer
    ) {
        this.config = config;
        this.plainClient = plainClient;
        this.ipAdapterClient = ipAdapterClient;
        this.decomposer = decomposer;
        this.compositor = new CharacterCompositor(config.maskLowThreshold, config.maskHighThreshold);
    }

    public BufferedImage generate(
        String pageImagePrompt, Set<String> characterTypes, String mainCharacterType, String mainReferenceFilename,
        String mainCharacterAnchor, StoryContext storyContext
    ) throws IOException, InterruptedException {
        PromptDecomposer.Decomposition decomposition = decomposer.decompose(pageImagePrompt, characterTypes);

        BufferedImage background = plainClient.generateBackgroundOnly(
            decomposition.background() + config.backgroundOnlySuffix, config.genWidth, config.genHeight);

        List<String> orderedTypes = orderWithMainCharacterFirst(characterTypes, mainCharacterType);
        List<ComfyUiHttp.ImageWithMask> cutouts = new ArrayList<>();
        for (String type : orderedTypes) {
            String description = decomposition.characters().getOrDefault(type, "a " + type);
            boolean isMainCharacter = type.equals(mainCharacterType) && mainReferenceFilename != null;

            String referenceToUse = isMainCharacter
                ? mainReferenceFilename
                : resolveSecondaryReference(type, storyContext);

            // Repeat the exact species word up front - Ollama's phrasing alone isn't always enough
            // to keep SDXL from confusing visually-similar species (an otter rendered as a fox, seen
            // empirically), and a literal, unambiguous species word costs nothing to add.
            String prompt = isMainCharacter
                ? "A " + type + ". " + mainCharacterAnchor + ". " + description + config.isolationSuffix
                : "A " + type + ". " + description + config.isolationSuffix;

            ComfyUiHttp.ImageWithMask result = cropToContent(generateIsolatedCharacterWithRetry(type, prompt, referenceToUse));
            cutouts.add(result);

            if (!isMainCharacter && referenceToUse == null) {
                // First time this secondary character has appeared in the story - cache its cutout
                // as the reference every later page featuring this type will be conditioned on.
                cacheNewSecondaryReference(type, result.image(), storyContext);
            }
        }

        return compositor.composite(background, buildPlacements(cutouts));
    }

    /** Returns an already-uploaded reference filename for a secondary character type, or null if none exists yet (on disk or in memory). */
    private String resolveSecondaryReference(String type, StoryContext storyContext) throws IOException, InterruptedException {
        String cached = storyContext.getCachedReference(type);
        if (cached != null) {
            return cached;
        }
        if (storyContext.force()) {
            return null;
        }

        Path diskPath = storyContext.storyDir().resolve("character_reference_" + type + ".png");
        if (diskPath.toFile().exists()) {
            BufferedImage cachedImage = ImageIO.read(diskPath.toFile());
            if (cachedImage != null) {
                String uploaded = ipAdapterClient.uploadReference(cachedImage, referenceUploadName(type, storyContext));
                storyContext.cacheReference(type, uploaded);
                return uploaded;
            }
        }
        return null;
    }

    private void cacheNewSecondaryReference(String type, BufferedImage image, StoryContext storyContext) throws IOException, InterruptedException {
        Files.createDirectories(storyContext.storyDir());
        Path diskPath = storyContext.storyDir().resolve("character_reference_" + type + ".png");
        ImageIO.write(image, "png", diskPath.toFile());

        String uploaded = ipAdapterClient.uploadReference(image, referenceUploadName(type, storyContext));
        storyContext.cacheReference(type, uploaded);
    }

    private String referenceUploadName(String type, StoryContext storyContext) {
        return "char_ref_story" + storyContext.storyNumber() + "_" + type + ".png";
    }

    /**
     * Retries the isolated generation if the cutout mask covers an implausibly large fraction of
     * the canvas - background removal occasionally grabs a whole backdrop panel as foreground
     * instead of just the character silhouette, which shows up as a hard rectangular box in the
     * final composite. A fresh generation (fresh random seed, since STORYBOOK_SEED defaults to -1)
     * usually produces a cleaner backdrop to segment.
     */
    private ComfyUiHttp.ImageWithMask generateIsolatedCharacterWithRetry(
        String type, String prompt, String referenceFilename
    ) throws IOException, InterruptedException {
        ComfyUiHttp.ImageWithMask result = null;
        for (int attempt = 0; attempt <= config.cutoutMaxRetries; attempt++) {
            result = referenceFilename != null
                ? ipAdapterClient.generateIsolatedCharacter(referenceFilename, prompt)
                : plainClient.generateIsolatedCharacter(prompt, config.genWidth, config.genHeight);
            if (!isMaskCoverageExcessive(result.mask())) {
                return result;
            }
            log.warn("cutout for '{}' covered too much of the canvas, retrying (attempt {}/{})...",
                type, attempt + 1, config.cutoutMaxRetries);
        }
        return result;
    }

    private boolean isMaskCoverageExcessive(BufferedImage mask) {
        int width = mask.getWidth();
        int height = mask.getHeight();
        long foregroundPixels = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if ((mask.getRGB(x, y) & 0xFF) > config.maskLowThreshold) {
                    foregroundPixels++;
                }
            }
        }
        double coverage = (double) foregroundPixels / ((long) width * height);
        return coverage > config.maxPlausibleCutoutCoverage;
    }

    /**
     * Crops a cutout to the bounding box of its actual mask content, plus a small padding margin.
     * The raw generation always fills the full genWidth x genHeight canvas regardless of how much
     * space the character's silhouette actually occupies, so using the uncropped image's aspect
     * ratio for placement (as buildPlacements does) drastically overestimates each character's
     * on-canvas footprint - with 3 characters sharing the canvas width, cutouts were being placed
     * roughly 65% wider than their slot, causing heavy overlap where a later character's
     * semi-transparent mask edge alpha-blended directly over an already-drawn earlier one (a
     * visible ghosted double-exposure artifact).
     */
    private ComfyUiHttp.ImageWithMask cropToContent(ComfyUiHttp.ImageWithMask result) {
        BufferedImage mask = result.mask();
        int width = mask.getWidth();
        int height = mask.getHeight();

        int minX = width, minY = height, maxX = -1, maxY = -1;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if ((mask.getRGB(x, y) & 0xFF) > config.maskLowThreshold) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < minX || maxY < minY) {
            return result;
        }

        int paddingX = Math.max(2, (int) Math.round(width * 0.01));
        int paddingY = Math.max(2, (int) Math.round(height * 0.01));
        minX = Math.max(0, minX - paddingX);
        minY = Math.max(0, minY - paddingY);
        maxX = Math.min(width - 1, maxX + paddingX);
        maxY = Math.min(height - 1, maxY + paddingY);

        BufferedImage croppedImage = result.image().getSubimage(minX, minY, maxX - minX + 1, maxY - minY + 1);
        BufferedImage croppedMask = mask.getSubimage(minX, minY, maxX - minX + 1, maxY - minY + 1);
        return new ComfyUiHttp.ImageWithMask(croppedImage, croppedMask);
    }

    private List<String> orderWithMainCharacterFirst(Set<String> characterTypes, String mainCharacterType) {
        List<String> ordered = new ArrayList<>(new LinkedHashSet<>(characterTypes));
        if (mainCharacterType != null && ordered.remove(mainCharacterType)) {
            ordered.add(0, mainCharacterType);
        }
        return ordered;
    }

    private List<CharacterCompositor.Placement> buildPlacements(List<ComfyUiHttp.ImageWithMask> cutouts) {
        int canvasWidth = config.genWidth;
        int canvasHeight = config.genHeight;
        int groundLineY = (int) Math.round(canvasHeight * GROUND_LINE_FRACTION);
        int targetHeight = (int) Math.round(canvasHeight * CHARACTER_HEIGHT_FRACTION);

        List<CharacterCompositor.Placement> placements = new ArrayList<>();
        int n = cutouts.size();
        for (int i = 0; i < n; i++) {
            ComfyUiHttp.ImageWithMask cutout = cutouts.get(i);
            double aspect = (double) cutout.image().getWidth() / cutout.image().getHeight();
            int targetWidth = (int) Math.round(targetHeight * aspect);

            int slotCenterX = (int) Math.round(canvasWidth * (i + 0.5) / n);
            int x = slotCenterX - targetWidth / 2;
            int y = groundLineY - targetHeight;

            placements.add(new CharacterCompositor.Placement(cutout.image(), cutout.mask(), targetWidth, targetHeight, x, y));
        }
        return placements;
    }
}
