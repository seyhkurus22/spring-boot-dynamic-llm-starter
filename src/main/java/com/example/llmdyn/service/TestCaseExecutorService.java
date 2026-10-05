package com.example.llmdyn.service;

import com.example.llmdyn.model.FailureDetail;
import com.example.llmdyn.model.PromptProfile;
import com.example.llmdyn.model.TestCase;
import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.ObjectMapper;

@Service
public class TestCaseExecutorService {

    private final DynamicTestExecutionService testExecutionService;
    private final CodeGenerationService codeGenerationService;
    private final FailureAnalysisService failureAnalysisService;
    private final PromptRefinementService promptRefinementService;
    private final EntityManager entityManager;
    private final Path testCasesDir;
    private final DatabaseCleanupService databaseCleanupService;
    private final boolean clearBeforeEachTestCase;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    public TestCaseExecutorService(DynamicTestExecutionService testExecutionService,
                                   CodeGenerationService codeGenerationService,
                                   FailureAnalysisService failureAnalysisService,
                                   PromptRefinementService promptRefinementService,
                                   EntityManager entityManager,
                                   DatabaseCleanupService databaseCleanupService,
                                   @Value("${testcases.dir:src/main/resources/test-cases}") String testCasesDir,
                                   @Value("${testcases.cleanup.clear-before-each-case:false}") boolean clearBeforeEachTestCase) {
        this.testExecutionService = testExecutionService;
        this.codeGenerationService = codeGenerationService;
        this.failureAnalysisService = failureAnalysisService;
        this.promptRefinementService = promptRefinementService;
        this.entityManager = entityManager;
        this.databaseCleanupService = databaseCleanupService;
        this.testCasesDir = Path.of(testCasesDir);
        this.clearBeforeEachTestCase = clearBeforeEachTestCase;
    }

    public List<TestCaseResult> executeAllTestCases() throws Exception {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        Resource[] resources = resolver.getResources("classpath:test-cases/*.yaml");

        List<TestCaseResult> results = new ArrayList<>();
        Yaml yaml = new Yaml();

        for (Resource resource : resources) {
            try (InputStream is = resource.getInputStream()) {
                TestCase testCase = yaml.loadAs(is, TestCase.class);
                TestCaseResult result = executeTestCase(testCase);
                results.add(result);
            }
        }

        return results;
    }

    public TestCaseResult executeTestCase(String fileName) throws Exception {
        return executeTestCase(fileName, PromptProfile.ENHANCED, true);
    }

    public TestCaseResult executeTestCase(String fileName,
                                          PromptProfile promptProfile,
                                          boolean includeProjectContext) throws Exception {

        Path testCasePath = testCasesDir.resolve(fileName);
        return executeTestCase(testCasePath, promptProfile, includeProjectContext, null);
    }

    public TestCaseResult executeTestCase(Path testCasePath,
                                          PromptProfile promptProfile,
                                          boolean includeProjectContext) throws Exception {
        return executeTestCase(testCasePath, promptProfile, includeProjectContext, null);
    }

    public TestCaseResult executeTestCase(Path testCasePath,
                                          PromptProfile promptProfile,
                                          boolean includeProjectContext,
                                          Boolean includeJpaGuidelines) throws Exception {
        return executeTestCase(testCasePath, promptProfile, includeProjectContext, includeJpaGuidelines, null);
    }

    public TestCaseResult executeTestCase(Path testCasePath,
                                          PromptProfile promptProfile,
                                          boolean includeProjectContext,
                                          Boolean includeJpaGuidelines,
                                          Boolean refinePrompt) throws Exception {
        return executeTestCase(testCasePath, promptProfile, includeProjectContext, includeJpaGuidelines, refinePrompt, false);
    }

