package com.example.llmdyn.controller;

import com.example.llmdyn.service.TestRunner;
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
    public Map<String, Object> runAllTests() {
        return testRunner.runAllTests();
    }
}
