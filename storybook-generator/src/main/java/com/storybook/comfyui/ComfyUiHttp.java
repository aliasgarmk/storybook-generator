package com.storybook.comfyui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.storybook.config.AppConfig;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

/**
 * Shared submit/poll/fetch/upload plumbing for talking to a local ComfyUI
 * instance's HTTP API. Individual clients (plain SDXL, IPAdapter) build their
 * own node graphs and hand them to {@link #submitAndFetch}.
 */
public class ComfyUiHttp {

    private static final int POLL_INTERVAL_MS = 1000;
    private static final int MAX_POLL_ATTEMPTS = 180; // 3 minutes

    private final AppConfig config;
    private final HttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();
    private final String clientId = UUID.randomUUID().toString();

    ComfyUiHttp(AppConfig config) {
        this.config = config;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    ObjectMapper mapper() {
        return mapper;
    }

    ObjectNode newNode(String classType) {
        ObjectNode node = mapper.createObjectNode();
        node.put("class_type", classType);
        return node;
    }

    ArrayNode ref(String nodeId, int outputIndex) {
        ArrayNode arr = mapper.createArrayNode();
        arr.add(nodeId);
        arr.add(outputIndex);
        return arr;
    }

    /** Submits the workflow, waits for it to finish, and fetches the image produced by the given SaveImage node id. */
    BufferedImage submitAndFetch(ObjectNode workflow, String saveImageNodeId) throws IOException, InterruptedException {
        JsonNode outputs = submitAndPollOutputs(workflow, java.util.List.of(saveImageNodeId));
        return fetchOutputImage(outputs, saveImageNodeId);
    }

    /** Like {@link #submitAndFetch} but also fetches a second image (e.g. a mask converted via MaskToImage). */
    ImageWithMask submitAndFetchWithMask(ObjectNode workflow, String saveImageNodeId, String maskSaveNodeId) throws IOException, InterruptedException {
        JsonNode outputs = submitAndPollOutputs(workflow, java.util.List.of(saveImageNodeId, maskSaveNodeId));
        BufferedImage image = fetchOutputImage(outputs, saveImageNodeId);
        BufferedImage mask = fetchOutputImage(outputs, maskSaveNodeId);
        return new ImageWithMask(image, mask);
    }

    public record ImageWithMask(BufferedImage image, BufferedImage mask) {
    }

    /**
     * Appends background-removal nodes (LoadBackgroundRemovalModel -> RemoveBackground -> GrowMask
     * -> MaskToImage -> SaveImage) to a workflow, cutting out the image produced by {@code imageRef}.
     * Uses fixed high node ids (90-94) to avoid colliding with a client's own small numeric ids.
     * Returns the SaveImage node id the resulting mask-as-image can be fetched from.
     */
    String appendCutoutNodes(ObjectNode workflow, ArrayNode imageRef, String bgRemovalModelFile, int erodePx) {
        ObjectNode loader = newNode("LoadBackgroundRemovalModel");
        loader.putObject("inputs").put("bg_removal_name", bgRemovalModelFile);

        ObjectNode removeBg = newNode("RemoveBackground");
        ObjectNode removeBgInputs = removeBg.putObject("inputs");
        removeBgInputs.set("bg_removal_model", ref("90", 0));
        removeBgInputs.set("image", imageRef);

        ObjectNode grow = newNode("GrowMask");
        ObjectNode growInputs = grow.putObject("inputs");
        growInputs.set("mask", ref("91", 0));
        growInputs.put("expand", -Math.abs(erodePx));
        growInputs.put("tapered_corners", true);

        ObjectNode maskToImage = newNode("MaskToImage");
        maskToImage.putObject("inputs").set("mask", ref("92", 0));

        ObjectNode saveMask = newNode("SaveImage");
        ObjectNode saveMaskInputs = saveMask.putObject("inputs");
        saveMaskInputs.set("images", ref("93", 0));
        saveMaskInputs.put("filename_prefix", "storybook_mask");

        workflow.set("90", loader);
        workflow.set("91", removeBg);
        workflow.set("92", grow);
        workflow.set("93", maskToImage);
        workflow.set("94", saveMask);
        return "94";
    }

    private JsonNode submitAndPollOutputs(ObjectNode workflow, java.util.List<String> requiredNodeIds) throws IOException, InterruptedException {
        ObjectNode payload = mapper.createObjectNode();
        payload.set("prompt", workflow);
        payload.put("client_id", clientId);

        HttpRequest submit = HttpRequest.newBuilder()
            .uri(URI.create(config.comfyUiBaseUrl + "/prompt"))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(payload)))
            .build();