    /**
     * @param skipIfNotRefined when true, generation is skipped unless the refinement step actually produced a
     *                         rewritten prompt (used by the refine-on-failure retry, so an unrefined retry
     *                         cannot pass by chance and be credited to refinement).
     */
    public TestCaseResult executeTestCase(Path testCasePath,
                                          PromptProfile promptProfile,
                                          boolean includeProjectContext,
                                          Boolean includeJpaGuidelines,
                                          Boolean refinePrompt,
                                          boolean skipIfNotRefined) throws Exception {
        return executeTestCase(testCasePath, promptProfile, includeProjectContext, includeJpaGuidelines, refinePrompt,
                skipIfNotRefined, true);
    }

    /** @param refineWithTests whether the refinement step is shown the test cases. */
    public TestCaseResult executeTestCase(Path testCasePath,
                                          PromptProfile promptProfile,
                                          boolean includeProjectContext,
                                          Boolean includeJpaGuidelines,
                                          Boolean refinePrompt,
                                          boolean skipIfNotRefined,
                                          boolean refineWithTests) throws Exception {
        Function<TestCase, PromptRefinementService.PromptRefinementResult> refiner =
                promptRefinementService.isEnabled(refinePrompt) ? ambiguityCheckRefiner(refineWithTests) : null;
        return executeFromFile(testCasePath, promptProfile, includeProjectContext, includeJpaGuidelines,
                refiner, skipIfNotRefined);
    }

    /**
     * Re-runs a test case whose previous run failed, after asking the LLM to refine the prompt using the test
     * cases and the previous run's actual results. Generation is skipped when the prompt was not refined.
     *
     * @param refineWithTests when false, the LLM only learns which methods failed and how, not the test inputs,
     *                        expected values or actual values.
     */
    public TestCaseResult retryWithFeedbackRefinement(Path testCasePath,
                                                      PromptProfile promptProfile,
                                                      boolean includeProjectContext,
                                                      Boolean includeJpaGuidelines,
                                                      TestCaseResult previousRun,
                                                      boolean refineWithTests) throws Exception {
        Function<TestCase, PromptRefinementService.PromptRefinementResult> refiner = testCase ->
                promptRefinementService.refineWithFeedback(testCase.getPrompt(),
                        buildRunFeedback(testCase, previousRun, refineWithTests), refineWithTests);
        return executeFromFile(testCasePath, promptProfile, includeProjectContext, includeJpaGuidelines, refiner, true);
    }

    /**
     * Runs a test file with a caller-supplied prompt transformation (refinement, test cases appended, ...).
     *
     * @param promptTransform  null to use the original prompt unchanged
     * @param skipIfNotRefined when true, generation is skipped if the transform did not produce a new prompt
     */
    public TestCaseResult executeWithPromptTransform(Path testCasePath,
                                                     PromptProfile promptProfile,
                                                     boolean includeProjectContext,
                                                     Boolean includeJpaGuidelines,
                                                     Function<TestCase, PromptRefinementService.PromptRefinementResult> promptTransform,
                                                     boolean skipIfNotRefined) throws Exception {
        return executeFromFile(testCasePath, promptProfile, includeProjectContext, includeJpaGuidelines,
                promptTransform, skipIfNotRefined);
    }

    private Function<TestCase, PromptRefinementService.PromptRefinementResult> ambiguityCheckRefiner(boolean withTests) {
        return testCase -> promptRefinementService.refineIfAmbiguous(testCase.getPrompt(), testCase.getTests(), withTests);
    }

