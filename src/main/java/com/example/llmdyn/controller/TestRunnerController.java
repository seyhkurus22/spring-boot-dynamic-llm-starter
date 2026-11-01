package com.example.llmdyn.controller;

import com.example.llmdyn.model.PromptProfile;
import com.example.llmdyn.model.RunMode;
import com.example.llmdyn.service.ConsoleCapture;
import com.example.llmdyn.service.TestRunner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

@RestController
@RequestMapping("/api/test-runner")
public class TestRunnerController {

    private static final DateTimeFormatter RUN_LOG_TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");

    private final TestRunner testRunner;
    private final Path runLogDir;

    public TestRunnerController(TestRunner testRunner,
                                @Value("${testcases.run-log-dir:research-results/run-logs}") String runLogDir) {
        this.testRunner = testRunner;
        this.runLogDir = Path.of(runLogDir);
    }

    @GetMapping("/run-all")
    public ResponseEntity<?> runAllTests(
            @RequestParam(name = "promptProfile", required = false) String promptProfileRaw,
            @RequestParam(name = "includeProjectContext", required = false) Boolean includeProjectContext,
            @RequestParam(name = "group", required = false) String group,
            @RequestParam(name = "includeJpaGuidelines", required = false) Boolean includeJpaGuidelines,
            @RequestParam(name = "refinePrompt", required = false) Boolean refinePrompt,
            @RequestParam(name = "refineOnFailure", required = false, defaultValue = "false") boolean refineOnFailure,
            @RequestParam(name = "refineWithFeedback", required = false, defaultValue = "false") boolean refineWithFeedback,
            @RequestParam(name = "refineWithTests", required = false, defaultValue = "true") boolean refineWithTests,
            @RequestParam(name = "mode", required = false) String mode
    ) {
        PromptProfile promptProfile = PromptProfile.from(promptProfileRaw);
        boolean effectiveIncludeProjectContext = includeProjectContext == null || includeProjectContext;
        if (mode != null && !mode.isBlank()) {
            // mode=1..4, a comma list such as 1,4, or all; replaces the refine* flags.
            List<RunMode> modes = RunMode.parse(mode);
            return ResponseEntity.ok(withRunLog(group, "mode-" + mode.replaceAll("[^A-Za-z0-9_-]", "-"), () ->
                    testRunner.runModes(promptProfile, effectiveIncludeProjectContext, group, includeJpaGuidelines, modes)));
        }
        return ResponseEntity.ok(withRunLog(group, "run-all", () ->
                testRunner.runAllTests(promptProfile, effectiveIncludeProjectContext, group, includeJpaGuidelines, refinePrompt,
                        refineOnFailure, refineWithFeedback, refineWithTests)));
    }

    /** Runs the batch while copying its console output to a timestamped file, whose path is added to the response. */
    private Map<String, Object> withRunLog(String group, String label, Supplier<Map<String, Object>> run) {
        String name = (group == null || group.isBlank() ? "all" : group.replaceAll("[^A-Za-z0-9_-]", "_"))
                + "_" + label + "_" + LocalDateTime.now().format(RUN_LOG_TIMESTAMP) + ".txt";
        Path logFile = runLogDir.resolve(name).toAbsolutePath();
        ConsoleCapture capture;
        try {
            capture = ConsoleCapture.start(logFile);
        } catch (IOException e) {
            System.err.println("[WARN] Could not create run log " + logFile + ": " + e.getMessage());
            return run.get();
        }
        Map<String, Object> result;
        try {
            result = run.get();
        } finally {
            try {
                capture.close();
            } catch (IOException e) {
                System.err.println("[WARN] Could not finish run log " + logFile + ": " + e.getMessage());
            }
        }
        System.out.println("Run log saved to " + logFile);
        Map<String, Object> response = new LinkedHashMap<>(result);
        response.put("runLog", logFile.toString());
        return response;
    }
}
