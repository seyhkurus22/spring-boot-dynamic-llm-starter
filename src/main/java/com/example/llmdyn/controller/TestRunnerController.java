package com.example.llmdyn.controller;

import com.example.llmdyn.model.PromptProfile;
import com.example.llmdyn.model.RunMode;
import com.example.llmdyn.service.TestRunner;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/test-runner")
public class TestRunnerController {

    private final TestRunner testRunner;

    public TestRunnerController(TestRunner testRunner) {
        this.testRunner = testRunner;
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
            return ResponseEntity.ok(testRunner.runModes(promptProfile, effectiveIncludeProjectContext, group,
                    includeJpaGuidelines, RunMode.parse(mode)));
        }
        return ResponseEntity.ok(
                testRunner.runAllTests(promptProfile, effectiveIncludeProjectContext, group, includeJpaGuidelines, refinePrompt,
                        refineOnFailure, refineWithFeedback, refineWithTests)
        );
    }
}
