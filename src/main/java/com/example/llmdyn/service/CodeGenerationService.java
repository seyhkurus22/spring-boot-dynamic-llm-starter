package com.example.llmdyn.service;

import com.example.llmdyn.llm.LLMServiceFactory;
import com.example.llmdyn.model.PromptProfile;
import com.example.llmdyn.model.TestCase;
import com.example.llmdyn.runtime.DynamicCodeExecutor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.util.ArrayList;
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

    @Value("${prompt.enhanced.include-jpa-guidelines:true}")
    private boolean includeJpaGuidelinesDefault;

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
        return generateAndCompile(fullClassName, prompt, testCases, promptProfile, includeProjectContext, runLabel, null);
    }

    public String generateAndCompile(String fullClassName,
                                     String prompt,
                                     List<TestCase.TestScenario> testCases,
                                     PromptProfile promptProfile,
                                     boolean includeProjectContext,
                                     String runLabel,
                                     Boolean includeJpaGuidelines) throws Exception {
        PromptProfile effectiveProfile = promptProfile == null ? PromptProfile.ENHANCED : promptProfile;
        boolean effectiveIncludeJpaGuidelines = includeJpaGuidelines == null
                ? includeJpaGuidelinesDefault
                : includeJpaGuidelines;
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
                : buildEnhancedPrompt(projectContext, prompt, fullClassName, methodNames, effectiveIncludeJpaGuidelines);

        String llmResponse = llmServiceFactory.getService().call(finalPrompt);
        String sourceCode = extractJavaCode(llmResponse);
        String sanitizedSourceCode = stripAccessorPlaceholderHeaders(sourceCode);
        validateExtractedJavaSource(sanitizedSourceCode);
        lastGeneratedSource.set(sanitizedSourceCode);

        return dynamicCodeExecutor.compileLoadAndRegister(
                fullClassName,
                sanitizedSourceCode,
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
                                       String methodNames,
                                       boolean includeJpaGuidelines) {
        String contextPrefix = projectContext == null || projectContext.isBlank()
                ? ""
                : "Project Context:\n" + projectContext + "\n\n";

        String jpaGuidelines = includeJpaGuidelines
                ? """
                2. For JPA entities, repositories, services, and controllers:
                   - Entity must have @Entity, @Table, @Id, @GeneratedValue annotations
                   - Repository must extend JpaRepository
                   - Service must be annotated with @Service and have @Transactional methods
                   - Service methods should accept/return entity objects or DTOs
                   - For SQL DECIMAL/NUMERIC columns, use BigDecimal (not Double/Float)
                   - Never use @Column(scale=...) or @Column(precision=..., scale=...) on Double/Float fields
                """
                : "\n2. JPA-specific constraints are disabled unless explicitly requested.";

        return contextPrefix + "User Request:\n" + prompt +
                "\n\nIMPORTANT: " +
                "1. The class MUST be named exactly: " + fullClassName +
                jpaGuidelines +
                (!methodNames.isEmpty() ? "\n   - Required method names: " + methodNames : "") +
                "\n3. Return ONLY the raw Java code without any explanations, markdown formatting, or code blocks." +
                "\n4. Do not include ```java or ``` markers." +
                "\n5. Just provide the pure Java source code that can be directly compiled." +
                "\n6. Do NOT use placeholders/stubs like '...', 'TODO', '// Getters and Setters', or '// Repository'." +
                "\n7. If getters/setters, repository, service, or controller are required by the request, implement them fully." +
                "\n8. If the requested class has fields, generate complete getter and setter methods for every applicable field; never replace them with placeholder comments or stubs." +
                "\n9. Only omit accessors when the type is inherently non-bean-like (for example, interfaces or utility classes) and the request does not require them.";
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
                "\nReturn Java code only." +
                "\nIf the requested class has fields, generate complete getter and setter methods for every applicable field; do not use placeholder comments such as '// Getters and Setters'.";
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

    private String stripAccessorPlaceholderHeaders(String sourceCode) {
        if (sourceCode == null || sourceCode.isBlank()) {
            return sourceCode;
        }

        return sourceCode.replaceAll("(?im)^\\s*//\\s*(?:getters\\s*(?:and|/)\\s*setters|accessors)\\s*$\\n?", "").trim();
    }

    private void validateExtractedJavaSource(String sourceCode) {
        if (sourceCode == null || sourceCode.isBlank()) {
            throw new IllegalStateException("Generated output is empty after extraction.");
        }

        List<String> placeholderReasons = findPlaceholderReasons(sourceCode);
        if (!placeholderReasons.isEmpty()) {
            System.out.println("[GEN-VALIDATION] Placeholder/stub detected. Reasons: " + placeholderReasons);
            System.out.println("[GEN-VALIDATION] Problematic code excerpt:");
            System.out.println(extractProblemLines(sourceCode));
            throw new IllegalStateException(
                    "Generated output contains placeholders/stubs and is incomplete. Reasons: " + placeholderReasons
            );
        }

        List<String> invalidJpaNumericMappings = findInvalidJpaNumericMappings(sourceCode);
        if (!invalidJpaNumericMappings.isEmpty()) {
            System.out.println("[GEN-VALIDATION] Invalid JPA numeric mapping detected. Reasons: " + invalidJpaNumericMappings);
            System.out.println("[GEN-VALIDATION] Problematic code excerpt:");
            System.out.println(extractProblemLines(sourceCode));
            throw new IllegalStateException(
                    "Generated output contains invalid JPA numeric mapping. Reasons: " + invalidJpaNumericMappings
            );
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

    private List<String> findPlaceholderReasons(String sourceCode) {
        List<String> reasons = new ArrayList<>();
        String normalized = sourceCode.toLowerCase();
        if (normalized.contains("// getters and setters")) {
            reasons.add("comment:// getters and setters");
        }

        if (normalized.contains("todo")) {
            reasons.add("token:todo");
        }

        Pattern ellipsisLine = Pattern.compile("(?m)^\\s*(//\\s*)?\\.\\.\\.\\s*$");
        if (ellipsisLine.matcher(sourceCode).find()) {
            reasons.add("line:ellipsis");
        }

        return reasons;
    }

    private List<String> findInvalidJpaNumericMappings(String sourceCode) {
        List<String> reasons = new ArrayList<>();
        Pattern floatingScalePattern = Pattern.compile(
                "@Column\\s*\\((?s:[^)]*\\bscale\\b[^)]*)\\)\\s*(?:@\\w+(?:\\([^)]*\\))?\\s*)*private\\s+(Double|Float|double|float)\\s+(\\w+)\\s*;",
                Pattern.MULTILINE
        );
        Matcher matcher = floatingScalePattern.matcher(sourceCode);
        while (matcher.find()) {
            reasons.add("field:" + matcher.group(2) + " type:" + matcher.group(1) + " uses @Column(precision/scale)");
        }
        return reasons;
    }

    private String extractProblemLines(String sourceCode) {
        String[] lines = sourceCode.split("\\R");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            String lower = lines[i].toLowerCase();
            if (lower.contains("getters and setters")
                    || lower.contains("// repository")
                    || lower.contains("todo")
                    || (lower.contains("precision") && lower.contains("scale"))
                    || lower.matches("\\s*private\\s+(double|float)\\s+\\w+\\s*;")
                    || lower.matches("\\s*(//\\s*)?\\.\\.\\.\\s*")) {
                sb.append(String.format("%4d | %s%n", i + 1, lines[i]));
            }
        }

        if (sb.isEmpty()) {
            for (int i = 0; i < Math.min(lines.length, 20); i++) {
                sb.append(String.format("%4d | %s%n", i + 1, lines[i]));
            }
        }
        return sb.toString();
    }
}