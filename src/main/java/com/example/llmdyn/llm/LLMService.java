package com.example.llmdyn.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

@Service
public class LLMService {

    @Value("${llm.providers.ollama.base-url:http://localhost:11434}")
    private String ollamaBaseUrl;

    @Value("${llm.providers.ollama.model:deepseek-coder:6.7b}")
    private String model;

    @Value("${llm.providers.ollama.temperature:0.1}")
    private double temperature;

    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final ObjectMapper objectMapper = new ObjectMapper();

    public String callLLM(String prompt) throws Exception {
        String systemPrompt = "You are an expert Spring Boot developer. Provide clean, well-documented code.";
        String fullPrompt = systemPrompt + "\n\nUser: " + prompt;

        String payload = String.format(
                "{\"model\":\"%s\",\"prompt\":\"%s\",\"stream\":false,\"options\":{\"temperature\":%.1f}}",
                model, escapeJson(fullPrompt), temperature
        );

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(ollamaBaseUrl + "/api/generate"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();

        HttpResponse<String> resp = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        // Parse Ollama response
        JsonNode responseNode = objectMapper.readTree(resp.body());
        return responseNode.get("response").asText();
    }

    private String escapeJson(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }
}