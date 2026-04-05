package com.example.llmdyn.service;

import com.example.llmdyn.llm.LLMServiceFactory;
import com.example.llmdyn.model.FailureDetail;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.PrintWriter;
import java.io.StringWriter;

@Service
public class FailureAnalysisService {

    @Value("${analysis.enabled:true}")
    private boolean enabled;

    @Value("${analysis.max-source-chars:4000}")
    private int maxSourceChars;

    @Value("${analysis.max-stack-chars:2500}")
    private int maxStackChars;

    private final LLMServiceFactory llmServiceFactory;

    public FailureAnalysisService(LLMServiceFactory llmServiceFactory) {
        this.llmServiceFactory = llmServiceFactory;
    }

    public String analyzeFailure(String stage,
                                 String prompt,
                                 String fullClassName,
                                 String generatedSource,
                                 String errorMessage,
                                 Throwable throwable,
                                 FailureDetail failureDetail) {
        if (!enabled) {
            return "LLM failure analysis disabled by configuration.";
        }

        String analysisPrompt = buildAnalysisPrompt(
                stage,
                prompt,
                fullClassName,
                generatedSource,
                errorMessage,
                throwable,
                failureDetail
        );

        try {
            return llmServiceFactory.getService().call(analysisPrompt);
        } catch (Exception ex) {
            return "LLM failure analysis unavailable: " + ex.getMessage();
        }
    }

    private String buildAnalysisPrompt(String stage,
                                       String prompt,
                                       String fullClassName,
                                       String generatedSource,
                                       String errorMessage,
                                       Throwable throwable,
                                       FailureDetail failureDetail) {
        String errorCode = failureDetail == null || failureDetail.getErrorCode() == null
                ? "UNCLASSIFIED"
                : failureDetail.getErrorCode().name();
        String category = failureDetail == null ? "unknown" : failureDetail.getCategory();

        return "You are analyzing a dynamic Java code generation failure. " +
                "Provide concise notes for a research log.\n\n" +
                "Return EXACTLY this format:\n" +
                "RootCause: <one sentence>\n" +
                "WhyItHappened: <2-3 bullet-like clauses in one line>\n" +
                "SuggestedFixes: <up to 3 short actionable fixes separated by '; '>\n" +
                "Confidence: <low|medium|high>\n\n" +
                "Context:\n" +
                "Stage: " + safe(stage) + "\n" +
                "ErrorCode: " + errorCode + "\n" +
                "Category: " + category + "\n" +
                "RequestedClass: " + safe(fullClassName) + "\n" +
                "Prompt: " + safe(prompt) + "\n" +
                "ErrorMessage: " + safe(errorMessage) + "\n" +
                "ExceptionStack:\n" + truncate(stackTraceOf(throwable), maxStackChars) + "\n\n" +
                "GeneratedSource:\n" + truncate(safe(generatedSource), maxSourceChars);
    }

    private String stackTraceOf(Throwable throwable) {
        if (throwable == null) {
            return "N/A";
        }
        StringWriter sw = new StringWriter();
        throwable.printStackTrace(new PrintWriter(sw));
        return sw.toString();
    }

    private String truncate(String value, int maxLength) {
        if (value == null) {
            return "N/A";
        }
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength) + "...";
    }

    private String safe(String value) {
        return value == null || value.isBlank() ? "N/A" : value;
    }
}
