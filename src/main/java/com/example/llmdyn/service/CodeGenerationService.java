package com.example.llmdyn.service;

import com.example.llmdyn.llm.LLMServiceFactory;
import com.example.llmdyn.model.PromptProfile;
import com.example.llmdyn.model.TestCase;
import com.example.llmdyn.runtime.DynamicCodeExecutor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class CodeGenerationService {

    private final LLMServiceFactory llmServiceFactory;
    private final DynamicCodeExecutor dynamicCodeExecutor;
    private final ProjectContextService projectContextService;
    private final ThreadLocal<String> lastGeneratedSource = new ThreadLocal<>();

    @Value("${dynamic.compile.output:./generated-classes}")
    private String compileOutput;

    public CodeGenerationService(LLMServiceFactory llmServiceFactory,
                                 DynamicCodeExecutor dynamicCodeExecutor,
                                 ProjectContextService projectContextService) {
        this.llmServiceFactory = llmServiceFactory;
        this.dynamicCodeExecutor = dynamicCodeExecutor;
        this.projectContextService = projectContextService;
    }

    public String generateAndCompile(String fullClassName, String prompt, List<TestCase.TestScenario> testCases) throws Exception {
        return generateAndCompile(fullClassName, prompt, testCases, PromptProfile.ENHANCED, true);
    }

    public String generateAndCompile(String fullClassName,
                                     String prompt,
                                     List<TestCase.TestScenario> testCases,
                                     PromptProfile promptProfile,
                                     boolean includeProjectContext) throws Exception {
        return generateAndCompile(fullClassName, prompt, testCases, promptProfile, includeProjectContext, null);
    }

    public String generateAndCompile(String fullClassName,
                                     String prompt,
                                     List<TestCase.TestScenario> testCases,
                                     PromptProfile promptProfile,
                                     boolean includeProjectContext,
                                     String runLabel) throws Exception {
        PromptProfile effectiveProfile = promptProfile == null ? PromptProfile.ENHANCED : promptProfile;
        String projectContext = includeProjectContext ? projectContextService.getOptimizedProjectContext() : "";

        String methodNames = "";
        if (testCases != null && !testCases.isEmpty()) {
            methodNames = testCases.stream()
                    .map(TestCase.TestScenario::getMethodName)
                    .distinct()
                    .collect(Collectors.joining(", "));
        }

        String finalPrompt = effectiveProfile == PromptProfile.SIMPLE
                ? buildSimplePrompt(projectContext, prompt, fullClassName, methodNames)
                : buildEnhancedPrompt(projectContext, prompt, fullClassName, methodNames);

        String llmResponse = llmServiceFactory.getService().call(finalPrompt);
        String sourceCode = extractJavaCode(llmResponse);
        validateExtractedJavaSource(sourceCode);
        lastGeneratedSource.set(sourceCode);

        return dynamicCodeExecutor.compileLoadAndRegister(
                fullClassName,
                sourceCode,
                Path.of(compileOutput),
                runLabel
        );
    }

    public String getLastGeneratedSource() {
        return lastGeneratedSource.get();
    }

    public void clearLastGeneratedSource() {
        lastGeneratedSource.remove();
    }

    private String buildEnhancedPrompt(String projectContext,
                                       String prompt,
                                       String fullClassName,
                                       String methodNames) {
        String contextPrefix = projectContext == null || projectContext.isBlank()
                ? ""
                : "Project Context:\n" + projectContext + "\n\n";

        return contextPrefix + "User Request:\n" + prompt +
                "\n\nIMPORTANT: " +
                "1. The class MUST be named exactly: " + fullClassName +
                "\n2. For JPA entities, repositories, services, and controllers:" +
                "\n   - Entity must have @Entity, @Table, @Id, @GeneratedValue annotations" +
                "\n   - Repository must extend JpaRepository" +
                "\n   - Service must be annotated with @Service and have @Transactional methods" +
                "\n   - Service methods should accept/return entity objects or DTOs" +
                (!methodNames.isEmpty() ? "\n   - Required method names: " + methodNames : "") +
                "\n3. Return ONLY the raw Java code without any explanations, markdown formatting, or code blocks." +
                "\n4. Do not include ```java or ``` markers." +
                "\n5. Just provide the pure Java source code that can be directly compiled.";
    }

    private String buildSimplePrompt(String projectContext,
                                     String prompt,
                                     String fullClassName,
                                     String methodNames) {
        String contextPrefix = projectContext == null || projectContext.isBlank()
                ? ""
                : "Project Context:\n" + projectContext + "\n\n";

        return contextPrefix +
                "Task:\n" + prompt +
                "\n\nClass name: " + fullClassName +
                (!methodNames.isEmpty() ? "\nRequired method names: " + methodNames : "") +
                "\nReturn Java code only.";
    }

    private String extractJavaCode(String response) {
        response = response.trim();

        Pattern pattern = Pattern.compile("```java\\s*\\n(.*?)\\n```", Pattern.DOTALL);
        Matcher matcher = pattern.matcher(response);

        String code;
        if (matcher.find()) {
            code = matcher.group(1).trim();
        } else {
            Pattern genericPattern = Pattern.compile("```\\s*\\n(.*?)\\n```", Pattern.DOTALL);
            Matcher genericMatcher = genericPattern.matcher(response);

            if (genericMatcher.find()) {
                code = genericMatcher.group(1).trim();
            } else {
                code = response;
            }
        }

        // Remove separator lines added by LLMs
        code = code.replaceAll("(?m)^---.*---\\s*$", "");

        return code.trim();
    }

    private void validateExtractedJavaSource(String sourceCode) {
        if (sourceCode == null || sourceCode.isBlank()) {
            throw new IllegalStateException("Generated output is empty after extraction.");
        }

        Pattern declaration = Pattern.compile("\\b(class|interface|enum)\\s+\\w+");
        if (!declaration.matcher(sourceCode).find()) {
            String preview = sourceCode.trim();
            if (preview.length() > 300) {
                preview = preview.substring(0, 300) + "...";
            }
            throw new IllegalStateException(
                    "Generated output does not contain a Java type declaration. Preview: " + preview
            );
        }
    }
}