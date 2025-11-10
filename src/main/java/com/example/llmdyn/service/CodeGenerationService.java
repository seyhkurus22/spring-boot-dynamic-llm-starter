package com.example.llmdyn.service;

import com.example.llmdyn.llm.ChatGPTService;
import com.example.llmdyn.runtime.DynamicCodeExecutor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class CodeGenerationService {

    private final ChatGPTService chatGPTService;
    private final DynamicCodeExecutor dynamicCodeExecutor;
    private final ProjectContextService projectContextService;

    @Value("${dynamic.compile.output:./generated-classes}")
    private String compileOutput;

    public CodeGenerationService(ChatGPTService chatGPTService,
                                 DynamicCodeExecutor dynamicCodeExecutor,
                                 ProjectContextService projectContextService) {
        this.chatGPTService = chatGPTService;
        this.dynamicCodeExecutor = dynamicCodeExecutor;
        this.projectContextService = projectContextService;
    }

    public String generateAndCompile(String fullClassName, String prompt) throws Exception {
        String projectContext = projectContextService.getOptimizedProjectContext();
        String enhancedPrompt = "Project Context:\n" + projectContext +
                "\n\nUser Request:\n" + prompt +
                "\n\nIMPORTANT: " +
                "1. The class MUST be named exactly: " + fullClassName +
                "2. Return ONLY the raw Java code without any explanations, markdown formatting, or code blocks. " +
                "3. Do not include ```java or ``` markers. " +
                "4. Just provide the pure Java source code that can be directly compiled.";

        String llmResponse = chatGPTService.callChatGPT(enhancedPrompt);
        String sourceCode = extractJavaCode(llmResponse);

        return dynamicCodeExecutor.compileLoadAndRegister(
                fullClassName,
                sourceCode,
                Path.of(compileOutput)
        );
    }

    private String extractJavaCode(String response) {
        response = response.trim();

        Pattern pattern = Pattern.compile("```java\\s*\\n(.*?)\\n```", Pattern.DOTALL);
        Matcher matcher = pattern.matcher(response);

        if (matcher.find()) {
            return matcher.group(1).trim();
        }

        Pattern genericPattern = Pattern.compile("```\\s*\\n(.*?)\\n```", Pattern.DOTALL);
        Matcher genericMatcher = genericPattern.matcher(response);

        if (genericMatcher.find()) {
            return genericMatcher.group(1).trim();
        }

        return response;
    }
}