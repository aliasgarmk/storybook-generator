package com.storybook.comfyui;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.storybook.config.AppConfig;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Generates illustrations via a plain SDXL txt2img workflow (checkpoint ->
 * positive/negative CLIP encode -> KSampler -> VAEDecode -> SaveImage), with
 * no reference-image conditioning. Used for multi-character pages and for
 * generating each story's character reference image.
 */
public class ComfyUiImageClient {

    private static final String SAVE_IMAGE_NODE_ID = "9";

    private final AppConfig config;
    private final ComfyUiHttp http;

    public ComfyUiImageClient(AppConfig config) {
        this.config = config;
        this.http = new ComfyUiHttp(config);
    }

    public BufferedImage generateIllustration(String prompt) throws IOException, InterruptedException {
        return generateIllustration(prompt, config.genWidth, config.genHeight);
    }

    public BufferedImage generateIllustration(String prompt, int width, int height) throws IOException, InterruptedException {
        long seed = config.seed >= 0 ? config.seed : ThreadLocalRandom.current().nextLong(0, Long.MAX_VALUE);
        ObjectNode workflow = buildWorkflow(prompt, config.negativePrompt, seed, width, height);
        return http.submitAndFetch(workflow, SAVE_IMAGE_NODE_ID);
    }

    /** Generates a scene background with no characters in it (caller should append config.backgroundOnlySuffix to the prompt). */
    public BufferedImage generateBackgroundOnly(String prompt, int width, int height) throws IOException, InterruptedException {
        long seed = config.seed >= 0 ? config.seed : ThreadLocalRandom.current().nextLong(0, Long.MAX_VALUE);
        String negative = config.negativePrompt + ", " + config.backgroundOnlyNegativePrompt;
        ObjectNode workflow = buildWorkflow(prompt, negative, seed, width, height);
        return http.submitAndFetch(workflow, SAVE_IMAGE_NODE_ID);
    }

    /**
     * Generates a single character in isolation (caller should append
     * {@code config.isolationSuffix} to the prompt) and cuts it out with
     * background removal, returning both the raw image and its alpha mask
     * for compositing onto a separately generated background.
     */
    public ComfyUiHttp.ImageWithMask generateIsolatedCharacter(String prompt, int width, int height) throws IOException, InterruptedException {
        long seed = config.seed >= 0 ? config.seed : ThreadLocalRandom.current().nextLong(0, Long.MAX_VALUE);
        String negative = config.negativePrompt + ", " + config.isolationNegativePrompt;
        ObjectNode workflow = buildWorkflow(prompt, negative, seed, width, height);
        String maskNodeId = http.appendCutoutNodes(workflow, http.ref("8", 0), config.backgroundRemovalModel, config.cutoutErodePx);
        return http.submitAndFetchWithMask(workflow, SAVE_IMAGE_NODE_ID, maskNodeId);
    }

    private ObjectNode buildWorkflow(String positivePrompt, String negativePrompt, long seed, int width, int height) {
        ObjectNode checkpoint = http.newNode("CheckpointLoaderSimple");
        checkpoint.putObject("inputs").put("ckpt_name", config.checkpointName);

        ObjectNode latent = http.newNode("EmptyLatentImage");
        ObjectNode latentInputs = latent.putObject("inputs");
        latentInputs.put("width", width);
        latentInputs.put("height", height);
        latentInputs.put("batch_size", 1);

        ObjectNode positive = http.newNode("CLIPTextEncode");
        ObjectNode positiveInputs = positive.putObject("inputs");
        positiveInputs.put("text", positivePrompt);
        positiveInputs.set("clip", http.ref("4", 1));

        ObjectNode negative = http.newNode("CLIPTextEncode");
        ObjectNode negativeInputs = negative.putObject("inputs");
        negativeInputs.put("text", negativePrompt);
        negativeInputs.set("clip", http.ref("4", 1));

        ObjectNode sampler = http.newNode("KSampler");
        ObjectNode samplerInputs = sampler.putObject("inputs");
        samplerInputs.put("seed", seed);
        samplerInputs.put("steps", config.steps);
        samplerInputs.put("cfg", config.cfgScale);
        samplerInputs.put("sampler_name", config.samplerName);
        samplerInputs.put("scheduler", config.scheduler);
        samplerInputs.put("denoise", 1.0);
        samplerInputs.set("model", http.ref("4", 0));
        samplerInputs.set("positive", http.ref("6", 0));
        samplerInputs.set("negative", http.ref("7", 0));
        samplerInputs.set("latent_image", http.ref("5", 0));

        ObjectNode vaeDecode = http.newNode("VAEDecode");
        ObjectNode vaeInputs = vaeDecode.putObject("inputs");
        vaeInputs.set("samples", http.ref("3", 0));
        vaeInputs.set("vae", http.ref("4", 2));

        ObjectNode saveImage = http.newNode("SaveImage");
        ObjectNode saveInputs = saveImage.putObject("inputs");
        saveInputs.set("images", http.ref("8", 0));
        saveInputs.put("filename_prefix", "storybook");

        ObjectNode workflow = http.mapper().createObjectNode();
        workflow.set("4", checkpoint);
        workflow.set("5", latent);
        workflow.set("6", positive);
        workflow.set("7", negative);
        workflow.set("3", sampler);
        workflow.set("8", vaeDecode);
        workflow.set(SAVE_IMAGE_NODE_ID, saveImage);
        return workflow;
    }
}
