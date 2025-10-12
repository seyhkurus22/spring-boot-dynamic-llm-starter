
package com.example.llmdyn.controller;

import com.example.llmdyn.llm.LLMService;
import com.example.llmdyn.runtime.DynamicCodeExecutor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Path;
import java.util.Map;

@RestController
@RequestMapping("/api/experiments")
public class ExperimentController {

    private final LLMService llmService;
    private final DynamicCodeExecutor dynamicCodeExecutor;

    @Value("${dynamic.compile.output:./generated-classes}")
    private String compileOutput;

    public ExperimentController(LLMService llmService, DynamicCodeExecutor dynamicCodeExecutor) {
        this.llmService = llmService;
        this.dynamicCodeExecutor = dynamicCodeExecutor;
    }

    @PostMapping("/run")
    public ResponseEntity<?> runExperiment(@RequestBody Map<String, String> body) throws Exception {
        String fullClassName = body.get("fullClassName");
        String prompt = body.get("prompt");
        String llmResp = llmService.callLLM(prompt);
        String sourceCode = llmResp;
        String result = dynamicCodeExecutor.compileLoadAndRegister(fullClassName, sourceCode, Path.of(compileOutput));
        return ResponseEntity.ok(Map.of("result", result));
    }
}