    private TestCaseResult executeFromFile(Path testCasePath,
                                           PromptProfile promptProfile,
                                           boolean includeProjectContext,
                                           Boolean includeJpaGuidelines,
                                           Function<TestCase, PromptRefinementService.PromptRefinementResult> refiner,
                                           boolean skipIfNotRefined) throws Exception {

        // Optional per-test isolation. Batch run-all can disable this and reset once before starting.
        if (clearBeforeEachTestCase) {
            databaseCleanupService.dropAllPublicTables();
        }

        if (!Files.exists(testCasePath)) {
            throw new IllegalArgumentException("Test case file not found: " + testCasePath);
        }

        Yaml yaml = new Yaml();
        try (InputStream is = Files.newInputStream(testCasePath)) {
            TestCase testCase = yaml.loadAs(is, TestCase.class);
            String runLabel = removeYamlSuffix(testCasePath.getFileName().toString());

            // Request param overrides YAML if provided; otherwise use YAML value
            Boolean effectiveIncludeJpaGuidelines = includeJpaGuidelines != null
                    ? includeJpaGuidelines                              // Override for testing
                    : testCase.getIncludeJpaGuidelines();               // Use YAML default

            return executeTestCase(testCase, promptProfile, includeProjectContext, runLabel, effectiveIncludeJpaGuidelines,
                    refiner, skipIfNotRefined);
        }
    }

    // No @Transactional here (or on the overloads below): this method's own body does no
    // direct persistence work — code generation is pure LLM/javac/classloading, and every
    // actual DB read/write happens inside the per-scenario executeTest() call, which already
    // opens its own isolated REQUIRES_NEW transaction. An outer transaction here used to open
    // an EntityManager bound to whatever EntityManagerFactory was live at method entry, then
    // remain open while codeGenerationService.generateAndCompile() rebuilt that very
    // EntityManagerFactory underneath it (via BeanRegistrar.recreateEntityManagerFactory()) —
    // leaving the outer transaction holding a reference to a factory that had just been torn
    // down, so it failed with "EntityManagerFactory is closed" the moment it was resumed.
    public TestCaseResult executeTestCase(TestCase testCase) {
        return executeTestCase(testCase, PromptProfile.ENHANCED, true);
    }

    public TestCaseResult executeTestCase(TestCase testCase,
                                          PromptProfile promptProfile,
                                          boolean includeProjectContext) {
        return executeTestCase(testCase, promptProfile, includeProjectContext, deriveRunLabel(testCase), null);
    }

    public TestCaseResult executeTestCase(TestCase testCase,
                                          PromptProfile promptProfile,
                                          boolean includeProjectContext,
                                          String runLabel) {
        return executeTestCase(testCase, promptProfile, includeProjectContext, runLabel, null);
    }

    public TestCaseResult executeTestCase(TestCase testCase,
                                          PromptProfile promptProfile,
                                          boolean includeProjectContext,
                                          String runLabel,
                                          Boolean includeJpaGuidelines) {
        return executeTestCase(testCase, promptProfile, includeProjectContext, runLabel, includeJpaGuidelines, null);
    }

    public TestCaseResult executeTestCase(TestCase testCase,
                                          PromptProfile promptProfile,
                                          boolean includeProjectContext,
                                          String runLabel,
                                          Boolean includeJpaGuidelines,
                                          Boolean refinePrompt) {
        return executeTestCase(testCase, promptProfile, includeProjectContext, runLabel, includeJpaGuidelines,
                refinePrompt, false);
    }

    public TestCaseResult executeTestCase(TestCase testCase,
                                          PromptProfile promptProfile,
                                          boolean includeProjectContext,
                                          String runLabel,
                                          Boolean includeJpaGuidelines,
                                          Boolean refinePrompt,
                                          boolean skipIfNotRefined) {
        return executeTestCase(testCase, promptProfile, includeProjectContext, runLabel, includeJpaGuidelines,
                promptRefinementService.isEnabled(refinePrompt) ? ambiguityCheckRefiner(true) : null, skipIfNotRefined);
    }

