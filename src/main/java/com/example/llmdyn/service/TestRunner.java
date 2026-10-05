package com.example.llmdyn.service;

import com.example.llmdyn.model.AmbiguityCategory;
import com.example.llmdyn.model.ErrorCode;
import com.example.llmdyn.model.FailureDetail;
import com.example.llmdyn.model.FailureLevel;
import com.example.llmdyn.model.PromptProfile;
import com.example.llmdyn.model.RunMode;
import com.example.llmdyn.model.TestCase;
import com.example.llmdyn.runtime.BeanRegistrar;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.io.FileInputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class TestRunner {

    private final TestCaseExecutorService testCaseExecutorService;
    private final PromptRefinementService promptRefinementService;
    private final BeanRegistrar beanRegistrar;
    private final DatabaseCleanupService databaseCleanupService;
    private final Path testCasesRootDir;
    private final boolean dropAllTablesBeforeRunAll;

    public TestRunner(
            TestCaseExecutorService testCaseExecutorService,
            PromptRefinementService promptRefinementService,
            BeanRegistrar beanRegistrar,
            DatabaseCleanupService databaseCleanupService,
            @Value("${testcases.root-dir:${testcases.dir:src/main/resources/test-cases}}") String testCasesRootDir,
            @Value("${testcases.cleanup.drop-all-before-run-all:true}") boolean dropAllTablesBeforeRunAll
    ) {
        this.testCaseExecutorService = testCaseExecutorService;
        this.promptRefinementService = promptRefinementService;
        this.beanRegistrar = beanRegistrar;
        this.databaseCleanupService = databaseCleanupService;
        this.testCasesRootDir = Path.of(testCasesRootDir);
        this.dropAllTablesBeforeRunAll = dropAllTablesBeforeRunAll;
    }

    public Map<String, Object> runAllTests() {
        return runAllTests(PromptProfile.ENHANCED, true, null, null);
    }

    public Map<String, Object> runAllTests(PromptProfile promptProfile, boolean includeProjectContext) {
        return runAllTests(promptProfile, includeProjectContext, null, null);
    }

    public Map<String, Object> runAllTests(PromptProfile promptProfile,
                                           boolean includeProjectContext,
                                           String group) {
        return runAllTests(promptProfile, includeProjectContext, group, null);
    }

    public Map<String, Object> runAllTests(PromptProfile promptProfile,
                                           boolean includeProjectContext,
                                           String group,
                                           Boolean includeJpaGuidelines) {
        return runAllTests(promptProfile, includeProjectContext, group, includeJpaGuidelines, null);
    }

    public Map<String, Object> runAllTests(PromptProfile promptProfile,
                                           boolean includeProjectContext,
                                           String group,
                                           Boolean includeJpaGuidelines,
                                           Boolean refinePrompt) {
        return runAllTests(promptProfile, includeProjectContext, group, includeJpaGuidelines, refinePrompt, false, false, true);
    }

    /**
     * @param refineOnFailure when true, each test first runs with the original prompt (refinePrompt is ignored);
     *                        only a failing test goes through the refinement step, and it is regenerated and
     *                        re-tested only if the prompt was actually refined. Table 2 and the totals always
     *                        describe the first (unrefined) attempt.
     * @param refineWithFeedback like refineOnFailure, but the refinement step is given the test cases together
     *                           with the failed run's actual results/errors instead of judging the prompt alone.
     * @param refineWithTests    whether the refinement step (in any mode) is shown the test cases. When false the
     *                           LLM has to choose an explicit interpretation without knowing the expected results.
     */
    public Map<String, Object> runAllTests(PromptProfile promptProfile,
                                           boolean includeProjectContext,
                                           String group,
                                           Boolean includeJpaGuidelines,
                                           Boolean refinePrompt,
                                           boolean refineOnFailure,
                                           boolean refineWithFeedback,
                                           boolean refineWithTests) {
        boolean retryFailures = refineOnFailure || refineWithFeedback;
        try {
            PromptProfile effectiveProfile = promptProfile == null ? PromptProfile.ENHANCED : promptProfile;
            String selectedGroup = normalizeGroup(group);
            Path resolvedTestDir = resolveTestCasesDir(selectedGroup);
            String selectedGroupValue = selectedGroup == null ? "default" : selectedGroup;

            System.out.println("\n╔════════════════════════════════════════════════════╗");
            System.out.println("║       STARTING BATCH TEST EXECUTION                ║");
            System.out.println("╚════════════════════════════════════════════════════╝\n");
            System.out.println("Prompt profile: " + effectiveProfile + ", includeProjectContext=" + includeProjectContext);
            System.out.println("Include JPA guidelines: " + (includeJpaGuidelines == null ? "default" : includeJpaGuidelines));
            System.out.println("Prompt refinement: " + (refineWithFeedback
                    ? "on failure, using the failed run's results (retry with refined prompt)"
                    : refineOnFailure ? "on failure only (retry with refined prompt)"
                    : refinePrompt == null ? "default" : refinePrompt)
                    + ", refinement " + (refineWithTests ? "WITH" : "WITHOUT") + " test cases");
            System.out.println("Selected test group: " + selectedGroupValue + ", directory=" + resolvedTestDir);

            // One-time reset at the beginning of batch execution.
            if (dropAllTablesBeforeRunAll) {
                databaseCleanupService.dropAllPublicTables();
            } else {
                truncateTablesFromTestCases(resolvedTestDir);
            }

            List<Path> testFiles = findYamlTestFiles(resolvedTestDir);
            if (testFiles.isEmpty()) {
                System.out.println("❌ No test files found in " + resolvedTestDir.toAbsolutePath());
                return Map.of(
                        "error", "No test files found",
                        "totalTests", 0,
                        "selectedGroup", selectedGroupValue,
                        "resolvedTestCasesDir", resolvedTestDir.toString()
                );
            }

            List<Map<String, Object>> results = new ArrayList<>();
            int totalPassed = 0;
            int totalFailed = 0;
            Map<FailureLevel, Integer> firstFailureCounts = initializeFailureCounts();
            Map<ErrorCode, Integer> firstFailureErrorCodeCounts = initializeErrorCodeCounts();
            int firstFailureDenominator = 0;
            List<RefinementRow> refinements = new ArrayList<>();
            List<RetryRow> retries = new ArrayList<>();
            int passedFirstTime = 0;

            for (Path testFile : testFiles) {
                String fileName = toRelativePath(resolvedTestDir, testFile);
                System.out.println("\n━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━");
                System.out.println("📄 Executing: " + fileName);
                System.out.println("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━");

                try {
                    // 1. Execute test case (which should generate, compile, and register dynamic entities)
                    TestCaseExecutorService.TestCaseResult result =
                            testCaseExecutorService.executeTestCase(
                                    testFile,
                                    effectiveProfile,
                                    includeProjectContext,
                                    includeJpaGuidelines,
                                    retryFailures ? Boolean.FALSE : refinePrompt,
                                    false,
                                    refineWithTests
                            );


                    databaseCleanupService.dropAllPublicTables();


                    int passed = result.getPassed();
                    int failed = result.getFailed();
                    FailureDetail firstFailure = result.getFirstFailure();

                    totalPassed += passed;
                    totalFailed += failed;

                    if (failed > 0) {
                        firstFailureDenominator++;
                        FailureLevel level = firstFailure != null ? firstFailure.getLevel() : FailureLevel.UNCLASSIFIED;
                        ErrorCode errorCode = firstFailure != null ? firstFailure.getErrorCode() : ErrorCode.UNCLASSIFIED;
                        firstFailureCounts.merge(level, 1, Integer::sum);
                        firstFailureErrorCodeCounts.merge(errorCode, 1, Integer::sum);
                    }

                    String status = failed == 0 ? "✅ PASSED" : "❌ FAILED";
                    System.out.printf("\n%s - %d/%d tests passed\n", status, passed, passed + failed);
                    if (failed > 0 && firstFailure != null) {
                        System.out.printf("  First failure: %s (%s)\n",
                                firstFailure.getErrorCode().name(),
                                firstFailure.getCategory());
                    }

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
                                        System.out.println("       Exception: " + scenario.getException().getClass().getSimpleName());
                                        System.out.println("       Message: " + scenario.getException().getMessage());
                                        if (scenario.getException().getCause() != null) {
                                            System.out.println("       Cause: " + scenario.getException().getCause().getMessage());
                                        }
                                        System.out.println("       Stack trace:");
                                        printStackTraceIndented(scenario.getException(), "       ");
                                    }

                                    if (scenario.getLlmNotes() != null && !scenario.getLlmNotes().isBlank()) {
                                        System.out.println("       LLM analysis:");
                                        System.out.println("       " + scenario.getLlmNotes().replace("\n", "\n       "));
                                    }
                                }
                            }
                        }
                    }

                    Map<String, Object> resultMap = new LinkedHashMap<>();
                    resultMap.put("fileName", fileName);
                    resultMap.put("passed", passed);
                    resultMap.put("failed", failed);
                    resultMap.put("scenarioResults", result.getScenarioResults() != null ? result.getScenarioResults() : List.of());
                    resultMap.put("firstFailure", firstFailure);
                    resultMap.put("group", selectedGroupValue);
                    if (result.getPromptRefinement() != null) {
                        resultMap.put("promptRefinement", result.getPromptRefinement());
                        refinements.add(new RefinementRow(fileName, result.getPromptRefinement(), passed, failed));
                    }
                    results.add(resultMap);

                    if (retryFailures) {
                        if (failed == 0) {
                            passedFirstTime++;
                        } else {
                            retries.add(retryWithRefinement(testFile, fileName, effectiveProfile, includeProjectContext,
                                    includeJpaGuidelines, result, refineWithFeedback, refineWithTests));
                        }
                    }

                } catch (Throwable e) {
                    // Throwable, not just Exception: TestCaseExecutorService.executeTestCase()
                    // already widened its own catches for the same reason (a dynamically
                    // generated/loaded class can fail with a LinkageError, not just an
                    // Exception), but this is the last line of defense for this per-file loop —
                    // one bad YAML file must never stop every subsequent file from running.
                    System.out.println("❌ Failed to execute " + fileName + ": " + e.getMessage());
                    printStackTraceIndented(e, "   ");
                    FailureDetail failureDetail = ErrorClassifier.classify("runner", e, e.getMessage());
                    firstFailureDenominator++;
                    firstFailureCounts.merge(failureDetail.getLevel(), 1, Integer::sum);
                    firstFailureErrorCodeCounts.merge(failureDetail.getErrorCode(), 1, Integer::sum);

                    Map<String, Object> resultMap = new LinkedHashMap<>();
                    resultMap.put("fileName", fileName);
                    resultMap.put("passed", 0);
                    resultMap.put("failed", 1);
                    resultMap.put("error", e.getMessage());
                    resultMap.put("firstFailure", failureDetail);
                    resultMap.put("group", selectedGroupValue);
                    results.add(resultMap);
                    totalFailed++;
                }
            }

            Map<String, Object> table2 = buildTable2(firstFailureCounts, firstFailureDenominator);
            List<Map<String, Object>> firstFailureErrorCodeDistribution =
                    buildFirstFailureErrorCodeDistribution(firstFailureErrorCodeCounts, firstFailureDenominator);

            printFinalReport(results, totalPassed, totalFailed);
            printTable2(table2);
            printErrorCodeDistribution(firstFailureErrorCodeDistribution);
            if (retryFailures) {
                printRetryTable(retries, passedFirstTime, refineWithFeedback, refineWithTests);
                List<PromptRefinementService.PromptRefinementResult> retryRefinements = new ArrayList<>();
                for (RetryRow row : retries) {
                    if (row.refinement() != null) {
                        retryRefinements.add(row.refinement());
                    }
                }
                if (!retryRefinements.isEmpty()) {
                    printAmbiguitySummary(buildAmbiguitySummary(retryRefinements));
                }
            } else if (!refinements.isEmpty()) {
                printRefinementTable(refinements, refineWithTests);
                List<PromptRefinementService.PromptRefinementResult> refinementResults = new ArrayList<>();
                for (RefinementRow row : refinements) {
                    refinementResults.add(row.refinement());
                }
                printAmbiguitySummary(buildAmbiguitySummary(refinementResults));
            }

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("generationOptions", Map.of(
                    "promptProfile", effectiveProfile.name(),
                    "includeProjectContext", includeProjectContext,
                    "group", selectedGroupValue,
                    "includeJpaGuidelines", includeJpaGuidelines == null ? "default" : includeJpaGuidelines,
                    "refinePrompt", refinePrompt == null ? "default" : refinePrompt,
                    "refineOnFailure", refineOnFailure,
                    "refineWithFeedback", refineWithFeedback,
                    "refineWithTests", refineWithTests
            ));
            response.put("selectedGroup", selectedGroupValue);
            response.put("resolvedTestCasesDir", resolvedTestDir.toString());
            response.put("totalTests", totalPassed + totalFailed);
            response.put("totalPassed", totalPassed);
            response.put("totalFailed", totalFailed);
            response.put("results", results);
            response.put("firstFailureDenominator", firstFailureDenominator);
            response.put("firstFailureDistribution", buildFirstFailureDistribution(firstFailureCounts, firstFailureDenominator));
            response.put("firstFailureErrorCodeDistribution", firstFailureErrorCodeDistribution);
            response.put("table2", table2);
            return response;
        } catch (Throwable e) {
            // Throwable, not just Exception, for the same reason as the per-file catch below —
            // this is the outermost safety net for the whole batch (e.g. covers a failure in
            // dropAllPublicTables()/findYamlTestFiles() before the per-file loop even starts).
            System.err.println("[ERROR] Unexpected error in runAllTests: " + e.getClass().getSimpleName() + " - " + e.getMessage());
            e.printStackTrace();
            // Return error response without throwing
            return Map.of(
                    "error", "Test execution failed",
                    "message", e.getMessage(),
                    "type", e.getClass().getSimpleName(),
                    "totalTests", 0,
                    "totalPassed", 0,
                    "totalFailed", 0,
                    "results", List.of()
            );
        }
    }

    private record ModeOutcome(int passed,
                               int failed,
                               FailureDetail firstFailure,
                               PromptRefinementService.PromptRefinementResult refinement,
                               boolean sameAsBaseline,
                               String crash) {
        boolean allPassed() {
            return crash == null && failed == 0;
        }
    }

    private record ComparisonRow(String fileName,
                                 PromptRefinementService.PromptRefinementResult detection,
                                 Map<RunMode, ModeOutcome> outcomes) {
    }

    /**
     * Runs every test file under each of the given modes (see {@link RunMode}) and prints a comparison.
     * Modes 2 and 3 share one ambiguity detection per file. When the baseline is part of the run and the prompt
     * is not refined (not ambiguous), modes 2/3 reuse the baseline result instead of regenerating the same
     * prompt, so a difference between modes can only come from a different prompt.
     */
    public Map<String, Object> runModes(PromptProfile promptProfile,
                                        boolean includeProjectContext,
                                        String group,
                                        Boolean includeJpaGuidelines,
                                        List<RunMode> modes) {
        try {
            PromptProfile effectiveProfile = promptProfile == null ? PromptProfile.ENHANCED : promptProfile;
            String selectedGroup = normalizeGroup(group);
            Path resolvedTestDir = resolveTestCasesDir(selectedGroup);
            String selectedGroupValue = selectedGroup == null ? "default" : selectedGroup;

            System.out.println("\n╔════════════════════════════════════════════════════╗");
            System.out.println("║       STARTING MODE COMPARISON RUN                 ║");
            System.out.println("╚════════════════════════════════════════════════════╝\n");
            System.out.println("Prompt profile: " + effectiveProfile + ", includeProjectContext=" + includeProjectContext);
            System.out.println("Selected test group: " + selectedGroupValue + ", directory=" + resolvedTestDir);
            System.out.println("Modes:");
            for (RunMode mode : modes) {
                System.out.println("  " + mode.getNumber() + ". " + mode.getLabel() + " - " + mode.getDescription());
            }

            if (dropAllTablesBeforeRunAll) {
                databaseCleanupService.dropAllPublicTables();
            } else {
                truncateTablesFromTestCases(resolvedTestDir);
            }

            List<Path> testFiles = findYamlTestFiles(resolvedTestDir);
            if (testFiles.isEmpty()) {
                System.out.println("❌ No test files found in " + resolvedTestDir.toAbsolutePath());
                return Map.of("error", "No test files found", "selectedGroup", selectedGroupValue);
            }

            boolean hasBaseline = modes.contains(RunMode.BASELINE);
            List<ComparisonRow> rows = new ArrayList<>();
            for (Path testFile : testFiles) {
                String fileName = toRelativePath(resolvedTestDir, testFile);
                System.out.println("\n━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━");
                System.out.println("📄 Executing: " + fileName);
                System.out.println("━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━");

                PromptRefinementService.PromptRefinementResult[] detection = new PromptRefinementService.PromptRefinementResult[1];
                Map<RunMode, ModeOutcome> outcomes = new EnumMap<>(RunMode.class);
                for (RunMode mode : modes) {
                    System.out.println("\n▶ Mode " + mode.getNumber() + " - " + mode.getLabel() + " (" + mode.getDescription() + ")");
                    ModeOutcome outcome = runMode(testFile, mode, effectiveProfile, includeProjectContext,
                            includeJpaGuidelines, detection, hasBaseline ? outcomes.get(RunMode.BASELINE) : null);
                    outcomes.put(mode, outcome);
                    System.out.println("  ⇒ Mode " + mode.getNumber() + " result: " + outcomeCell(outcome));
                }
                rows.add(new ComparisonRow(fileName, detection[0], outcomes));
            }

            printComparisonTable(rows, modes);
            printComparisonPrompts(rows, modes);
            printComparisonSummary(rows, modes);

            List<PromptRefinementService.PromptRefinementResult> ambiguity = new ArrayList<>();
            for (ComparisonRow row : rows) {
                PromptRefinementService.PromptRefinementResult r = refinementFor(row, RunMode.REFINE_WITH_TESTS);
                if (r == null) {
                    r = refinementFor(row, RunMode.REFINE_WITHOUT_TESTS);
                }
                if (r == null) {
                    r = row.detection();
                }
                if (r != null) {
                    ambiguity.add(r);
                }
            }
            if (!ambiguity.isEmpty()) {
                printAmbiguitySummary(buildAmbiguitySummary(ambiguity));
            }

            RunMode taxonomyMode = modes.get(0);
            Map<FailureLevel, Integer> levelCounts = initializeFailureCounts();
            Map<ErrorCode, Integer> codeCounts = initializeErrorCodeCounts();
            int denominator = 0;
            for (ComparisonRow row : rows) {
                ModeOutcome o = row.outcomes().get(taxonomyMode);
                if (o != null && !o.allPassed()) {
                    denominator++;
                    FailureDetail fd = o.firstFailure();
                    levelCounts.merge(fd != null ? fd.getLevel() : FailureLevel.UNCLASSIFIED, 1, Integer::sum);
                    codeCounts.merge(fd != null ? fd.getErrorCode() : ErrorCode.UNCLASSIFIED, 1, Integer::sum);
                }
            }
            System.out.println("\n(Failure taxonomy below: mode " + taxonomyMode.getNumber() + " - " + taxonomyMode.getLabel() + ")");
            printTable2(buildTable2(levelCounts, denominator));
            printErrorCodeDistribution(buildFirstFailureErrorCodeDistribution(codeCounts, denominator));

            Map<String, Object> perMode = new LinkedHashMap<>();
            for (RunMode mode : modes) {
                int filesPassed = 0;
                for (ComparisonRow row : rows) {
                    if (row.outcomes().get(mode).allPassed()) {
                        filesPassed++;
                    }
                }
                perMode.put(mode.name(), Map.of("filesPassed", filesPassed, "files", rows.size()));
            }
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("modes", modes.stream().map(RunMode::name).toList());
            response.put("selectedGroup", selectedGroupValue);
            response.put("results", perMode);
            return response;
        } catch (Throwable e) {
            System.err.println("[ERROR] Unexpected error in runModes: " + e.getClass().getSimpleName() + " - " + e.getMessage());
            e.printStackTrace();
            return Map.of("error", "Test execution failed", "message", String.valueOf(e.getMessage()));
        }
    }

    private ModeOutcome runMode(Path testFile,
                                RunMode mode,
                                PromptProfile profile,
                                boolean includeProjectContext,
                                Boolean includeJpaGuidelines,
                                PromptRefinementService.PromptRefinementResult[] detection,
                                ModeOutcome baseline) {
        Function<TestCase, PromptRefinementService.PromptRefinementResult> transform = switch (mode) {
            case BASELINE -> null;
            case REFINE_WITH_TESTS, REFINE_WITHOUT_TESTS -> testCase -> {
                if (detection[0] == null) {
                    detection[0] = promptRefinementService.detectAmbiguity(testCase.getPrompt());
                }
                return promptRefinementService.refineDetected(detection[0], testCase.getTests(),
                        mode == RunMode.REFINE_WITH_TESTS);
            };
            case TESTS_IN_PROMPT -> testCase ->
                    promptRefinementService.appendTestCases(testCase.getPrompt(), testCase.getTests());
        };
        boolean reuseBaseline = baseline != null
                && (mode == RunMode.REFINE_WITH_TESTS || mode == RunMode.REFINE_WITHOUT_TESTS);
        try {
            TestCaseExecutorService.TestCaseResult result = testCaseExecutorService.executeWithPromptTransform(
                    testFile, profile, includeProjectContext, includeJpaGuidelines, transform, reuseBaseline);
            databaseCleanupService.dropAllPublicTables();
            PromptRefinementService.PromptRefinementResult refinement = result.getPromptRefinement();
            if (reuseBaseline && refinement != null && !refinement.isRefined()) {
                System.out.println("  Prompt not refined; reusing the baseline result.");
                return new ModeOutcome(baseline.passed(), baseline.failed(), baseline.firstFailure(), refinement,
                        true, baseline.crash());
            }
            return new ModeOutcome(result.getPassed(), result.getFailed(), result.getFirstFailure(), refinement,
                    false, null);
        } catch (Throwable e) {
            System.out.println("❌ Mode " + mode.getNumber() + " crashed: " + e.getMessage());
            printStackTraceIndented(e, "   ");
            try {
                databaseCleanupService.dropAllPublicTables();
            } catch (Throwable ignored) {
                // cleanup failure must not stop the batch
            }
            FailureDetail failureDetail = ErrorClassifier.classify("runner", e, e.getMessage());
            return new ModeOutcome(0, 1, failureDetail, null, false,
                    e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private PromptRefinementService.PromptRefinementResult refinementFor(ComparisonRow row, RunMode mode) {
        ModeOutcome o = row.outcomes().get(mode);
        return o != null ? o.refinement() : null;
    }

    private String outcomeCell(ModeOutcome o) {
        if (o == null) {
            return "";
        }
        if (o.crash() != null && !o.sameAsBaseline()) {
            return "CRASH";
        }
        String cell = (o.allPassed() ? "PASS " : "FAIL ") + o.passed() + "/" + (o.passed() + o.failed());
        return o.sameAsBaseline() ? cell + " (=1)" : cell;
    }

    private void printComparisonTable(List<ComparisonRow> rows, List<RunMode> modes) {
        boolean refines = modes.contains(RunMode.REFINE_WITH_TESTS) || modes.contains(RunMode.REFINE_WITHOUT_TESTS);
        List<Integer> widths = new ArrayList<>(List.of(3, 30, 11));
        List<String> header = new ArrayList<>(List.of("#", "Test file", "Ambiguities"));
        for (RunMode mode : modes) {
            widths.add(17);
            header.add(mode.getNumber() + " " + mode.getLabel());
        }
        if (refines) {
            widths.add(11);
            header.add("Leak?");
        }
        int[] w = widths.stream().mapToInt(Integer::intValue).toArray();

        System.out.println("\n\nMODE COMPARISON TABLE");
        String border = tableBorder(w);
        System.out.println(border);
        printTableRow(w, header.toArray(new String[0]));
        System.out.println(border.replace('-', '='));
        int index = 1;
        for (ComparisonRow row : rows) {
            List<String> cells = new ArrayList<>();
            cells.add(String.valueOf(index++));
            cells.add(row.fileName().substring(row.fileName().lastIndexOf('/') + 1));
            cells.add(row.detection() == null ? "-"
                    : row.detection().getError() != null ? "ERROR" : ambiguityCell(row.detection()));
            for (RunMode mode : modes) {
                cells.add(outcomeCell(row.outcomes().get(mode)));
            }
            if (refines) {
                List<String> leaks = new ArrayList<>();
                for (RunMode mode : List.of(RunMode.REFINE_WITH_TESTS, RunMode.REFINE_WITHOUT_TESTS)) {
                    if (modes.contains(mode)) {
                        PromptRefinementService.PromptRefinementResult r = refinementFor(row, mode);
                        leaks.add(mode.getNumber() + ":" + (r == null || !r.isRefined() ? "-" : r.isLeaking() ? "YES" : "NO"));
                    }
                }
                cells.add(String.join(" ", leaks));
            }
            printTableRow(w, cells.toArray(new String[0]));
            System.out.println(border);
        }
        System.out.println("Ambiguities: issues found by the detector (prompt only), followed by their category numbers "
                + "(1=Formula, 2=Convention, 3=Aggregation, 4=Scale/unit, 5=Edge case, 6=Contradictory).");
        System.out.println("(=1): prompt was not refined, so the mode reuses the baseline result instead of regenerating.");
        if (refines) {
            System.out.println("Leak?: per refinement mode, YES = the refined prompt contains expected test value(s) "
                    + "that the original did not. In mode 3 the LLM never saw the tests, so a YES there is a false alarm.");
        }
    }

    private void printComparisonPrompts(List<ComparisonRow> rows, List<RunMode> modes) {
        List<RunMode> refineModes = new ArrayList<>();
        for (RunMode mode : List.of(RunMode.REFINE_WITH_TESTS, RunMode.REFINE_WITHOUT_TESTS)) {
            if (modes.contains(mode)) {
                refineModes.add(mode);
            }
        }
        if (refineModes.isEmpty()) {
            return;
        }
        List<Integer> widths = new ArrayList<>(List.of(3, 30, 44));
        List<String> header = new ArrayList<>(List.of("#", "Test file", "Before refinement (original)"));
        for (RunMode mode : refineModes) {
            widths.add(44);
            header.add(mode == RunMode.REFINE_WITH_TESTS ? "After refinement WITH test cases (2)"
                    : "After refinement WITHOUT test cases (3)");
        }
        int[] w = widths.stream().mapToInt(Integer::intValue).toArray();

        System.out.println("\n\nPROMPTS BEFORE / AFTER REFINEMENT");
        String border = tableBorder(w);
        System.out.println(border);
        printTableRow(w, header.toArray(new String[0]));
        System.out.println(border.replace('-', '='));
        int index = 1;
        for (ComparisonRow row : rows) {
            List<String> cells = new ArrayList<>();
            cells.add(String.valueOf(index++));
            cells.add(row.fileName().substring(row.fileName().lastIndexOf('/') + 1));
            String original = row.detection() != null ? row.detection().getOriginalPrompt() : "";
            cells.add(original);
            for (RunMode mode : refineModes) {
                PromptRefinementService.PromptRefinementResult r = refinementFor(row, mode);
                cells.add(r == null ? "(mode crashed)"
                        : r.isRefined() ? r.getRefinedPrompt()
                        : r.getError() != null ? "(not refined) " + r.getError()
                        : "(not ambiguous; original prompt used)");
            }
            printTableRow(w, cells.toArray(new String[0]));
            System.out.println(border);
        }
    }

    private void printComparisonSummary(List<ComparisonRow> rows, List<RunMode> modes) {
        boolean hasBaseline = modes.contains(RunMode.BASELINE);
        int files = rows.size();
        System.out.println("\n\nMODE COMPARISON SUMMARY (" + files + " test files)");
        String line = "-".repeat(hasBaseline ? 100 : 72);
        System.out.println(line);
        if (hasBaseline) {
            System.out.printf("%-22s %-22s %-24s %14s %14s%n", "Mode", "Files fully passed", "Scenarios passed",
                    "Fixed vs 1", "Broken vs 1");
        } else {
            System.out.printf("%-22s %-22s %-24s%n", "Mode", "Files fully passed", "Scenarios passed");
        }
        System.out.println(line);
        for (RunMode mode : modes) {
            int filesPassed = 0;
            int scenariosPassed = 0;
            int scenarios = 0;
            int fixed = 0;
            int broken = 0;
            for (ComparisonRow row : rows) {
                ModeOutcome o = row.outcomes().get(mode);
                if (o.allPassed()) {
                    filesPassed++;
                }
                scenariosPassed += o.passed();
                scenarios += o.passed() + o.failed();
                if (hasBaseline && mode != RunMode.BASELINE) {
                    boolean base = row.outcomes().get(RunMode.BASELINE).allPassed();
                    if (!base && o.allPassed()) {
                        fixed++;
                    } else if (base && !o.allPassed()) {
                        broken++;
                    }
                }
            }
            String filesCell = String.format("%d/%d (%.2f%%)", filesPassed, files, percent(filesPassed, files));
            String scenarioCell = String.format("%d/%d (%.2f%%)", scenariosPassed, scenarios, percent(scenariosPassed, scenarios));
            String name = mode.getNumber() + " " + mode.getLabel();
            if (hasBaseline) {
                boolean isBase = mode == RunMode.BASELINE;
                System.out.printf("%-22s %-22s %-24s %14s %14s%n", name, filesCell, scenarioCell,
                        isBase ? "-" : String.valueOf(fixed), isBase ? "-" : String.valueOf(broken));
            } else {
                System.out.printf("%-22s %-22s %-24s%n", name, filesCell, scenarioCell);
            }
        }
        System.out.println(line);
        if (hasBaseline) {
            System.out.println("Fixed vs 1: files that fail in the baseline but fully pass in this mode. "
                    + "Broken vs 1: files that pass in the baseline but fail in this mode.");
        }
    }

    private String normalizeGroup(String group) {
        if (group == null || group.isBlank()) {
            return null;
        }
        String value = group.trim();
        if (!value.matches("[a-z0-9-]+")) {
            throw new IllegalArgumentException("Invalid group: " + group + ". Allowed pattern: [a-z0-9-]+");
        }
        return value;
    }

    private Path resolveTestCasesDir(String normalizedGroup) {
        Path root = testCasesRootDir.toAbsolutePath().normalize();
        Path resolved = normalizedGroup == null ? root : root.resolve(normalizedGroup).normalize();

        if (!resolved.startsWith(root)) {
            throw new IllegalArgumentException("Invalid group path");
        }
        if (!Files.isDirectory(resolved)) {
            throw new IllegalArgumentException("Test case group directory not found: " + resolved);
        }
        return resolved;
    }

    private Map<ErrorCode, Integer> initializeErrorCodeCounts() {
        Map<ErrorCode, Integer> counts = new EnumMap<>(ErrorCode.class);
        for (ErrorCode errorCode : ErrorCode.values()) {
            counts.put(errorCode, 0);
        }
        return counts;
    }

    private Map<FailureLevel, Integer> initializeFailureCounts() {
        Map<FailureLevel, Integer> counts = new EnumMap<>(FailureLevel.class);
        counts.put(FailureLevel.LEVEL_1_GENERATION_EXTRACTION, 0);
        counts.put(FailureLevel.LEVEL_2_COMPILATION, 0);
        counts.put(FailureLevel.LEVEL_3_SPRING_CONTEXT_INIT, 0);
        counts.put(FailureLevel.LEVEL_4_PERSISTENCE_DATABASE, 0);
        counts.put(FailureLevel.LEVEL_5_FUNCTIONAL_MERGED, 0);
        counts.put(FailureLevel.UNCLASSIFIED, 0);
        return counts;
    }

    private List<Map<String, Object>> buildFirstFailureDistribution(Map<FailureLevel, Integer> counts, int denominator) {
        List<FailureLevel> order = List.of(
                FailureLevel.LEVEL_1_GENERATION_EXTRACTION,
                FailureLevel.LEVEL_2_COMPILATION,
                FailureLevel.LEVEL_3_SPRING_CONTEXT_INIT,
                FailureLevel.LEVEL_4_PERSISTENCE_DATABASE,
                FailureLevel.LEVEL_5_FUNCTIONAL_MERGED,
                FailureLevel.UNCLASSIFIED
        );

        List<Map<String, Object>> distribution = new ArrayList<>();
        for (FailureLevel level : order) {
            int frequency = counts.getOrDefault(level, 0);
            double percentage = denominator == 0 ? 0.0 : (frequency * 100.0) / denominator;

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("level", level.name());
            row.put("category", level.getLabel());
            row.put("frequency", frequency);
            row.put("percentage", Math.round(percentage * 100.0) / 100.0);
            distribution.add(row);
        }
        return distribution;
    }

    private List<Map<String, Object>> buildFirstFailureErrorCodeDistribution(Map<ErrorCode, Integer> counts, int denominator) {
        List<Map<String, Object>> distribution = new ArrayList<>();
        for (ErrorCode errorCode : ErrorCode.values()) {
            int frequency = counts.getOrDefault(errorCode, 0);
            double percentage = denominator == 0 ? 0.0 : (frequency * 100.0) / denominator;

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("errorCode", errorCode.name());
            row.put("category", errorCode.getLevel().getLabel());
            row.put("frequency", frequency);
            row.put("percentage", Math.round(percentage * 100.0) / 100.0);
            distribution.add(row);
        }
        return distribution;
    }

    private Map<String, Object> buildTable2(Map<FailureLevel, Integer> counts, int denominator) {
        List<Map<String, Object>> rows = new ArrayList<>();
        List<FailureLevel> orderedLevels = List.of(
                FailureLevel.LEVEL_1_GENERATION_EXTRACTION,
                FailureLevel.LEVEL_2_COMPILATION,
                FailureLevel.LEVEL_3_SPRING_CONTEXT_INIT,
                FailureLevel.LEVEL_4_PERSISTENCE_DATABASE,
                FailureLevel.LEVEL_5_FUNCTIONAL_MERGED
        );

        for (FailureLevel level : orderedLevels) {
            int frequency = counts.getOrDefault(level, 0);
            double percentage = denominator == 0 ? 0.0 : (frequency * 100.0) / denominator;

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("errorCategory", level.getLabel());
            row.put("frequency", frequency);
            row.put("percentage", Math.round(percentage * 100.0) / 100.0);
            rows.add(row);
        }

        Map<String, Object> table2 = new LinkedHashMap<>();
        table2.put("title", "TABLE 2. DISTRIBUTION OF FIRST FAILURES IN GENERATED SPRING BOOT APPLICATIONS");
        table2.put("sampleSize", denominator);
        table2.put("rows", rows);
        table2.put("unclassifiedFrequency", counts.getOrDefault(FailureLevel.UNCLASSIFIED, 0));
        return table2;
    }

    @SuppressWarnings("unchecked")
    private void printTable2(Map<String, Object> table2) {
        System.out.println("\nTABLE 2. DISTRIBUTION OF FIRST FAILURES IN GENERATED SPRING BOOT APPLICATIONS");
        System.out.println("N = " + table2.getOrDefault("sampleSize", 0));
        System.out.println("--------------------------------------------------------------------------");
        System.out.printf("%-36s %10s %12s%n", "Error Category", "Frequency", "Percentage");
        System.out.println("--------------------------------------------------------------------------");

        List<Map<String, Object>> rows = (List<Map<String, Object>>) table2.getOrDefault("rows", List.of());
        for (Map<String, Object> row : rows) {
            String category = String.valueOf(row.getOrDefault("errorCategory", ""));
            int frequency = ((Number) row.getOrDefault("frequency", 0)).intValue();
            double percentage = ((Number) row.getOrDefault("percentage", 0.0)).doubleValue();
            System.out.printf("%-36s %10d %11.2f%%%n", category, frequency, percentage);
        }

        System.out.println("--------------------------------------------------------------------------");
        System.out.println("Unclassified: " + table2.getOrDefault("unclassifiedFrequency", 0));
    }

    private void printErrorCodeDistribution(List<Map<String, Object>> rows) {
        System.out.println("\nFIRST-FAILURE SUBTYPE DISTRIBUTION (ERROR CODES)");
        System.out.println("--------------------------------------------------------------------------------------");
        System.out.printf("%-34s %-24s %8s %10s%n", "Error Code", "Category", "Frequency", "Percentage");
        System.out.println("--------------------------------------------------------------------------------------");

        for (Map<String, Object> row : rows) {
            int frequency = ((Number) row.getOrDefault("frequency", 0)).intValue();
            if (frequency <= 0) {
                continue;
            }
            String errorCode = String.valueOf(row.getOrDefault("errorCode", ""));
            String category = String.valueOf(row.getOrDefault("category", ""));
            double percentage = ((Number) row.getOrDefault("percentage", 0.0)).doubleValue();
            System.out.printf("%-34s %-24s %8d %9.2f%%%n", errorCode, category, frequency, percentage);
        }
    }

    /**
     * Counts, over every prompt that went through the refinement step, how many were flagged ambiguous,
     * how many were rewritten, and how often each ambiguity category was reported. A prompt can carry
     * several categories, so the category percentages can add up to more than 100%.
     */
    private Map<String, Object> buildAmbiguitySummary(Collection<PromptRefinementService.PromptRefinementResult> refinements) {
        int checked = refinements.size();
        int ambiguous = 0;
        int refined = 0;
        int errors = 0;
        Map<AmbiguityCategory, Integer> counts = new EnumMap<>(AmbiguityCategory.class);
        for (AmbiguityCategory category : AmbiguityCategory.values()) {
            counts.put(category, 0);
        }
        for (PromptRefinementService.PromptRefinementResult r : refinements) {
            if (r.isAmbiguous()) {
                ambiguous++;
            }
            if (r.isRefined()) {
                refined++;
            }
            if (r.getError() != null) {
                errors++;
            }
            for (AmbiguityCategory category : r.getCategories()) {
                counts.merge(category, 1, Integer::sum);
            }
        }

        int totalIssues = 0;
        for (int count : counts.values()) {
            totalIssues += count;
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (AmbiguityCategory category : AmbiguityCategory.values()) {
            int frequency = counts.get(category);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("number", category.getNumber());
            row.put("category", category.name());
            row.put("label", category.getLabel());
            row.put("frequency", frequency);
            row.put("percentageOfChecked", percent(frequency, checked));
            row.put("percentageOfAmbiguous", percent(frequency, ambiguous));
            row.put("percentageOfIssues", percent(frequency, totalIssues));
            rows.add(row);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("promptsChecked", checked);
        summary.put("ambiguous", ambiguous);
        summary.put("ambiguousPercentage", percent(ambiguous, checked));
        summary.put("refined", refined);
        summary.put("refinedPercentage", percent(refined, checked));
        summary.put("errors", errors);
        summary.put("totalIssues", totalIssues);
        summary.put("rows", rows);
        return summary;
    }

    private double percent(int frequency, int denominator) {
        double percentage = denominator == 0 ? 0.0 : (frequency * 100.0) / denominator;
        return Math.round(percentage * 100.0) / 100.0;
    }

    private record RetryRow(String fileName,
                            PromptRefinementService.PromptRefinementResult refinement,
                            int firstPassed,
                            int firstFailed,
                            boolean retried,
                            int retryPassed,
                            int retryFailed,
                            String retryError) {
    }

    private RetryRow retryWithRefinement(Path testFile,
                                         String fileName,
                                         PromptProfile profile,
                                         boolean includeProjectContext,
                                         Boolean includeJpaGuidelines,
                                         TestCaseExecutorService.TestCaseResult firstRun,
                                         boolean useFeedback,
                                         boolean withTests) {
        int firstPassed = firstRun.getPassed();
        int firstFailed = firstRun.getFailed();
        System.out.println(useFeedback
                ? "\n  ↻ Test failed with the original prompt; refining it from the test cases and the failed results"
                : "\n  ↻ Test failed with the original prompt; checking ambiguity and retrying with a refined prompt");
        try {
            TestCaseExecutorService.TestCaseResult retry = useFeedback
                    ? testCaseExecutorService.retryWithFeedbackRefinement(
                            testFile, profile, includeProjectContext, includeJpaGuidelines, firstRun, withTests)
                    : testCaseExecutorService.executeTestCase(
                            testFile, profile, includeProjectContext, includeJpaGuidelines, Boolean.TRUE, true, withTests);
            databaseCleanupService.dropAllPublicTables();
            PromptRefinementService.PromptRefinementResult refinement = retry.getPromptRefinement();
            boolean retried = refinement != null && refinement.isRefined();
            if (retried) {
                System.out.printf("  Retry with refined prompt: %s %d/%d%n",
                        retry.getFailed() == 0 ? "✅ PASSED" : "❌ FAILED",
                        retry.getPassed(), retry.getPassed() + retry.getFailed());
            }
            return new RetryRow(fileName, refinement, firstPassed, firstFailed, retried,
                    retry.getPassed(), retry.getFailed(), null);
        } catch (Throwable e) {
            System.out.println("  ❌ Retry with refined prompt crashed: " + e.getMessage());
            try {
                databaseCleanupService.dropAllPublicTables();
            } catch (Throwable ignored) {
                // cleanup failure must not stop the batch
            }
            return new RetryRow(fileName, null, firstPassed, firstFailed, false, 0, 0,
                    e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private static final int[] RETRY_TABLE_WIDTHS = {3, 30, 11, 40, 40, 10, 10, 8, 10};

    /** End-of-run table for the retry modes: only tests that failed with the original prompt. */
    private void printRetryTable(List<RetryRow> rows, int passedFirstTime, boolean useFeedback, boolean withTests) {
        String mode = (useFeedback ? "REFINE-WITH-FEEDBACK" : "REFINE-ON-FAILURE")
                + (withTests ? " [WITH TEST CASES]" : " [WITHOUT TEST CASES]");
        int refinedCount = 0;
        int fixed = 0;
        int fixedWithoutLeak = 0;
        int improved = 0;
        for (RetryRow row : rows) {
            if (row.retried()) {
                refinedCount++;
                if (row.retryFailed() == 0) {
                    fixed++;
                    if (!row.refinement().isLeaking()) {
                        fixedWithoutLeak++;
                    }
                } else if (row.retryPassed() > row.firstPassed()) {
                    improved++;
                }
            }
        }

        System.out.println("\n\n" + mode + " TABLE (tests that failed with the original prompt)");
        String border = tableBorder(RETRY_TABLE_WIDTHS);
        System.out.println(border);
        printTableRow(RETRY_TABLE_WIDTHS, "#", "Test file", "Ambiguities", "Before refinement", "After refinement",
                "Original", "Refined", "Fixed?", "Leak?");
        System.out.println(border.replace('-', '='));
        int index = 1;
        for (RetryRow row : rows) {
            PromptRefinementService.PromptRefinementResult r = row.refinement();
            String testName = row.fileName().substring(row.fileName().lastIndexOf('/') + 1);
            String original = "FAIL " + row.firstPassed() + "/" + (row.firstPassed() + row.firstFailed());
            String before = r != null ? r.getOriginalPrompt() : "";
            String ambiguities;
            String after;
            String refinedResult;
            String fixedCell;
            if (r == null) {
                ambiguities = "?";
                after = "(retry crashed) " + row.retryError();
                refinedResult = "-";
                fixedCell = "NO";
            } else {
                ambiguities = ambiguityCell(r);
                if (row.retried()) {
                    after = r.getRefinedPrompt();
                    int total = row.retryPassed() + row.retryFailed();
                    refinedResult = (row.retryFailed() == 0 ? "PASS " : "FAIL ") + row.retryPassed() + "/" + total;
                    fixedCell = row.retryFailed() == 0 ? "YES"
                            : row.retryPassed() > row.firstPassed() ? "BETTER"
                            : row.retryPassed() < row.firstPassed() ? "WORSE" : "NO";
                } else {
                    after = r.getError() != null ? "(not refined) " + r.getError()
                            : r.isAmbiguous() ? "(ambiguous but not refined; no retry)"
                            : useFeedback ? "(failure not caused by the prompt; no retry)"
                            : "(not ambiguous; no retry)";
                    refinedResult = "-";
                    fixedCell = "-";
                }
            }
            printTableRow(RETRY_TABLE_WIDTHS, String.valueOf(index++), testName, ambiguities, before, after,
                    original, refinedResult, fixedCell, leakCell(r));
            System.out.println(border);
        }

        int failedFirst = rows.size();
        int total = passedFirstTime + failedFirst;
        System.out.println("\n" + mode + " SUMMARY");
        System.out.printf("  Test files                         : %d%n", total);
        System.out.printf("  Passed with original prompt        : %d%n", passedFirstTime);
        System.out.printf("  Failed with original prompt        : %d%n", failedFirst);
        System.out.printf("  Refined and retried                : %d (%.2f%% of failed)%n", refinedCount, percent(refinedCount, failedFirst));
        System.out.printf("  Fixed by refinement (all pass)     : %d (%.2f%% of retried, %.2f%% of failed)%n",
                fixed, percent(fixed, refinedCount), percent(fixed, failedFirst));
        System.out.printf("  Fixed without leaking values       : %d (%.2f%% of failed)%n",
                fixedWithoutLeak, percent(fixedWithoutLeak, failedFirst));
        System.out.printf("  Improved but still failing         : %d%n", improved);
        System.out.printf("  Passing after refinement (overall) : %d/%d (%.2f%%, was %.2f%%)%n",
                passedFirstTime + fixed, total, percent(passedFirstTime + fixed, total), percent(passedFirstTime, total));
        System.out.println("Ambiguities: number of issues found, followed by their category numbers "
                + "(1=Formula, 2=Convention, 3=Aggregation, 4=Scale/unit, 5=Edge case, 6=Contradictory).");
        System.out.println("Fixed?: YES = all tests pass after refinement, BETTER = more pass, NO = same, WORSE = fewer, "
                + "- = not retried.");
        printLeakFootnote(rows.stream().map(RetryRow::refinement).toList());
    }

    private String ambiguityCell(PromptRefinementService.PromptRefinementResult r) {
        if (!r.isAmbiguous()) {
            return "0";
        }
        List<Integer> numbers = new ArrayList<>();
        for (AmbiguityCategory category : r.getCategories()) {
            numbers.add(category.getNumber());
        }
        return numbers.size() + (numbers.isEmpty() ? "" : " " + numbers);
    }

    private record RefinementRow(String fileName,
                                 PromptRefinementService.PromptRefinementResult refinement,
                                 int passed,
                                 int failed) {
    }

    private static final int[] REFINEMENT_TABLE_WIDTHS = {3, 32, 11, 44, 44, 7, 10, 10};

    /**
     * End-of-run table: one row per test file with the prompt before and after refinement, how many
     * ambiguity issues were found, whether the rewrite happened and whether the tests then passed.
     * Printed at the end so it survives when the per-test output has scrolled out of the console buffer.
     */
    private void printRefinementTable(List<RefinementRow> rows, boolean withTests) {
        System.out.println("\n\nPROMPT REFINEMENT TABLE (BEFORE / AFTER)"
                + (withTests ? " [WITH TEST CASES]" : " [WITHOUT TEST CASES]"));
        String border = tableBorder(REFINEMENT_TABLE_WIDTHS);
        System.out.println(border);
        printTableRow(REFINEMENT_TABLE_WIDTHS, "#", "Test file", "Ambiguities", "Before refinement", "After refinement",
                "Refined", "Tests", "Leak?");
        System.out.println(border.replace('-', '='));
        int index = 1;
        for (RefinementRow row : rows) {
            PromptRefinementService.PromptRefinementResult r = row.refinement();
            String ambiguities = ambiguityCell(r);
            String after = r.isRefined() ? r.getRefinedPrompt()
                    : r.getError() != null ? "(original kept) " + r.getError()
                    : r.isAmbiguous() ? "(original kept)"
                    : "(not ambiguous, original kept)";
            String refined = r.getError() != null ? "ERROR" : r.isRefined() ? "YES" : "NO";
            int total = row.passed() + row.failed();
            String tests = (row.failed() == 0 ? "PASS " : "FAIL ") + row.passed() + "/" + total;
            String testName = row.fileName().substring(row.fileName().lastIndexOf('/') + 1);
            printTableRow(REFINEMENT_TABLE_WIDTHS, String.valueOf(index++), testName, ambiguities, r.getOriginalPrompt(),
                    after, refined, tests, leakCell(r));
            System.out.println(border);
        }
        System.out.println("Ambiguities: number of issues found, followed by their category numbers "
                + "(1=Formula, 2=Convention, 3=Aggregation, 4=Scale/unit, 5=Edge case, 6=Contradictory).");
        System.out.println("Refined: YES = the refined prompt was used for generation. "
                + "Tests: result of the generated code against the test cases.");
        printLeakFootnote(rows.stream().map(RefinementRow::refinement).toList());
    }

    private String leakCell(PromptRefinementService.PromptRefinementResult r) {
        if (r == null || !r.isRefined()) {
            return "-";
        }
        return r.getLeakedValues().isEmpty() ? "NO" : "YES " + String.join(", ", r.getLeakedValues());
    }

    private void printLeakFootnote(List<PromptRefinementService.PromptRefinementResult> refinements) {
        int refinedCount = 0;
        int leaking = 0;
        for (PromptRefinementService.PromptRefinementResult r : refinements) {
            if (r != null && r.isRefined()) {
                refinedCount++;
                if (r.isLeaking()) {
                    leaking++;
                }
            }
        }
        System.out.printf("Leak?: YES = the refined prompt contains expected test value(s) that the original did not "
                + "(trivial values 0, 1, -1, 100 ignored). Leaking refined prompts: %d/%d (%.2f%%)%n",
                leaking, refinedCount, percent(leaking, refinedCount));
    }

    private String tableBorder(int[] widths) {
        StringBuilder sb = new StringBuilder("+");
        for (int width : widths) {
            sb.append("-".repeat(width + 2)).append('+');
        }
        return sb.toString();
    }

    private void printTableRow(int[] widths, String... cells) {
        List<List<String>> wrapped = new ArrayList<>();
        int height = 1;
        for (int i = 0; i < cells.length; i++) {
            List<String> lines = wrapCell(cells[i], widths[i]);
            wrapped.add(lines);
            height = Math.max(height, lines.size());
        }
        for (int line = 0; line < height; line++) {
            StringBuilder sb = new StringBuilder("|");
            for (int i = 0; i < cells.length; i++) {
                List<String> lines = wrapped.get(i);
                String text = line < lines.size() ? lines.get(line) : "";
                sb.append(' ').append(String.format("%-" + widths[i] + "s", text)).append(" |");
            }
            System.out.println(sb);
        }
    }

    /** Word-wraps text to the given width; words longer than the width are split. */
    private List<String> wrapCell(String text, int width) {
        List<String> lines = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String word : String.valueOf(text).trim().split("\\s+")) {
            while (word.length() > width) {
                if (current.length() > 0) {
                    lines.add(current.toString());
                    current.setLength(0);
                }
                lines.add(word.substring(0, width));
                word = word.substring(width);
            }
            if (current.length() > 0 && current.length() + 1 + word.length() > width) {
                lines.add(current.toString());
                current.setLength(0);
            }
            if (current.length() > 0) {
                current.append(' ');
            }
            current.append(word);
        }
        if (current.length() > 0 || lines.isEmpty()) {
            lines.add(current.toString());
        }
        return lines;
    }

    @SuppressWarnings("unchecked")
    private void printAmbiguitySummary(Map<String, Object> summary) {
        System.out.println("\nAMBIGUITY CATEGORY DISTRIBUTION (PROMPT REFINEMENT)");
        System.out.printf("Prompts checked: %s | Ambiguous: %s (%.2f%%) | Refined: %s (%.2f%%) | Errors: %s%n",
                summary.get("promptsChecked"),
                summary.get("ambiguous"), ((Number) summary.get("ambiguousPercentage")).doubleValue(),
                summary.get("refined"), ((Number) summary.get("refinedPercentage")).doubleValue(),
                summary.get("errors"));
        String line = "-".repeat(101);
        System.out.println(line);
        System.out.printf("%-3s %-42s %9s %12s %14s %14s%n",
                "#", "Ambiguity Category", "Frequency", "% of checked", "% of ambiguous", "% of issues");
        System.out.println(line);

        List<Map<String, Object>> rows = (List<Map<String, Object>>) summary.getOrDefault("rows", List.of());
        for (Map<String, Object> row : rows) {
            System.out.printf("%-3s %-42s %9d %11.2f%% %13.2f%% %13.2f%%%n",
                    row.get("number"),
                    row.get("label"),
                    ((Number) row.get("frequency")).intValue(),
                    ((Number) row.get("percentageOfChecked")).doubleValue(),
                    ((Number) row.get("percentageOfAmbiguous")).doubleValue(),
                    ((Number) row.get("percentageOfIssues")).doubleValue());
        }
        System.out.println(line);
        int totalIssues = ((Number) summary.get("totalIssues")).intValue();
        System.out.printf("%-46s %9d %12s %14s %13.2f%%%n", "Total ambiguity issues", totalIssues, "", "",
                totalIssues == 0 ? 0.0 : 100.0);
        System.out.println(line);
        System.out.println("% of checked / % of ambiguous: share of prompts with that category. A prompt can have several");
        System.out.println("  categories, so these columns can sum to more than 100%.");
        System.out.println("% of issues: share of all ambiguity issues found (unit = issue, not prompt). Sums to 100%.");
    }

    private void truncateTablesFromTestCases(Path testCasesDir) {
        List<Path> testFiles = findYamlTestFiles(testCasesDir);
        Set<String> tableNames = new HashSet<>();
        Yaml yaml = new Yaml();
        Pattern pattern = Pattern.compile("table called \\\"(\\w+)\\\"");

        if (testFiles.isEmpty()) {
            return;
        }

        for (Path testFile : testFiles) {
            try (FileInputStream fis = new FileInputStream(testFile.toFile())) {
                Map<String, Object> data = yaml.load(fis);
                String prompt = (String) data.get("prompt");
                if (prompt != null) {
                    Matcher m = pattern.matcher(prompt);
                    if (m.find()) {
                        tableNames.add(m.group(1));
                    }
                }
            } catch (Exception e) {
                System.out.println("Failed to parse " + toRelativePath(testCasesDir, testFile) + ": " + e.getMessage());
            }
        }

        for (String table : tableNames) {
            try {
                databaseCleanupService.truncateTable(table);
                System.out.println("Truncated table: " + table);
            } catch (Exception e) {
                System.out.println("Failed to truncate table " + table + ": " + e.getMessage());
            }
        }
    }

    private List<Path> findYamlTestFiles(Path testCasesDir) {
        List<Path> testFiles = new ArrayList<>();
        try (var paths = Files.walk(testCasesDir)) {
            paths.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".yaml"))
                    .sorted()
                    .forEach(testFiles::add);
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to read test cases from " + testCasesDir, e);
        }
        return testFiles;
    }

    private String toRelativePath(Path root, Path file) {
        try {
            return root.toAbsolutePath().normalize().relativize(file.toAbsolutePath().normalize()).toString();
        } catch (Exception e) {
            return file.toAbsolutePath().normalize().toString();
        }
    }

    private void printStackTraceIndented(Throwable throwable, String indent) {
        if (throwable == null) {
            return;
        }
        StringWriter sw = new StringWriter();
        throwable.printStackTrace(new PrintWriter(sw));
        String formatted = sw.toString().replace("\n", "\n" + indent).trim();
        System.out.println(indent + formatted);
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

            if (failed > 0) {
                Object rawScenarios = result.get("scenarioResults");
                if (rawScenarios instanceof List<?> scenarios) {
                    for (Object item : scenarios) {
                        if (item instanceof TestCaseExecutorService.ScenarioResult scenario
                                && scenario.getLlmNotes() != null
                                && !scenario.getLlmNotes().isBlank()) {
                            System.out.println("   LLM note: " + firstLine(scenario.getLlmNotes()));
                            break;
                        }
                    }
                }
            }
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

    private String firstLine(String text) {
        if (text == null || text.isBlank()) {
            return "N/A";
        }
        int idx = text.indexOf('\n');
        String line = idx >= 0 ? text.substring(0, idx) : text;
        return line.length() > 180 ? line.substring(0, 180) + "..." : line;
    }
}