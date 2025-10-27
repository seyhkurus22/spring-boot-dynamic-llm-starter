package com.example.llmdyn.controller;

import com.example.llmdyn.llm.ChatGPTService;
import com.example.llmdyn.runtime.DynamicCodeExecutor;
import com.example.llmdyn.service.ProjectContextService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/experiments")
public class ExperimentController {

    private final ChatGPTService chatGPTService;
    private final DynamicCodeExecutor dynamicCodeExecutor;
    private final ProjectContextService projectContextService;

    @Value("${dynamic.compile.output:./generated-classes}")
    private String compileOutput;

    public ExperimentController(ChatGPTService chatGPTService, DynamicCodeExecutor dynamicCodeExecutor,
                                ProjectContextService projectContextService) {
        this.chatGPTService = chatGPTService;
        this.dynamicCodeExecutor = dynamicCodeExecutor;
        this.projectContextService = projectContextService;
    }

    @PostMapping("/run")
    public ResponseEntity<?> runExperiment(@RequestBody Map<String, String> body) throws Exception {
        String fullClassName = body.get("fullClassName");
        String prompt = body.get("prompt");

        // Get project context and enhance the prompt
        String projectContext = projectContextService.getProjectContext();
        String enhancedPrompt = "Project Context:\n" + projectContext +
                "\n\nUser Request:\n" + prompt +
                "\n\nIMPORTANT: " +
                "1. The class MUST be named exactly: " + fullClassName +
                "2. Return ONLY the raw Java code without any explanations, markdown formatting, or code blocks. " +
                "3. Do not include ```java or ``` markers. " +
                "4. Just provide the pure Java source code that can be directly compiled.";

        String llmResp = chatGPTService.callChatGPT(enhancedPrompt);
        String sourceCode = extractJavaCode(llmResp);
        String result = dynamicCodeExecutor.compileLoadAndRegister(fullClassName, sourceCode, Path.of(compileOutput));
        return ResponseEntity.ok(Map.of("result", result));
    }


    @PostMapping("/test")
    public ResponseEntity<?> testService(@RequestBody Map<String, Object> body) throws Exception {
        String fullClassName = (String) body.get("fullClassName");
        String methodName = (String) body.get("methodName");
        Object[] args = body.get("args") != null ?
                ((java.util.List<?>) body.get("args")).toArray() : new Object[0];
        Object expectedResult = body.get("expectedResult");

        Object actualResult = dynamicCodeExecutor.executeMethod(fullClassName, methodName, args);

        boolean success = expectedResult != null && expectedResult.equals(actualResult);

        return ResponseEntity.ok(Map.of(
                "success", success,
                "actualResult", actualResult,
                "expectedResult", expectedResult != null ? expectedResult : "not provided"
        ));
    }


    private String extractJavaCode(String response) {
        // Remove leading/trailing whitespace
        response = response.trim();

        // Try to extract from ```java blocks
        Pattern pattern = Pattern.compile("```java\\s*\\n(.*?)\\n```", Pattern.DOTALL);
        Matcher matcher = pattern.matcher(response);

        if (matcher.find()) {
            return matcher.group(1).trim();
        }

        // Try to extract from generic ``` blocks
        Pattern genericPattern = Pattern.compile("```\\s*\\n(.*?)\\n```", Pattern.DOTALL);
        Matcher genericMatcher = genericPattern.matcher(response);

        if (genericMatcher.find()) {
            return genericMatcher.group(1).trim();
        }

        // Return as-is if no code blocks found
        return response;
    }
}