        HttpResponse<String> submitResponse = http.send(submit, HttpResponse.BodyHandlers.ofString());
        if (submitResponse.statusCode() != 200) {
            throw new IOException("ComfyUI rejected the workflow (HTTP " + submitResponse.statusCode()
                + "): " + submitResponse.body());
        }

        JsonNode submitJson = mapper.readTree(submitResponse.body());
        JsonNode nodeErrors = submitJson.get("node_errors");
        if (nodeErrors != null && nodeErrors.size() > 0) {
            throw new IOException("ComfyUI workflow has node errors: " + nodeErrors);
        }
        String promptId = submitJson.get("prompt_id").asText();

        return pollForOutputs(promptId, requiredNodeIds);
    }

    private JsonNode pollForOutputs(String promptId, java.util.List<String> requiredNodeIds) throws IOException, InterruptedException {
        for (int attempt = 0; attempt < MAX_POLL_ATTEMPTS; attempt++) {
            Thread.sleep(POLL_INTERVAL_MS);

            HttpRequest historyRequest = HttpRequest.newBuilder()
                .uri(URI.create(config.comfyUiBaseUrl + "/history/" + promptId))
                .timeout(Duration.ofSeconds(30))
                .GET()
                .build();
            HttpResponse<String> historyResponse = http.send(historyRequest, HttpResponse.BodyHandlers.ofString());
            if (historyResponse.statusCode() != 200) {
                continue;
            }

            JsonNode history = mapper.readTree(historyResponse.body());
            JsonNode entry = history.get(promptId);
            if (entry == null) {
                continue;
            }

            JsonNode statusNode = entry.get("status");
            if (statusNode != null && "error".equalsIgnoreCase(statusNode.path("status_str").asText())) {
                throw new IOException("ComfyUI reported an error for prompt " + promptId + ": " + statusNode);
            }

            JsonNode outputs = entry.path("outputs");
            boolean allPresent = requiredNodeIds.stream().allMatch(id -> {
                JsonNode images = outputs.path(id).path("images");
                return images.isArray() && images.size() > 0;
            });
            if (allPresent) {
                return outputs;
            }
        }
        throw new IOException("Timed out waiting for ComfyUI to finish prompt " + promptId);
    }

    private BufferedImage fetchOutputImage(JsonNode outputs, String saveImageNodeId) throws IOException, InterruptedException {
        JsonNode images = outputs.path(saveImageNodeId).path("images");
        if (!images.isArray() || images.size() == 0) {
            throw new IOException("ComfyUI output for node " + saveImageNodeId + " had no images: " + outputs);
        }
        JsonNode image = images.get(0);
        return fetchImage(
            image.get("filename").asText(),
            image.path("subfolder").asText(""),
            image.path("type").asText("output"));
    }

    private BufferedImage fetchImage(String filename, String subfolder, String type) throws IOException, InterruptedException {
        String query = "filename=" + URLEncoder.encode(filename, StandardCharsets.UTF_8)
            + "&subfolder=" + URLEncoder.encode(subfolder, StandardCharsets.UTF_8)
            + "&type=" + URLEncoder.encode(type, StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(config.comfyUiBaseUrl + "/view?" + query))
            .timeout(Duration.ofSeconds(60))
            .GET()
            .build();
        HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) {
            throw new IOException("Failed to fetch generated image from ComfyUI (HTTP " + response.statusCode() + ")");
        }
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(response.body()));
        if (image == null) {
            throw new IOException("Could not decode image returned by ComfyUI");
        }
        return image;
    }

    /** Uploads an image into ComfyUI's input folder so a LoadImage node can reference it by filename. */
    String uploadImage(BufferedImage image, String filename) throws IOException, InterruptedException {
        String boundary = "StorybookBoundary" + UUID.randomUUID();
        ByteArrayOutputStream pngBytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", pngBytes);

        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(("--" + boundary + "\r\n"
            + "Content-Disposition: form-data; name=\"image\"; filename=\"" + filename + "\"\r\n"
            + "Content-Type: image/png\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(pngBytes.toByteArray());
        body.write(("\r\n--" + boundary + "\r\n"
            + "Content-Disposition: form-data; name=\"type\"\r\n\r\ninput\r\n"
            + "--" + boundary + "\r\n"
            + "Content-Disposition: form-data; name=\"overwrite\"\r\n\r\ntrue\r\n"
            + "--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(config.comfyUiBaseUrl + "/upload/image"))
            .timeout(Duration.ofSeconds(60))
            .header("Content-Type", "multipart/form-data; boundary=" + boundary)
            .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
            .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("Failed to upload reference image to ComfyUI (HTTP " + response.statusCode()
                + "): " + response.body());
        }
        JsonNode json = mapper.readTree(response.body());
        return json.get("name").asText();
    }
}
