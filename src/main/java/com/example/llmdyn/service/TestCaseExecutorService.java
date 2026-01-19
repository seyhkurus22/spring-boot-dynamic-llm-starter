package com.example.llmdyn.service;

import com.example.llmdyn.model.TestCase;
import jakarta.persistence.EntityManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class TestCaseExecutorService {

    private final DynamicTestExecutionService testExecutionService;
    private final CodeGenerationService codeGenerationService;
    private final EntityManager entityManager;
    private final Path testCasesDir;
    private final DatabaseCleanupService databaseCleanupService;

    @Autowired
    public TestCaseExecutorService(DynamicTestExecutionService testExecutionService,
                                   CodeGenerationService codeGenerationService,
                                   EntityManager entityManager,
                                   DatabaseCleanupService databaseCleanupService,
                                   @Value("${testcases.dir:src/main/resources/test-cases}") String testCasesDir) {
        this.testExecutionService = testExecutionService;
        this.codeGenerationService = codeGenerationService;
        this.entityManager = entityManager;
        this.databaseCleanupService = databaseCleanupService;
        this.testCasesDir = Path.of(testCasesDir);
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

        // Clear database in separate transaction
        databaseCleanupService.clearAllTables();

        Path testCasePath = testCasesDir.resolve(fileName);
        if (!Files.exists(testCasePath)) {
            throw new IllegalArgumentException("Test case file not found: " + fileName);
        }

        Yaml yaml = new Yaml();
        try (InputStream is = Files.newInputStream(testCasePath)) {
            TestCase testCase = yaml.loadAs(is, TestCase.class);
            return executeTestCase(testCase);
        }
    }

    @Transactional(transactionManager = "transactionManager")
    public TestCaseResult executeTestCase(TestCase testCase) {
        TestCaseResult result = new TestCaseResult(testCase.getFullClassName(), testCase.getPrompt());

        try {

            String compilationResult = codeGenerationService.generateAndCompile(
                    testCase.getFullClassName(),
                    testCase.getPrompt(),
                    testCase.getTests()
            );

            if (!"SUCCESS".equals(compilationResult)) {
                result.addError("compilation", "Compilation failed: " + compilationResult);
                return result;
            }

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
                            scenario.getExpectedResult()
                    );

                    System.out.println("Result - Success: " + testResult.isSuccess() +
                            ", Actual: " + testResult.getActualResult() +
                            ", Expected: " + testResult.getExpectedResult());

                    result.addScenarioResult(scenario.getMethodName(), testResult);

                } catch (Exception e) {
                    System.err.println("Test failed: " + scenario.getMethodName() + " - " + e.getMessage());
                    e.printStackTrace();
                    result.addError(scenario.getMethodName(), e.getMessage());
                }
            }
        } catch (Exception e) {
            result.addError("generation", "Failed to generate/compile code: " + e.getMessage());
            e.printStackTrace();
        }

        return result;
    }



    private String extractBeanName(String fullClassName) {
        // Extract simple class name (e.g., BookService from com.example.llmdyn.dynamic.service.BookService)
        String simpleClassName = fullClassName.substring(fullClassName.lastIndexOf('.') + 1);

        // Convert to camelCase (BookService -> bookService)
        return Character.toLowerCase(simpleClassName.charAt(0)) + simpleClassName.substring(1);
    }

    public static class TestCaseResult {
        private final String className;
        private final String prompt;
        private final List<ScenarioResult> scenarioResults = new ArrayList<>();
        private int passed = 0;
        private int failed = 0;

        public TestCaseResult(String className, String prompt) {
            this.className = className;
            this.prompt = prompt;
        }

        public void addScenarioResult(String methodName, DynamicTestExecutionService.TestResult testResult) {
            scenarioResults.add(new ScenarioResult(methodName, testResult, null, null));
            if (testResult.isSuccess()) {
                passed++;
            } else {
                failed++;
            }
        }

        public void addError(String methodName, String error) {
            scenarioResults.add(new ScenarioResult(methodName, null, error,null));
            failed++;
        }

        public String getClassName() { return className; }
        public String getPrompt() { return prompt; }
        public List<ScenarioResult> getScenarioResults() { return scenarioResults; }
        public int getPassed() { return passed; }
        public int getFailed() { return failed; }
        public boolean isAllPassed() { return failed == 0; }
    }

    public static class ScenarioResult {
        private final String methodName;
        private final DynamicTestExecutionService.TestResult testResult;
        private final String error;
        private final Throwable exception ;

        public ScenarioResult(String methodName, DynamicTestExecutionService.TestResult testResult, String error, Throwable exception) {
            this.methodName = methodName;
            this.testResult = testResult;
            this.error = error;
            this.exception = exception;
        }

        public String getMethodName() { return methodName; }
        public DynamicTestExecutionService.TestResult getTestResult() { return testResult; }
        public String getError() { return error; }
        public boolean isSuccess() { return error == null && testResult != null && testResult.isSuccess(); }

        public Throwable getException() { // This method must exist
            return exception;
        }
    }
}