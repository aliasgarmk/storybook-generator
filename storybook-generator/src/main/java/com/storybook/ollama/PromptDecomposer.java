package com.storybook.ollama;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.storybook.config.AppConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Splits a multi-character page's single image prompt into a background
 * description and one standalone description per character, via a local
 * Ollama model. This lets each character be generated in isolation (for a
 * clean cutout) while still reflecting that page's specific appearance/pose
 * details, rather than falling back to generic per-species templates.
 */
public class PromptDecomposer {

    private static final Logger log = LoggerFactory.getLogger(PromptDecomposer.class);
    private static final int MAX_RETRIES = 2;

    private final AppConfig config;
    private final HttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();

    public PromptDecomposer(AppConfig config) {
        this.config = config;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    public record Decomposition(String background, Map<String, String> characters) {
    }

    /**
     * Retries on failure: Ollama occasionally returns truncated JSON (hits its token limit
     * mid-string before closing a value), which surfaces as a Jackson parse error. A fresh
     * request usually succeeds since generation length varies run to run.
     */
    public Decomposition decompose(String pageImagePrompt, Collection<String> characterTypes) throws IOException, InterruptedException {
        String instruction = buildInstruction(pageImagePrompt, characterTypes);

        IOException lastError = null;
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                return requestDecomposition(instruction);
            } catch (IOException e) {
                lastError = e;
                log.warn("Ollama decomposition failed (attempt {}/{}): {}",
                    attempt + 1, MAX_RETRIES + 1, e.getMessage());
            }
        }
        throw lastError;
    }

    private Decomposition requestDecomposition(String instruction) throws IOException, InterruptedException {
        ObjectNode payload = mapper.createObjectNode();
        payload.put("model", config.ollamaModel);
        payload.put("format", "json");
        payload.put("stream", false);
        payload.put("prompt", instruction);
        // Without an explicit cap Ollama falls back to a small default that can truncate the JSON
        // mid-string on pages with several characters, corrupting the response - 700 is generous
        // headroom for a background sentence plus a few character descriptions.
        payload.putObject("options").put("num_predict", 700);

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(config.ollamaBaseUrl + "/api/generate"))
            .timeout(Duration.ofSeconds(60))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(payload)))
            .build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("Ollama request failed (HTTP " + response.statusCode() + "): " + response.body());
        }

        JsonNode outer = mapper.readTree(response.body());
        String innerJson = outer.path("response").asText();

        JsonNode inner;
        try {
            inner = mapper.readTree(innerJson);
        } catch (JsonProcessingException e) {
            throw new IOException("Ollama returned malformed/truncated JSON: " + innerJson, e);
        }

        String background = inner.path("background").asText("");
        Map<String, String> characters = new LinkedHashMap<>();
        JsonNode charactersNode = inner.path("characters");
        charactersNode.fieldNames().forEachRemaining(name -> characters.put(name, charactersNode.get(name).asText("")));

        if (background.isBlank() || characters.isEmpty()) {
            throw new IOException("Ollama returned an incomplete decomposition: " + innerJson);
        }
        return new Decomposition(background, characters);
    }

    private String buildInstruction(String pageImagePrompt, Collection<String> characterTypes) {
        return "You are decomposing a children's book illustration prompt into separate parts for a "
            + "two-stage generation pipeline (each character will be illustrated separately, then "
            + "composited onto a background).\n\n"
            + "Original prompt: \"" + pageImagePrompt + "\"\n\n"
            + "Known character types present in this prompt: " + String.join(", ", characterTypes) + "\n\n"
            + "Output strict JSON with this exact shape:\n"
            + "{\n"
            + "  \"background\": \"a description of ONLY the setting/scene - no animals or characters mentioned at all\",\n"
            + "  \"characters\": {\n"
            + "    \"<character type>\": \"a standalone visual description of just that character - its "
            + "appearance, pose, expression - no other animals mentioned\"\n"
            + "    ... one entry per known character type listed above ...\n"
            + "  }\n"
            + "}";
    }
}
