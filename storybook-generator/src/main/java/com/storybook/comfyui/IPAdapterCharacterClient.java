package com.storybook.comfyui;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.storybook.config.AppConfig;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Generates illustrations conditioned on a per-story character reference
 * image via IPAdapter (checkpoint + LoadImage + IPAdapterModelLoader +
 * CLIPVisionLoader + IPAdapterAdvanced -> KSampler -> VAEDecode -> SaveImage).
 *
 * Only suitable for solo/main-character pages: IPAdapter's reference
 * conditioning is a global image embedding, so it strongly biases the whole
 * frame toward the reference character and struggles to render a second,
 * visually distinct character in the same scene (confirmed empirically -
 * see README). Multi-character pages should use {@link ComfyUiImageClient}
 * instead.
 */
public class IPAdapterCharacterClient {

    private static final String SAVE_IMAGE_NODE_ID = "11";

    private final AppConfig config;
    private final ComfyUiHttp http;

    public IPAdapterCharacterClient(AppConfig config) {
        this.config = config;
        this.http = new ComfyUiHttp(config);
    }

    /** Uploads a reference image to ComfyUI and returns the filename to pass to {@link #generateIllustration}. */
    public String uploadReference(BufferedImage referenceImage, String suggestedFilename) throws IOException, InterruptedException {
        return http.uploadImage(referenceImage, suggestedFilename);
    }

    public BufferedImage generateIllustration(String referenceFilename, String prompt) throws IOException, InterruptedException {
        long seed = config.seed >= 0 ? config.seed : ThreadLocalRandom.current().nextLong(0, Long.MAX_VALUE);
        ObjectNode workflow = buildWorkflow(referenceFilename, prompt, config.negativePrompt, seed,
            config.ipAdapterWeight, config.ipAdapterStartAt, config.ipAdapterEndAt);
        return http.submitAndFetch(workflow, SAVE_IMAGE_NODE_ID);
    }

    /**
     * Generates the main character in isolation, still conditioned on its
     * reference image for consistency (caller should append
     * {@code config.isolationSuffix} to the prompt), and cuts it out with
     * background removal for compositing onto a separately generated
     * background alongside other characters. Uses a higher IPAdapter weight
     * than the full-scene path: there's no complex scene to balance prompt
     * adherence against here, just "this character on a plain backdrop", so
     * identity can be pushed harder without the crowding-out problem seen in
     * full narrative scenes.
     */
    public ComfyUiHttp.ImageWithMask generateIsolatedCharacter(String referenceFilename, String prompt) throws IOException, InterruptedException {
        long seed = config.seed >= 0 ? config.seed : ThreadLocalRandom.current().nextLong(0, Long.MAX_VALUE);
        String negative = config.negativePrompt + ", " + config.isolationNegativePrompt;
        ObjectNode workflow = buildWorkflow(referenceFilename, prompt, negative, seed,
            config.ipAdapterIsolatedWeight, config.ipAdapterIsolatedStartAt, config.ipAdapterIsolatedEndAt);
        String maskNodeId = http.appendCutoutNodes(workflow, http.ref("10", 0), config.backgroundRemovalModel, config.cutoutErodePx);
        return http.submitAndFetchWithMask(workflow, SAVE_IMAGE_NODE_ID, maskNodeId);
    }

    private ObjectNode buildWorkflow(
        String referenceFilename, String positivePrompt, String negativePrompt, long seed,
        double ipAdapterWeight, double ipAdapterStartAt, double ipAdapterEndAt
    ) {
        ObjectNode checkpoint = http.newNode("CheckpointLoaderSimple");
        checkpoint.putObject("inputs").put("ckpt_name", config.checkpointName);

        ObjectNode loadImage = http.newNode("LoadImage");
        loadImage.putObject("inputs").put("image", referenceFilename);

        ObjectNode ipAdapterModel = http.newNode("IPAdapterModelLoader");
        ipAdapterModel.putObject("inputs").put("ipadapter_file", config.ipAdapterFile);

        ObjectNode clipVision = http.newNode("CLIPVisionLoader");
        clipVision.putObject("inputs").put("clip_name", config.clipVisionFile);

        ObjectNode ipAdapterApply = http.newNode("IPAdapterAdvanced");
        ObjectNode applyInputs = ipAdapterApply.putObject("inputs");
        applyInputs.set("model", http.ref("1", 0));
        applyInputs.set("ipadapter", http.ref("3", 0));
        applyInputs.set("image", http.ref("2", 0));
        applyInputs.set("clip_vision", http.ref("4", 0));
        applyInputs.put("weight", ipAdapterWeight);
        applyInputs.put("weight_type", config.ipAdapterWeightType);
        applyInputs.put("combine_embeds", "concat");
        applyInputs.put("start_at", ipAdapterStartAt);
        applyInputs.put("end_at", ipAdapterEndAt);
        applyInputs.put("embeds_scaling", "V only");

        ObjectNode positive = http.newNode("CLIPTextEncode");
        ObjectNode positiveInputs = positive.putObject("inputs");
        positiveInputs.put("text", positivePrompt);
        positiveInputs.set("clip", http.ref("1", 1));

        ObjectNode negative = http.newNode("CLIPTextEncode");
        ObjectNode negativeInputs = negative.putObject("inputs");
        negativeInputs.put("text", negativePrompt);
        negativeInputs.set("clip", http.ref("1", 1));

        ObjectNode latent = http.newNode("EmptyLatentImage");
        ObjectNode latentInputs = latent.putObject("inputs");
        latentInputs.put("width", config.genWidth);
        latentInputs.put("height", config.genHeight);
        latentInputs.put("batch_size", 1);

        ObjectNode sampler = http.newNode("KSampler");
        ObjectNode samplerInputs = sampler.putObject("inputs");
        samplerInputs.put("seed", seed);
        samplerInputs.put("steps", config.steps);
        samplerInputs.put("cfg", config.cfgScale);
        samplerInputs.put("sampler_name", config.samplerName);
        samplerInputs.put("scheduler", config.scheduler);
        samplerInputs.put("denoise", 1.0);
        samplerInputs.set("model", http.ref("5", 0));
        samplerInputs.set("positive", http.ref("6", 0));
        samplerInputs.set("negative", http.ref("7", 0));
        samplerInputs.set("latent_image", http.ref("8", 0));

        ObjectNode vaeDecode = http.newNode("VAEDecode");
        ObjectNode vaeInputs = vaeDecode.putObject("inputs");
        vaeInputs.set("samples", http.ref("9", 0));
        vaeInputs.set("vae", http.ref("1", 2));

        ObjectNode saveImage = http.newNode("SaveImage");
        ObjectNode saveInputs = saveImage.putObject("inputs");
        saveInputs.set("images", http.ref("10", 0));
        saveInputs.put("filename_prefix", "storybook_char");

        ObjectNode workflow = http.mapper().createObjectNode();
        workflow.set("1", checkpoint);
        workflow.set("2", loadImage);
        workflow.set("3", ipAdapterModel);
        workflow.set("4", clipVision);
        workflow.set("5", ipAdapterApply);
        workflow.set("6", positive);
        workflow.set("7", negative);
        workflow.set("8", latent);
        workflow.set("9", sampler);
        workflow.set("10", vaeDecode);
        workflow.set(SAVE_IMAGE_NODE_ID, saveImage);
        return workflow;
    }
}
