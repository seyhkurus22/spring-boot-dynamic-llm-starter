
package com.example.llmdyn.controller;

import com.example.llmdyn.llm.LLMService;
import com.example.llmdyn.runtime.DynamicCodeExecutor;
import com.example.llmdyn.service.ProjectContextService;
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
    private final ProjectContextService projectContextService;

    @Value("${dynamic.compile.output:./generated-classes}")
    private String compileOutput;

    public ExperimentController(LLMService llmService, DynamicCodeExecutor dynamicCodeExecutor,
                                ProjectContextService projectContextService) {
        this.llmService = llmService;
        this.dynamicCodeExecutor = dynamicCodeExecutor;
        this.projectContextService = projectContextService;
    }

    @PostMapping("/run")
    public ResponseEntity<?> runExperiment(@RequestBody Map<String, String> body) throws Exception {
        String fullClassName = body.get("fullClassName");
        String prompt = body.get("prompt");

        // Get project context and enhance the prompt
        String projectContext = projectContextService.getProjectContext();
        String enhancedPrompt = "Project Context:\n" + projectContext +
                "\n\nUser Request:\n" + prompt +
                "\n\nPlease generate Java code that fits with the existing project structure and dependencies.";

        String llmResp = llmService.callLLM(enhancedPrompt);
        String sourceCode = llmResp;
        String result = dynamicCodeExecutor.compileLoadAndRegister(fullClassName, sourceCode, Path.of(compileOutput));
        return ResponseEntity.ok(Map.of("result", result));
    }
}
