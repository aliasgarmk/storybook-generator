package com.storybook.config;

import java.nio.file.Path;

/**
 * Central configuration, populated from environment variables with sensible
 * defaults. Override any value with a matching CLI flag (see Main).
 */
public class AppConfig {

    // --- ComfyUI (local) ---
    public String comfyUiBaseUrl = envOr("STORYBOOK_COMFYUI_URL", "http://localhost:8188");
    public String checkpointName = envOr("STORYBOOK_CHECKPOINT", "sd_xl_base_1.0.safetensors");
    public int genWidth = 832;   // SDXL-native portrait bucket closest to a 2:3 ratio
    public int genHeight = 1216;
    public int steps = 30;
    public double cfgScale = 7.0;
    public String samplerName = envOr("STORYBOOK_SAMPLER", "dpmpp_2m");
    public String scheduler = envOr("STORYBOOK_SCHEDULER", "karras");
    /** -1 means a fresh random seed per page; set STORYBOOK_SEED for reproducible output. */
    public long seed = Long.parseLong(envOr("STORYBOOK_SEED", "-1"));
    public String negativePrompt =
        "text, letters, words, numbers, watermark, signature, blurry, scary, dark, horror, "
      + "photorealistic, deformed, extra limbs, disturbing, violence, nudity, ugly, jump scare, "
      + "clutter, busy background, harsh contrast, glowing eyes, vibrant colors, saturated colors, "
      + "neon colors, bold bright colors, primary colors, high saturation";

    // --- IPAdapter (character consistency for solo/main-character pages) ---
    public String ipAdapterFile = envOr("STORYBOOK_IPADAPTER_FILE", "ip-adapter-plus_sdxl_vit-h.safetensors");
    public String clipVisionFile = envOr("STORYBOOK_CLIP_VISION_FILE", "clip_vision_h.safetensors");
    /**
     * Tuned empirically: weight 0.8 / full duration reproduces the reference
     * image almost verbatim and ignores the page prompt's scene. Weight 0.35
     * with a short, delayed window (0.1-0.5) keeps the character's face/
     * colors/style recognizable while letting the prompt drive pose, setting,
     * and props.
     */
    public double ipAdapterWeight = Double.parseDouble(envOr("STORYBOOK_IPADAPTER_WEIGHT", "0.35"));
    public String ipAdapterWeightType = envOr("STORYBOOK_IPADAPTER_WEIGHT_TYPE", "linear");
    public double ipAdapterStartAt = Double.parseDouble(envOr("STORYBOOK_IPADAPTER_START_AT", "0.1"));
    public double ipAdapterEndAt = Double.parseDouble(envOr("STORYBOOK_IPADAPTER_END_AT", "0.5"));
    /**
     * Isolated-character generation (used for the multi-character scene compositor) has no complex
     * scene to balance prompt-adherence against - it's just "this character standing on a plain
     * backdrop" - so identity strength can be pushed higher than the solo full-scene weight above
     * without the earlier crowding-out problem. Used to fix an observed failure: the main character
     * rendered in the wrong color (gray instead of the reference's orange/tan) at weight 0.35.
     * Weight 0.65 reduced but didn't eliminate the failure (still saw one gray-instead-of-orange
     * draw in later testing) - pushed further to 0.85 with a near-full duration window, since an
     * isolated character portrait has essentially no scene content worth trading away for identity.
     */
    public double ipAdapterIsolatedWeight = Double.parseDouble(envOr("STORYBOOK_IPADAPTER_ISOLATED_WEIGHT", "0.85"));
    public double ipAdapterIsolatedStartAt = Double.parseDouble(envOr("STORYBOOK_IPADAPTER_ISOLATED_START_AT", "0.0"));
    public double ipAdapterIsolatedEndAt = Double.parseDouble(envOr("STORYBOOK_IPADAPTER_ISOLATED_END_AT", "0.9"));