    private TestCaseResult executeTestCase(TestCase testCase,
                                           PromptProfile promptProfile,
                                           boolean includeProjectContext,
                                           String runLabel,
                                           Boolean includeJpaGuidelines,
                                           Function<TestCase, PromptRefinementService.PromptRefinementResult> refiner,
                                           boolean skipIfNotRefined) {
        TestCaseResult result = new TestCaseResult(testCase.getFullClassName(), testCase.getPrompt());
        String generatedSourceSnapshot = null;
        codeGenerationService.clearLastGeneratedSource();

        // Optional ambiguity check + prompt rewrite. Off unless requested per run or enabled in config,
        // so before/after comparisons only differ by this one step.
        String effectivePrompt = testCase.getPrompt();
        if (refiner != null) {
            PromptRefinementService.PromptRefinementResult refinement = refiner.apply(testCase);
            if (refinement.isRefined() && !refinement.isTestsAppended()) {
                refinement.setLeakedValues(PromptLeakDetector.findLeakedValues(
                        testCase.getPrompt(), refinement.getRefinedPrompt(), testCase.getTests()));
            }
            result.setPromptRefinement(refinement);
            effectivePrompt = refinement.effectivePrompt();
            System.out.println(refinement.toConsoleReport(testCase.getFullClassName()));
            if (skipIfNotRefined && !refinement.isRefined()) {
                System.out.println("Prompt was not refined; skipping regeneration.");
                return result;
            }
        }

        try {

            String compilationResult = codeGenerationService.generateAndCompile(
                    testCase.getFullClassName(),
                    effectivePrompt,
                    testCase.getTests(),
                    promptProfile,
                    includeProjectContext,
                    runLabel,
                    includeJpaGuidelines
            );
            generatedSourceSnapshot = codeGenerationService.getLastGeneratedSource();

            if (!"SUCCESS".equals(compilationResult)) {
                FailureDetail failureDetail = ErrorClassifier.classify(
                        "compilation",
                        null,
                        "Compilation failed: " + compilationResult
                );
                String llmNotes = failureAnalysisService.analyzeFailure(
                        "compilation",
                        effectivePrompt,
                        testCase.getFullClassName(),
                        generatedSourceSnapshot,
                        "Compilation failed: " + compilationResult,
                        null,
                        failureDetail
                );
                result.addError("compilation", "Compilation failed: " + compilationResult, null, failureDetail, llmNotes);
                return result;
            }

            // No separate rebuild here: DynamicCodeExecutor already recreates the EMF (and
            // materializes tables via hibernate.hbm2ddl.auto=update) once all of this test
            // case's entities are registered, inside generateAndCompile() above. Rebuilding
            // again here just repeated the exact same schema build a second time for no
            // benefit, and doubled exposure to any DDL failure in that build.

            for (TestCase.TestScenario scenario : testCase.getTests()) {
                try {
                    String beanName = extractBeanName(testCase.getFullClassName());
                    Object[] args = scenario.getArgs() != null ? scenario.getArgs().toArray() : new Object[0];

                    System.out.println("Executing: " + scenario.getMethodName() +
                            " with args: " + Arrays.toString(args) +
                            " (types: " + Arrays.stream(args)
                            .map(a -> a == null ? "null" : a.getClass().getSimpleName())
                            .collect(Collectors.joining(", ")) + ")");

                    DynamicTestExecutionService.TestResult testResult = testExecutionService.executeTest(
                            beanName,
                            scenario.getMethodName(),
                            args,
                            scenario.getExpectedResult(),
                            includeJpaGuidelines
                    );

                    System.out.println("Result - Success: " + testResult.isSuccess() +
                            ", Actual: " + testResult.getActualResult() +
                            ", Expected: " + testResult.getExpectedResult());

                    if (testResult.isSuccess()) {
                        result.addScenarioResult(scenario.getMethodName(), testResult);
                    } else {
                        FailureDetail failureDetail = ErrorClassifier.functionalFailure(
                                "execution",
                                "Assertion mismatch in method '" + scenario.getMethodName() + "'"
                        );
                        String assertionContext = buildAssertionMismatchMessage(scenario, args, testResult);
                        String llmNotes = failureAnalysisService.analyzeFailure(
                                "execution",
                                effectivePrompt,
                                testCase.getFullClassName(),
                                generatedSourceSnapshot,
                                assertionContext,
                                null,
                                failureDetail
                        );
                        result.addScenarioResult(scenario.getMethodName(), testResult, failureDetail, llmNotes);
                    }

                } catch (Throwable e) {
                    // Catches Throwable, not just Exception: a single scenario's dynamically-
                    // generated/loaded code can fail with a LinkageError (e.g.
                    // NoClassDefFoundError when the compiled class references a synthetic
                    // inner class that didn't get extracted/registered alongside it) or other
                    // Error, none of which are Exception subtypes. Left uncaught here, those
                    // propagate straight through this test case, the batch loop in
                    // TestRunner, and out to Spring MVC as an uncaught 500 — killing every
                    // remaining YAML file in the run instead of just failing this one scenario.
                    Throwable analysisThrowable = unwrapForAnalysis(e);
                    String failureMessage = buildFailureMessage(e, analysisThrowable);
                    System.err.println("Test failed: " + scenario.getMethodName() + " - " + failureMessage);
                    e.printStackTrace();
                    FailureDetail failureDetail = ErrorClassifier.classify("execution", analysisThrowable, failureMessage);
                    String llmNotes = failureAnalysisService.analyzeFailure(
                            "execution",
                            effectivePrompt,
                            testCase.getFullClassName(),
                            generatedSourceSnapshot,
                            failureMessage,
                            analysisThrowable,
                            failureDetail
                    );
                    result.addError(scenario.getMethodName(), failureMessage, analysisThrowable, failureDetail, llmNotes);
                }
            }
        } catch (Throwable e) {
            // See the scenario-loop catch above for why this is Throwable, not Exception:
            // a LinkageError/other Error thrown anywhere during code generation, compilation,
            // or classloading must not escape this test case and take down the whole batch.
            if (generatedSourceSnapshot == null) {
                generatedSourceSnapshot = codeGenerationService.getLastGeneratedSource();
            }
            FailureDetail failureDetail = ErrorClassifier.classify("generation", e, e.getMessage());
            String stage = "generation";
            String prefix = "Generation/extraction failed: ";

            if (failureDetail.getLevel() == com.example.llmdyn.model.FailureLevel.LEVEL_2_COMPILATION) {
                stage = "compilation";
                prefix = "Compilation failed: ";
            }

            String errorMessage = prefix + e.getMessage();
            String llmNotes = failureAnalysisService.analyzeFailure(
                    stage,
                    effectivePrompt,
                    testCase.getFullClassName(),
                    generatedSourceSnapshot,
                    errorMessage,
                    e,
                    failureDetail
            );
            if ("compilation".equals(stage) && testCase.getTests() != null && !testCase.getTests().isEmpty()) {
                for (TestCase.TestScenario scenario : testCase.getTests()) {
                    String methodName = scenario.getMethodName() != null ? scenario.getMethodName() : "compilation";
                    result.addError(methodName, errorMessage, e, failureDetail, llmNotes);
                }
            } else {
                result.addError(stage, errorMessage, e, failureDetail, llmNotes);
            }
            e.printStackTrace();
        }

        return result;
    }

