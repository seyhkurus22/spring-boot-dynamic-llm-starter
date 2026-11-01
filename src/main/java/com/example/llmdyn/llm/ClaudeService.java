package com.example.llmdyn.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

@Service("claude")
public class ClaudeService implements LLMService {

    private static final String ANTHROPIC_VERSION = "2023-06-01";

    @Value("${llm.providers.claude.api-key}")
    private String apiKey;

    @Value("${llm.providers.claude.base-url:https://api.anthropic.com/v1}")
    private String baseUrl;

    @Value("${llm.providers.claude.model:claude-sonnet-5-5}")
    private String model;

    // Claude Sonnet 5.5 and newer reject a non-default temperature, so it is only sent when configured
    @Value("${llm.providers.claude.temperature:#{null}}")
    private Double temperature;

    // Includes the model's thinking tokens, so keep it well above the expected code length
    @Value("${llm.providers.claude.max-tokens:16000}")
    private int maxTokens;

    // low | medium | high | xhigh | max; sent as output_config.effort only when configured (model default otherwise)
    @Value("${llm.providers.claude.effort:#{null}}")
    private String effort;

    @Value("${llm.providers.claude.timeout-seconds:300}")
    private long timeoutSeconds;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public String call(String prompt) throws Exception {
        return callClaude(prompt);
    }

    public String callClaude(String prompt) throws Exception {
        String systemPrompt = "You are an expert Spring Boot developer. Provide clean, well-documented code.";

        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("model", model);
        if (temperature != null) {
            payload.put("temperature", temperature);
        }
        payload.put("max_tokens", maxTokens);
        if (effort != null && !effort.isBlank()) {
            payload.putObject("output_config").put("effort", effort.trim());
        }
        payload.put("system", systemPrompt);

        ArrayNode messages = payload.putArray("messages");
        ObjectNode userMessage = messages.addObject();
        userMessage.put("role", "user");
        userMessage.put("content", prompt);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/messages"))
                .header("Content-Type", "application/json")
                .header("x-api-key", apiKey)
                .header("anthropic-version", ANTHROPIC_VERSION)
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                .build();

        HttpResponse<String> resp = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        if (resp.statusCode() != 200) {
            throw new RuntimeException("Claude API error (status " + resp.statusCode() + "): " + resp.body());
        }

        JsonNode responseNode = objectMapper.readTree(resp.body());

        if (responseNode.has("error")) {
            String errorMessage = responseNode.get("error").has("message")
                    ? responseNode.get("error").get("message").asText()
                    : "Unknown error";
            throw new RuntimeException("Claude API error: " + errorMessage);
        }

        // A truncated or refused answer must not be scored as if it were the model's code
        String stopReason = responseNode.path("stop_reason").asText();
        if ("max_tokens".equals(stopReason)) {
            throw new RuntimeException("Claude response hit max_tokens (" + maxTokens
                    + ") before finishing; raise llm.providers.claude.max-tokens");
        }
        if ("refusal".equals(stopReason)) {
            throw new RuntimeException("Claude declined the request: " + responseNode.path("stop_details"));
        }

        // Response structure: { "content": [ { "type": "thinking", ... }, { "type": "text", "text": "..." } ] }
        JsonNode content = responseNode.get("content");
        if (content == null || !content.isArray() || content.isEmpty()) {
            throw new RuntimeException("Unexpected Claude API response — missing content array: " + resp.body());
        }

        StringBuilder text = new StringBuilder();
        for (JsonNode block : content) {
            if ("text".equals(block.path("type").asText())) {
                text.append(block.path("text").asText());
            }
        }
        if (text.length() > 0) {
            return text.toString();
        }

        throw new RuntimeException("Unexpected Claude API response — no text block found: " + resp.body());
    }
}