    // --- Multi-character scene compositing (generate-separately-and-composite) ---
    public String ollamaBaseUrl = envOr("STORYBOOK_OLLAMA_URL", "http://localhost:11434");
    public String ollamaModel = envOr("STORYBOOK_OLLAMA_MODEL", "qwen2.5:14b");
    public String backgroundRemovalModel = envOr("STORYBOOK_BG_REMOVAL_FILE", "birefnet.safetensors");
    /** Negative expand value passed to GrowMask to shrink the cutout mask a few px, avoiding edge-fringe halos. */
    public int cutoutErodePx = Integer.parseInt(envOr("STORYBOOK_CUTOUT_ERODE_PX", "4"));
    /**
     * Faint background artifacts (a soft vignette/secondary-backdrop-color blob) get a broad
     * low-to-mid mask value from background removal, not a thin edge fringe - erosion alone barely
     * touches them. Contrast-stretching the mask (0 below the low threshold, 255 above the high
     * threshold, linear ramp between) drops those low-confidence regions while keeping a smooth
     * edge on the actual high-confidence character silhouette.
     */
    public int maskLowThreshold = Integer.parseInt(envOr("STORYBOOK_MASK_LOW_THRESHOLD", "110"));
    public int maskHighThreshold = Integer.parseInt(envOr("STORYBOOK_MASK_HIGH_THRESHOLD", "170"));
    /**
     * A soft vignette/glow behind the character (common with "plain background" alone) gets
     * pulled into the foreground mask by background removal. A two-tone studio backdrop was tried
     * first and was still unreliable - BiRefNet sometimes included a whole backdrop panel as
     * foreground (visible as a hard rectangular box in the final composite), not just a soft
     * fringe. Pure solid white is the standard, best-supported case for background-removal models
     * (the overwhelming majority of product/portrait segmentation training data), so it segments
     * more reliably than any custom multi-tone backdrop.
     */
    /**
     * The original wording opened with "(plain studio product photography backdrop)" to nudge
     * BiRefNet toward its best-supported segmentation case - but that phrase itself is a strong
     * photography/render cue that competes with "flat-vector" later in the same prompt, and
     * empirically won on secondary characters (which have no IPAdapter reference image to anchor
     * style against, unlike the main character): observed output was fully photorealistic nature
     * photography (depth-of-field, whiskers, a rock burrow scene) and airbrushed painterly renders
     * with volumetric fur shading, not flat 2D illustration. Reworded to lead with the same
     * flat-vector style phrase used successfully elsewhere (styleSuffix), drop the
     * photography/product framing entirely, and describe the white backdrop as a plain flat-color
     * fill instead - segmentation reliability comes from color solidity, not a photographic framing.
     */
    public String isolationSuffix =
        ", flat-vector children's book illustration style, flat cel-shaded coloring, thick clean "
      + "outlines, no fur texture, no realistic shading, no gradients, soft pastel color palette "
      + "only, pastel pink, pastel blue, pastel lavender, pastel peach, pastel mint, no vibrant or "
      + "saturated colors, not photorealistic, not a photo, not 3D, not a 3D render, not CGI, not a "
      + "digital painting, not an airbrushed illustration, "
      + "pure solid white flat-color background fill, no gradient, no vignette, no glow, no shadow, "
      + "no scenery, no grass, no plants, no props, full-body standing or sitting pose, isolated "
      + "character illustration";
    public String isolationNegativePrompt =
        "photorealistic, photo, realistic, 3D, 3D render, 3D rendered, CGI, digital painting, "
      + "airbrushed, realistic fur, detailed fur texture, glossy, shiny, glossy shading, volumetric "
      + "lighting, ambient occlusion, depth of field, bokeh, product photography, studio photography, "
      + "macro photography, gradient background, vignette, glow, shadow, scenery, grass, plants, "
      + "background objects, trees, texture, text, letters, watermark";
    /**
     * If a cutout mask covers more than this fraction of the canvas, background removal likely
     * grabbed the whole backdrop instead of just the character (the box-artifact failure mode) -
     * the generation is retried with a fresh seed rather than composited as-is.
     */
    public double maxPlausibleCutoutCoverage = Double.parseDouble(envOr("STORYBOOK_MAX_CUTOUT_COVERAGE", "0.85"));
    public int cutoutMaxRetries = Integer.parseInt(envOr("STORYBOOK_CUTOUT_MAX_RETRIES", "2"));
    public String backgroundOnlySuffix =
        ", empty scene with no animals, no people, no characters, flat-vector children's book "
      + "illustration style, soft pastel color palette only, no vibrant or saturated colors, "
      + "gentle warm light";
    public String backgroundOnlyNegativePrompt =
        "animals, people, characters, creatures, text, letters, watermark, photorealistic";

    // --- Page geometry (KDP 6x9in @ 300 DPI) ---
    public int dpi = 300;
    public int pageWidthPx = 6 * dpi;   // 1800
    public int pageHeightPx = 9 * dpi;  // 2700
    public double topBandFraction = 0.20;
    public double bottomBandFraction = 0.20;

    // --- Text styling (sizes are in pixels on the 1800x2700 canvas, i.e. already at 300 DPI scale) ---
    public String fontName = envOr("STORYBOOK_FONT", "Comic Sans MS");
    public int maxFontSizePx = 90;
    public int minFontSizePx = 36;
    public String textColorHex = "#3A2E2E";
    public String bandColorHex = "#FFF8ED";
    public int bandPaddingPx = 60;
    public int lineSpacingPx = 14;

    // --- Front cover (title + author drawn directly over the cover illustration) ---
    public String coverAuthorName = envOr("STORYBOOK_COVER_AUTHOR", "Storybook Kitchen");
    public int coverTitleMaxFontSizePx = 130;
    public int coverTitleMinFontSizePx = 60;
    public double coverTitleTopFraction = 0.05;
    public double coverTitleBandFraction = 0.18;
    public int coverAuthorFontSizePx = 54;
    public double coverAuthorBottomFraction = 0.08;
    public int coverTextPaddingPx = 90;
    public int coverShadowOffsetPx = 6;
    public String coverTitleColorHex = "#FFFFFF";
    public String coverShadowColorHex = "#000000";
    public int coverShadowAlpha = 160; // Color.decode doesn't support alpha in hex, so this is separate

    // --- Style guardrails appended to every image prompt ---
    public String styleSuffix =
        ", flat-vector children's book illustration style, soft pastel color palette only "
      + "(pastel pink, pastel blue, pastel lavender, pastel peach, pastel mint, pastel yellow), "
      + "no vibrant or saturated colors, gentle rounded shapes, simple uncluttered calm background, "
      + "low visual stimulation, no scary or intense imagery, no bright flashing colors, safe and "
      + "calming for a young child ages 3-5, no text, no words, no letters, no numbers in the image";

    // --- I/O ---
    public Path outputDir = Path.of("output");

    private static String envOr(String key, String fallback) {
        String value = System.getenv(key);
        return (value == null || value.isBlank()) ? fallback : value;
    }
}