    private static final int FEEDBACK_ERROR_CHARS = 600;

    /**
     * Renders each test case next to what the previous run's generated code did with it. Scenario results are
     * recorded in test order, so they are paired by position; when generation or compilation failed before any
     * test ran, the error is reported once below the test list. Without tests, only the method name and the
     * kind of failure (wrong value / error message) are given: no inputs, expected or actual values.
     */
    private String buildRunFeedback(TestCase testCase, TestCaseResult previousRun, boolean includeTests) {
        List<TestCase.TestScenario> tests = testCase.getTests() != null ? testCase.getTests() : List.of();
        List<ScenarioResult> scenarios = previousRun != null ? previousRun.getScenarioResults() : List.of();
        boolean paired = scenarios.size() == tests.size();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tests.size(); i++) {
            TestCase.TestScenario test = tests.get(i);
            sb.append(i + 1).append(". method=").append(test.getMethodName());
            if (includeTests) {
                sb.append(", args=").append(toJsonSafe(test.getArgs()))
                        .append(", expected=").append(toJsonSafe(test.getExpectedResult()));
            }
            if (paired) {
                ScenarioResult scenario = scenarios.get(i);
                if (scenario.isSuccess()) {
                    sb.append(" -> PASSED");
                } else if (scenario.getTestResult() != null) {
                    sb.append(includeTests
                            ? " -> FAILED, actual=" + toJsonSafe(scenario.getTestResult().getActualResult())
                            : " -> FAILED (returned a different value than intended)");
                } else {
                    sb.append(" -> ERROR: ").append(abbreviate(scenario.getError()));
                }
            }
            sb.append('\n');
        }
        if (!paired) {
            for (ScenarioResult scenario : scenarios) {
                if (!scenario.isSuccess()) {
                    sb.append("Run error (").append(scenario.getMethodName()).append("): ")
                            .append(abbreviate(scenario.getError())).append('\n');
                    break;
                }
            }
        }
        return sb.toString();
    }

    private String abbreviate(String text) {
        if (text == null) {
            return "(no message)";
        }
        String oneLine = text.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= FEEDBACK_ERROR_CHARS ? oneLine : oneLine.substring(0, FEEDBACK_ERROR_CHARS) + "...";
    }

    private String deriveRunLabel(TestCase testCase) {
        if (testCase == null || testCase.getFullClassName() == null || testCase.getFullClassName().isBlank()) {
            return "test-case";
        }
        String fullClassName = testCase.getFullClassName().trim();
        int idx = fullClassName.lastIndexOf('.');
        return idx >= 0 ? fullClassName.substring(idx + 1) : fullClassName;
    }

    private String removeYamlSuffix(String fileName) {
        if (fileName == null) {
            return "test-case";
        }
        return fileName.replaceFirst("\\.ya?ml$", "");
    }



    private String extractBeanName(String fullClassName) {
        // Extract simple class name (e.g., BookService from com.example.llmdyn.dynamic.service.BookService)
        String simpleClassName = fullClassName.substring(fullClassName.lastIndexOf('.') + 1);

        // Convert to camelCase (BookService -> bookService)
        return Character.toLowerCase(simpleClassName.charAt(0)) + simpleClassName.substring(1);
    }

    private String buildAssertionMismatchMessage(TestCase.TestScenario scenario,
                                                 Object[] args,
                                                 DynamicTestExecutionService.TestResult testResult) {
        return "Assertion mismatch in method '" + scenario.getMethodName() + "'. "
                + "args=" + toJsonSafe(args)
                + "; expected=" + toJsonSafe(testResult.getExpectedResult())
                + "; actual=" + toJsonSafe(testResult.getActualResult());
    }

    private String toJsonSafe(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return String.valueOf(value);
        }
    }

    private Throwable unwrapForAnalysis(Throwable throwable) {
        if (throwable instanceof InvocationTargetException invocation && invocation.getTargetException() != null) {
            return invocation.getTargetException();
        }
        return throwable;
    }

    private String buildFailureMessage(Throwable original, Throwable analysisThrowable) {
        StringBuilder sb = new StringBuilder();
        if (analysisThrowable != null) {
            sb.append(analysisThrowable.getClass().getSimpleName());
            if (analysisThrowable.getMessage() != null && !analysisThrowable.getMessage().isBlank()) {
                sb.append(": ").append(analysisThrowable.getMessage());
            }
            Throwable root = analysisThrowable;
            while (root.getCause() != null) {
                root = root.getCause();
            }
            if (root != analysisThrowable) {
                sb.append(" | rootCause=").append(root.getClass().getSimpleName());
                if (root.getMessage() != null && !root.getMessage().isBlank()) {
                    sb.append(": ").append(root.getMessage());
                }
            }
        }
        if (sb.length() == 0 && original != null) {
            sb.append(original.getClass().getSimpleName());
            if (original.getMessage() != null && !original.getMessage().isBlank()) {
                sb.append(": ").append(original.getMessage());
            }
        }
        return sb.length() == 0 ? "Unknown execution failure" : sb.toString();
    }

    public static class TestCaseResult {
        private final String className;
        private final String prompt;
        private final List<ScenarioResult> scenarioResults = new ArrayList<>();
        private FailureDetail firstFailure;
        private PromptRefinementService.PromptRefinementResult promptRefinement;
        private int passed = 0;
        private int failed = 0;

        public TestCaseResult(String className, String prompt) {
            this.className = className;
            this.prompt = prompt;
        }

        public void addScenarioResult(String methodName, DynamicTestExecutionService.TestResult testResult) {
            scenarioResults.add(new ScenarioResult(methodName, testResult, null, null, null, null));
            if (testResult.isSuccess()) {
                passed++;
            } else {
                failed++;
            }
        }

        public void addScenarioResult(String methodName,
                                      DynamicTestExecutionService.TestResult testResult,
                                      FailureDetail failureDetail,
                                      String llmNotes) {
            scenarioResults.add(new ScenarioResult(methodName, testResult, null, null, failureDetail, llmNotes));
            if (testResult.isSuccess()) {
                passed++;
            } else {
                failed++;
                captureFirstFailure(failureDetail);
            }
        }

        public void addError(String methodName, String error) {
            addError(methodName, error, null, null, null);
        }

        public void addError(String methodName, String error, Throwable exception, FailureDetail failureDetail) {
            addError(methodName, error, exception, failureDetail, null);
        }

        public void addError(String methodName,
                             String error,
                             Throwable exception,
                             FailureDetail failureDetail,
                             String llmNotes) {
            scenarioResults.add(new ScenarioResult(methodName, null, error, exception, failureDetail, llmNotes));
            captureFirstFailure(failureDetail);
            failed++;
        }

        public void captureFirstFailure(FailureDetail failureDetail) {
            if (this.firstFailure == null && failureDetail != null) {
                this.firstFailure = failureDetail;
            }
        }

        public String getClassName() { return className; }
        public String getPrompt() { return prompt; }
        public PromptRefinementService.PromptRefinementResult getPromptRefinement() { return promptRefinement; }
        public void setPromptRefinement(PromptRefinementService.PromptRefinementResult promptRefinement) { this.promptRefinement = promptRefinement; }
        public List<ScenarioResult> getScenarioResults() { return scenarioResults; }
        public int getPassed() { return passed; }
        public int getFailed() { return failed; }
        public boolean isAllPassed() { return failed == 0; }
        public FailureDetail getFirstFailure() { return firstFailure; }
    }

    public static class ScenarioResult {
        private final String methodName;
        private final DynamicTestExecutionService.TestResult testResult;
        private final String error;
        private final Throwable exception ;
        private final FailureDetail failureDetail;
        private final String llmNotes;

        public ScenarioResult(String methodName,
                              DynamicTestExecutionService.TestResult testResult,
                              String error,
                              Throwable exception,
                              FailureDetail failureDetail,
                              String llmNotes) {
            this.methodName = methodName;
            this.testResult = testResult;
            this.error = error;
            this.exception = exception;
            this.failureDetail = failureDetail;
            this.llmNotes = llmNotes;
        }

        public String getMethodName() { return methodName; }
        public DynamicTestExecutionService.TestResult getTestResult() { return testResult; }
        public String getError() { return error; }
        public boolean isSuccess() { return error == null && testResult != null && testResult.isSuccess(); }
        public FailureDetail getFailureDetail() { return failureDetail; }
        public String getLlmNotes() { return llmNotes; }

        // Excluded from JSON serialization: some wrapped exceptions (e.g. Spring Data's
        // PropertyReferenceException) carry internal fields with self-referential cycles
        // (ClassTypeInformation caching) that make Jackson throw when serializing the
        // final HTTP response, even though the batch itself completed successfully.
        @JsonIgnore
        public Throwable getException() {
            return exception;
        }
    }
}