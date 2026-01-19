package com.example.llmdyn.service;

import com.example.llmdyn.runtime.BeanRegistrar;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.io.File;
import java.io.FileInputStream;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class TestRunner {

    private final TestCaseExecutorService testCaseExecutorService;
    private final BeanRegistrar beanRegistrar;
    private final DatabaseCleanupService databaseCleanupService;
    private final String testCasesDir;

    public TestRunner(
            TestCaseExecutorService testCaseExecutorService,
            BeanRegistrar beanRegistrar,
            DatabaseCleanupService databaseCleanupService,
            @Value("${testcases.dir:src/main/resources/test-cases}") String testCasesDir
    ) {
        this.testCaseExecutorService = testCaseExecutorService;
        this.beanRegistrar = beanRegistrar;
        this.databaseCleanupService = databaseCleanupService;
        this.testCasesDir = testCasesDir;
    }

    public Map<String, Object> runAllTests() {
        System.out.println("\n╔════════════════════════════════════════════════════╗");
        System.out.println("║       STARTING BATCH TEST EXECUTION                ║");
        System.out.println("╚════════════════════════════════════════════════════╝\n");

        // Truncate all tables referenced in test cases before running tests
        truncateTablesFromTestCases();

        File testDir = new File(testCasesDir);
        File[] testFiles = testDir.listFiles((dir, name) -> name.endsWith(".yaml"));

        if (testFiles == null || testFiles.length == 0) {
            System.out.println("❌ No test files found in " + testDir.getAbsolutePath());
            return Map.of("error", "No test files found", "totalTests", 0);
        }

        List<Map<String, Object>> results = new ArrayList<>();
        int totalPassed = 0;
        int totalFailed = 0;

        for (File testFile : testFiles) {
            String fileName = testFile.getName();
            System.out.println("\n━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━");
            System.out.println("📄 Executing: " + fileName);
            System.out.println("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━");

            try {
                // 1. Execute test case (which should generate, compile, and register dynamic entities)
                TestCaseExecutorService.TestCaseResult result =
                        testCaseExecutorService.executeTestCase(fileName);

                // 2. Clear entities and recreate EntityManagerFactory AFTER registration
                beanRegistrar.clearEntities();
                beanRegistrar.recreateEntityManagerFactory();

                int passed = result.getPassed();
                int failed = result.getFailed();

                totalPassed += passed;
                totalFailed += failed;

                String status = failed == 0 ? "✅ PASSED" : "❌ FAILED";
                System.out.printf("\n%s - %d/%d tests passed\n", status, passed, passed + failed);

                if (failed > 0) {
                    System.out.println("\n  Failed tests:");
                    List<TestCaseExecutorService.ScenarioResult> scenarios = result.getScenarioResults();

                    if (scenarios != null) {
                        for (TestCaseExecutorService.ScenarioResult scenario : scenarios) {
                            if (!scenario.isSuccess()) {
                                System.out.printf("    ❌ %s - %s%n",
                                        scenario.getMethodName(),
                                        scenario.getError() != null ? scenario.getError() : "Comparison failed");

                                // Log exception if available
                                if (scenario.getException() != null) {
                                    System.err.println("       Exception: " + scenario.getException().getClass().getSimpleName());
                                    System.err.println("       Message: " + scenario.getException().getMessage());
                                    if (scenario.getException().getCause() != null) {
                                        System.err.println("       Cause: " + scenario.getException().getCause().getMessage());
                                    }
                                    System.err.println("       Stack trace:");
                                    scenario.getException().printStackTrace(System.err);
                                }
                            }
                        }
                    }
                }

                results.add(Map.of(
                        "fileName", fileName,
                        "passed", passed,
                        "failed", failed,
                        "scenarioResults", result.getScenarioResults() != null ? result.getScenarioResults() : List.of()
                ));

            } catch (Exception e) {
                System.err.println("❌ Failed to execute " + fileName + ": " + e.getMessage());
                e.printStackTrace();
                results.add(Map.of(
                        "fileName", fileName,
                        "passed", 0,
                        "failed", 1,
                        "error", e.getMessage()
                ));
                totalFailed++;
            }
        }

        printFinalReport(results, totalPassed, totalFailed);

        return Map.of(
                "totalTests", totalPassed + totalFailed,
                "totalPassed", totalPassed,
                "totalFailed", totalFailed,
                "results", results
        );
    }

    private void truncateTablesFromTestCases() {
        File testDir = new File(testCasesDir);
        File[] testFiles = testDir.listFiles((dir, name) -> name.endsWith(".yaml"));
        Set<String> tableNames = new HashSet<>();
        Yaml yaml = new Yaml();
        Pattern pattern = Pattern.compile("table called \\\"(\\w+)\\\"");

        if (testFiles == null) return;

        for (File testFile : testFiles) {
            try (FileInputStream fis = new FileInputStream(testFile)) {
                Map<String, Object> data = yaml.load(fis);
                String prompt = (String) data.get("prompt");
                if (prompt != null) {
                    Matcher m = pattern.matcher(prompt);
                    if (m.find()) {
                        tableNames.add(m.group(1));
                    }
                }
            } catch (Exception e) {
                System.err.println("Failed to parse " + testFile.getName() + ": " + e.getMessage());
            }
        }

        for (String table : tableNames) {
            try {
                databaseCleanupService.truncateTable(table);
                System.out.println("Truncated table: " + table);
            } catch (Exception e) {
                System.err.println("Failed to truncate table " + table + ": " + e.getMessage());
            }
        }
    }

    private void printFinalReport(List<Map<String, Object>> results, int totalPassed, int totalFailed) {
        System.out.println("\n\n╔════════════════════════════════════════════════════╗");
        System.out.println("║          FINAL TEST EXECUTION REPORT               ║");
        System.out.println("╚════════════════════════════════════════════════════╝\n");

        for (Map<String, Object> result : results) {
            String fileName = (String) result.get("fileName");
            int passed = (int) result.getOrDefault("passed", 0);
            int failed = (int) result.getOrDefault("failed", 0);
            String status = failed == 0 ? "✅" : "❌";

            System.out.printf("%s %s - %d/%d passed%n", status, fileName, passed, passed + failed);
        }

        System.out.println("\n━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━");
        System.out.printf("Total Tests: %d | Passed: %d | Failed: %d%n",
                totalPassed + totalFailed, totalPassed, totalFailed);
        System.out.println("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━\n");

        if (totalFailed == 0) {
            System.out.println("🎉 ALL TESTS PASSED!");
        } else {
            System.out.println("⚠️  SOME TESTS FAILED - CHECK LOGS ABOVE");
        }
    }
}