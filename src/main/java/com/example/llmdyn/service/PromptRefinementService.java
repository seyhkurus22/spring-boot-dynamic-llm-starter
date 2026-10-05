package com.example.llmdyn.service;

import com.example.llmdyn.llm.LLMServiceFactory;
import com.example.llmdyn.model.AmbiguityCategory;
import com.example.llmdyn.model.TestCase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Optional pre-generation step: (1) ask the LLM whether a prompt is ambiguous, and, only if it is,
 * (2) ask the LLM to rewrite the prompt using the test cases as the source of truth for the intended
 * behaviour. The rewritten prompt is then used for code generation instead of the original.
 *
 * Detection looks at the prompt alone (test cases would mask the ambiguity). Refinement sees the
 * prompt plus the test cases. Any failure in either LLM call falls back to the original prompt, so
 * the step can never break a run.
 */
@Service
public class PromptRefinementService {

    private final LLMServiceFactory llmServiceFactory;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final boolean enabledByDefault;

    private static final String CATEGORY_DEFINITIONS = """
            1. FORMULA_SUBSTITUTION - an abstract evaluative noun names a quality with no formula and no
               standard definition (intensity, stability, resilience, wear, health score, strength,
               organization, quality score, effectiveness, complexity, richness, momentum, burnout,
               difficulty, busyness, friction, virality, popularity, loyalty, ...).
            2. CONVENTION_AMBIGUITY - a named standard statistical/mathematical term whose competing
               textbook conventions are not chosen: population vs. sample (n vs. n-1) for
               variance/std-dev/covariance/correlation/skew/kurtosis; log base for entropy;
               z-score vs. min-max normalization; Euclidean vs. Manhattan distance; arithmetic vs.
               geometric vs. harmonic mean; simple vs. weighted vs. exponential moving average;
               Pearson vs. Spearman; outlier threshold (z-score vs. IQR); smoothing method; trend
               (regression slope vs. simple slope); volatility (std-dev vs. average absolute change).
            3. AGGREGATION_OPERATOR - a reduction over a set of values with an unstated reference point
               (relative to / center / typical / baseline / target / deviation from / compared to) or an
               unstated combining rule (aggregate, summary, overall, combined score, bottom/top end,
               aggregate rating: sum vs. mean vs. max vs. RMS vs. weighted).
            4. SCALE_UNIT_OMISSION - the relationship is clear but the output unit or scale is not:
               percentage vs. raw ratio, count vs. rate, fraction vs. percent, 0-1 vs. 0-100 score,
               "as a single double" with no unit named.
            5. EDGE_CASE_DEFAULT - a division, average or count-based formula is implied and the boundary is
               unstated: zero denominator, empty collection, brand-new record with no history, zero-length
               streak, "per" something that can be zero.
            6. CONTRADICTORY_SPEC - the requirement contradicts itself, e.g. a stated direction ("higher X
               means more Y") that conflicts with the formula it implies, or an explicit prohibition
               ("do not use squares") that the intended result seems to need.
            """;

    public PromptRefinementService(LLMServiceFactory llmServiceFactory,
                                   @Value("${prompt-refinement.enabled:false}") boolean enabledByDefault) {
        this.llmServiceFactory = llmServiceFactory;
        this.enabledByDefault = enabledByDefault;
    }

    /** Per-request value wins; otherwise fall back to prompt-refinement.enabled (default false). */
    public boolean isEnabled(Boolean requested) {
        return requested != null ? requested : enabledByDefault;
    }

    public PromptRefinementResult refineIfAmbiguous(String prompt, List<TestCase.TestScenario> tests) {
        return refineIfAmbiguous(prompt, tests, true);
    }

    /**
     * @param includeTests when false, the rewrite never sees the test cases: the LLM has to pick one explicit
     *                     interpretation on its own (the "no ground truth" condition).
     */
    public PromptRefinementResult refineIfAmbiguous(String prompt, List<TestCase.TestScenario> tests, boolean includeTests) {
        return refineDetected(detectAmbiguity(prompt), tests, includeTests);
    }

    /** Ambiguity detection only (prompt alone, no test cases). The result is never refined. */
    public PromptRefinementResult detectAmbiguity(String prompt) {
        PromptRefinementResult result = new PromptRefinementResult(prompt);
        try {
            String detectionRaw = llmServiceFactory.getService().call(buildDetectionPrompt(prompt));
            JsonNode detection = parseJson(detectionRaw);
            result.setAmbiguous(detection.path("ambiguous").asBoolean(false));
            result.setReason(detection.path("reason").asText(""));
            List<String> terms = new ArrayList<>();
            detection.path("ambiguousTerms").forEach(n -> terms.add(n.asText()));
            result.setAmbiguousTerms(terms);
            List<AmbiguityCategory> categories = new ArrayList<>();
            detection.path("categories").forEach(n -> {
                AmbiguityCategory c = n.isNumber() ? AmbiguityCategory.from(n.asInt()) : AmbiguityCategory.from(n.asText());
                if (c != null && !categories.contains(c)) {
                    categories.add(c);
                }
            });
            result.setCategories(categories);
        } catch (Exception e) {
            result.setError(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        return result;
    }

    /**
     * Rewrites the prompt of an earlier detection when it was found ambiguous. Returns a new result, so one
     * detection can be refined both with and without test cases and the two conditions share the same verdict.
     */
    public PromptRefinementResult refineDetected(PromptRefinementResult detection,
                                                 List<TestCase.TestScenario> tests,
                                                 boolean includeTests) {
        PromptRefinementResult result = detection.copyDetection();
        result.setTestsIncluded(includeTests);
        if (!result.isAmbiguous() || result.getError() != null) {
            return result;
        }
        String prompt = result.getOriginalPrompt();
        try {
            String refined = llmServiceFactory.getService().call(includeTests
                    ? buildRefinementPrompt(prompt, result, tests)
                    : buildRefinementPromptWithoutTests(prompt, result));
            refined = stripFences(refined).trim();
            if (refined.isEmpty()) {
                result.setError("Refinement returned an empty prompt; original prompt kept");
                return result;
            }
            result.setRefinedPrompt(refined);
            result.setRefined(true);
        } catch (Exception e) {
            result.setError(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        return result;
    }

    /**
     * Mode 4: no refinement and no LLM call; the test cases with their expected results are appended to the
     * original prompt as examples of the intended behaviour.
     */
    public PromptRefinementResult appendTestCases(String prompt, List<TestCase.TestScenario> tests) {
        PromptRefinementResult result = new PromptRefinementResult(prompt);
        result.setTestsAppended(true);
        result.setRefinedPrompt(prompt.strip()
                + "\n\nExamples of the intended behaviour (method, arguments, expected result). "
                + "The implementation must produce exactly these results:\n"
                + renderTests(tests));
        result.setRefined(true);
        return result;
    }

    /**
     * Refinement driven by a failed run: the LLM sees the requirement, the test cases and what the generated
     * code actually returned, decides whether the failure comes from the requirement (ambiguity) or from a plain
     * coding mistake, classifies it and, only in the first case, rewrites the requirement.
     *
     * @param runFeedback  the previous run's results, already rendered as text (with test inputs/expected/actual
     *                     values when includeTests is true, otherwise only which methods failed and how)
     * @param includeTests whether runFeedback contains the test cases
     */
    public PromptRefinementResult refineWithFeedback(String prompt, String runFeedback, boolean includeTests) {
        PromptRefinementResult result = new PromptRefinementResult(prompt);
        result.setFeedbackBased(true);
        result.setTestsIncluded(includeTests);
        try {
            String raw = llmServiceFactory.getService().call(includeTests
                    ? buildFeedbackRefinementPrompt(prompt, runFeedback)
                    : buildFeedbackRefinementPromptWithoutTests(prompt, runFeedback));
            JsonNode json = parseJson(raw);
            result.setAmbiguous(json.path("promptProblem").asBoolean(false));
            result.setReason(json.path("reason").asText(""));
            List<String> terms = new ArrayList<>();
            json.path("ambiguousTerms").forEach(n -> terms.add(n.asText()));
            result.setAmbiguousTerms(terms);
            List<AmbiguityCategory> categories = new ArrayList<>();
            json.path("categories").forEach(n -> {
                AmbiguityCategory c = n.isNumber() ? AmbiguityCategory.from(n.asInt()) : AmbiguityCategory.from(n.asText());
                if (c != null && !categories.contains(c)) {
                    categories.add(c);
                }
            });
            result.setCategories(categories);

            if (!result.isAmbiguous()) {
                return result;
            }
            String refined = stripFences(json.path("refinedPrompt").asText("")).trim();
            if (refined.isEmpty()) {
                result.setError("Refinement returned an empty prompt; original prompt kept");
                return result;
            }
            result.setRefinedPrompt(refined);
            result.setRefined(true);
        } catch (Exception e) {
            result.setError(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        return result;
    }

    private String buildFeedbackRefinementPrompt(String prompt, String runFeedback) {
        return """
                You are improving a software requirement that is given to a code generator. Code was generated
                from the requirement below and run against test cases, and some of them failed.

                Requirement:
                <<<
                %s
                >>>

                Test cases (method, arguments, expected result) with what the generated code actually did.
                The expected results are the source of truth for the intended behaviour:
                %s

                Task:
                1. Decide whether the failures are caused by the REQUIREMENT (it is ambiguous, incomplete or
                   contradictory, so the generator reasonably implemented a different interpretation) or by a
                   plain coding mistake that the requirement already rules out (compile error, crash, wrong
                   method name or signature, ...). Compare expected and actual values to find out which
                   interpretation the generator chose.
                2. If the requirement is the cause, classify the ambiguity with these categories (report every
                   one that applies, by number):
                %s
                3. If the requirement is the cause, rewrite it so that exactly one interpretation remains, namely
                   the one consistent with EVERY expected result.
                   - State the precise formula/rule (reference point or combining operator, conventions such as
                     population vs. sample), rounding, output unit/scale and edge-case behaviour (zero
                     denominator, empty input).
                   - If the requirement contradicts itself, resolve it in favour of the expected results.
                   - Keep everything already specified: class purpose, entities, table definitions, method names
                     and signatures, return types. Do not add or rename methods.
                   - Do NOT copy test inputs, expected values or actual values into the requirement, and do not
                     mention tests or the previous run. Describe the rule in general terms.
                   - Keep the same style and roughly the same form as the original (plain prose plus any SQL
                     that was already there).

                Reply with ONLY a JSON object, no markdown, in exactly this shape:
                {"promptProblem": true|false, "categories": [1,2], "ambiguousTerms": ["..."], "reason": "one or two sentences on what the generator misunderstood", "refinedPrompt": "the full rewritten requirement, or an empty string when promptProblem is false"}
                Use an empty categories list when promptProblem is false.
                """.formatted(prompt, runFeedback, CATEGORY_DEFINITIONS.indent(3).stripTrailing());
    }

    private String buildFeedbackRefinementPromptWithoutTests(String prompt, String runFeedback) {
        return """
                You are improving a software requirement that is given to a code generator. Code was generated
                from the requirement below and run against hidden test cases, and some of them failed. You do
                not see the test inputs or the expected results, only which methods failed and how.

                Requirement:
                <<<
                %s
                >>>

                Outcome of the run:
                %s

                Task:
                1. Decide whether the failures are most likely caused by the REQUIREMENT (it is ambiguous,
                   incomplete or contradictory, so the generator may have implemented a different interpretation
                   than intended) or by a plain coding mistake that the requirement already rules out (compile
                   error, crash, wrong method name or signature, ...).
                2. If the requirement is the cause, classify the ambiguity with these categories (report every
                   one that applies, by number):
                %s
                3. If the requirement is the cause, rewrite it so that exactly one interpretation remains. Since
                   the intended behaviour is not shown, choose the most standard, conventional interpretation and
                   make it explicit.
                   - State the precise formula/rule (reference point or combining operator, conventions such as
                     population vs. sample), rounding, output unit/scale and edge-case behaviour (zero
                     denominator, empty input).
                   - If the requirement contradicts itself, resolve it with the most reasonable reading.
                   - Keep everything already specified: class purpose, entities, table definitions, method names
                     and signatures, return types. Do not add or rename methods.
                   - Do not mention tests or the previous run.
                   - Keep the same style and roughly the same form as the original (plain prose plus any SQL
                     that was already there).

                Reply with ONLY a JSON object, no markdown, in exactly this shape:
                {"promptProblem": true|false, "categories": [1,2], "ambiguousTerms": ["..."], "reason": "one or two sentences on what was likely misunderstood", "refinedPrompt": "the full rewritten requirement, or an empty string when promptProblem is false"}
                Use an empty categories list when promptProblem is false.
                """.formatted(prompt, runFeedback, CATEGORY_DEFINITIONS.indent(3).stripTrailing());
    }

    private String buildRefinementPromptWithoutTests(String prompt, PromptRefinementResult detection) {
        return """
                You are improving a software requirement that was found to be ambiguous.

                Original requirement:
                <<<
                %s
                >>>

                Ambiguity found: %s
                Ambiguous terms: %s
                Ambiguity categories (1=formula substitution, 2=convention, 3=aggregation operator,
                4=scale/unit, 5=edge-case default, 6=contradictory spec): %s

                Rewrite the requirement so that exactly one interpretation remains. The intended behaviour is not
                given, so choose the most standard, conventional interpretation and make it explicit.
                Rules:
                - State the precise formula/rule (including the reference point or combining operator, and the
                  convention such as population vs. sample), the rounding, the output unit/scale and the
                  edge-case behaviour (zero denominator, empty input).
                - If the requirement contradicts itself, resolve the contradiction with the most reasonable reading.
                - Keep everything that was already specified: class purpose, entities, table definitions,
                  method names and signatures, and return types. Do not add or rename methods.
                - Keep it in the same style and roughly the same form as the original (plain prose, one paragraph
                  plus any SQL that was already there).

                Reply with ONLY the rewritten requirement text: no preface, no markdown fences.
                """.formatted(
                prompt,
                detection.getReason(),
                String.join(", ", detection.getAmbiguousTerms()),
                detection.getCategories());
    }

    private String buildDetectionPrompt(String prompt) {
        return """
                You are reviewing a software requirement that will be given to a code generator.
                Decide whether the requirement is AMBIGUOUS: there are at least two reasonable
                implementations that would return DIFFERENT results for the same input.

                Ambiguity categories (report every one that applies, by number):
                %s

                Do NOT flag a requirement merely because it is short. Plain CRUD, or a computation whose
                formula, reference, unit and edge cases are fully stated, is NOT ambiguous.

                Requirement:
                <<<
                %s
                >>>

                Reply with ONLY a JSON object, no markdown, in exactly this shape:
                {"ambiguous": true|false, "categories": [1,2], "ambiguousTerms": ["..."], "reason": "one or two sentences"}
                Use an empty categories list when ambiguous is false.
                """.formatted(CATEGORY_DEFINITIONS, prompt);
    }

    private String buildRefinementPrompt(String prompt, PromptRefinementResult detection,
                                         List<TestCase.TestScenario> tests) {
        return """
                You are improving a software requirement that was found to be ambiguous.

                Original requirement:
                <<<
                %s
                >>>

                Ambiguity found: %s
                Ambiguous terms: %s
                Ambiguity categories (1=formula substitution, 2=convention, 3=aggregation operator,
                4=scale/unit, 5=edge-case default, 6=contradictory spec): %s

                Test cases (method, arguments, expected result). They are the source of truth for the
                intended behaviour:
                %s

                Rewrite the requirement so that exactly one interpretation remains, namely the one that
                is consistent with EVERY test case above.
                Rules:
                - State the precise formula/rule (including the reference point or combining operator, and the
                  convention such as population vs. sample), the rounding, the output unit/scale and the
                  edge-case behaviour (zero denominator, empty input) that the test cases imply.
                - If the requirement contradicts itself, resolve the contradiction in favour of the test cases.
                - Keep everything that was already specified: class purpose, entities, table definitions,
                  method names and signatures, and return types. Do not add or rename methods.
                - Do NOT copy the test cases, their inputs or their expected values into the requirement,
                  and do not refer to "test cases". Describe the rule in general terms.
                - Keep it in the same style and roughly the same form as the original (plain prose, one paragraph
                  plus any SQL that was already there).

                Reply with ONLY the rewritten requirement text: no preface, no markdown fences.
                """.formatted(
                prompt,
                detection.getReason(),
                String.join(", ", detection.getAmbiguousTerms()),
                detection.getCategories(),
                renderTests(tests));
    }

    private String renderTests(List<TestCase.TestScenario> tests) {
        if (tests == null || tests.isEmpty()) {
            return "(none)";
        }
        StringBuilder sb = new StringBuilder();
        int i = 1;
        for (TestCase.TestScenario t : tests) {
            sb.append(i++).append(". method=").append(t.getMethodName())
                    .append(", args=").append(toJson(t.getArgs()))
                    .append(", expected=").append(toJson(t.getExpectedResult()))
                    .append('\n');
        }
        return sb.toString();
    }

    private String toJson(Object o) {
        try {
            return objectMapper.writeValueAsString(o);
        } catch (Exception e) {
            return String.valueOf(o);
        }
    }

    private JsonNode parseJson(String raw) throws Exception {
        String s = stripFences(raw).trim();
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new IllegalStateException("Ambiguity detector did not return JSON: " + abbreviate(raw));
        }
        return objectMapper.readTree(s.substring(start, end + 1));
    }

    private String stripFences(String s) {
        if (s == null) {
            return "";
        }
        String t = s.trim();
        if (t.startsWith("```")) {
            int nl = t.indexOf('\n');
            t = nl >= 0 ? t.substring(nl + 1) : t.substring(3);
            if (t.endsWith("```")) {
                t = t.substring(0, t.length() - 3);
            }
        }
        return t;
    }

    private String abbreviate(String s) {
        if (s == null) {
            return "null";
        }
        return s.length() <= 200 ? s : s.substring(0, 200) + "...";
    }

    public static class PromptRefinementResult {
        private final String originalPrompt;
        private String refinedPrompt;
        private boolean ambiguous;
        private boolean refined;
        private String reason = "";
        private List<String> ambiguousTerms = new ArrayList<>();
        private List<AmbiguityCategory> categories = new ArrayList<>();
        private String error;
        private boolean feedbackBased;
        private List<String> leakedValues = new ArrayList<>();
        private boolean testsIncluded = true;
        private boolean testsAppended;

        public PromptRefinementResult(String originalPrompt) {
            this.originalPrompt = originalPrompt;
        }

        /** The prompt that should be sent to code generation. */
        public String effectivePrompt() {
            return refined && refinedPrompt != null ? refinedPrompt : originalPrompt;
        }

        public String getOriginalPrompt() { return originalPrompt; }
        public String getRefinedPrompt() { return refinedPrompt; }
        public void setRefinedPrompt(String refinedPrompt) { this.refinedPrompt = refinedPrompt; }
        public boolean isAmbiguous() { return ambiguous; }
        public void setAmbiguous(boolean ambiguous) { this.ambiguous = ambiguous; }
        public boolean isRefined() { return refined; }
        public void setRefined(boolean refined) { this.refined = refined; }
        public String getReason() { return reason; }
        public void setReason(String reason) { this.reason = reason; }
        public List<String> getAmbiguousTerms() { return ambiguousTerms; }
        public void setAmbiguousTerms(List<String> ambiguousTerms) { this.ambiguousTerms = ambiguousTerms; }
        public List<AmbiguityCategory> getCategories() { return categories; }
        public void setCategories(List<AmbiguityCategory> categories) { this.categories = categories; }
        public String getError() { return error; }
        public void setError(String error) { this.error = error; }
        /** True when the refinement was driven by a failed run's results rather than by the prompt alone. */
        public boolean isFeedbackBased() { return feedbackBased; }
        public void setFeedbackBased(boolean feedbackBased) { this.feedbackBased = feedbackBased; }
        /** Expected test values that the refined prompt spells out (see PromptLeakDetector). */
        public List<String> getLeakedValues() { return leakedValues; }
        public void setLeakedValues(List<String> leakedValues) { this.leakedValues = leakedValues; }
        public boolean isLeaking() { return refined && !leakedValues.isEmpty(); }
        /** Whether the refinement LLM call was shown the test cases. */
        public boolean isTestsIncluded() { return testsIncluded; }
        public void setTestsIncluded(boolean testsIncluded) { this.testsIncluded = testsIncluded; }
        /** Mode 4: the test cases were appended to the prompt; nothing was detected or rewritten. */
        public boolean isTestsAppended() { return testsAppended; }
        public void setTestsAppended(boolean testsAppended) { this.testsAppended = testsAppended; }

        /** Copy of the detection verdict only (no refinement, no leak data). */
        public PromptRefinementResult copyDetection() {
            PromptRefinementResult copy = new PromptRefinementResult(originalPrompt);
            copy.ambiguous = ambiguous;
            copy.reason = reason;
            copy.ambiguousTerms = new ArrayList<>(ambiguousTerms);
            copy.categories = new ArrayList<>(categories);
            copy.error = error;
            return copy;
        }

        private static final int REPORT_WIDTH = 100;

        /** Human-readable console block showing the detection verdict and the prompt before/after refinement. */
        public String toConsoleReport(String testName) {
            String heavy = "=".repeat(REPORT_WIDTH);
            String light = "-".repeat(REPORT_WIDTH);
            StringBuilder sb = new StringBuilder();
            sb.append('\n').append(heavy).append('\n');
            if (testsAppended) {
                sb.append(" TEST CASES ADDED TO PROMPT (no refinement)  |  ").append(testName).append('\n');
            } else {
                sb.append(" PROMPT REFINEMENT (")
                        .append(feedbackBased ? "from run feedback, " : "")
                        .append(testsIncluded ? "with test cases" : "without test cases")
                        .append(")  |  ").append(testName).append('\n');
            }
            sb.append(heavy).append('\n');

            String status = testsAppended ? "PROMPT + TEST CASES (expected results) SENT TO CODE GENERATION"
                    : !ambiguous && feedbackBased ? "FAILURE NOT CAUSED BY THE PROMPT (original prompt kept)"
                    : !ambiguous ? "NOT AMBIGUOUS (original prompt kept)"
                    : refined ? "AMBIGUOUS -> REFINED"
                    : "AMBIGUOUS, NOT REFINED (original prompt kept)";
            sb.append(" Status     : ").append(status).append('\n');
            if (!categories.isEmpty()) {
                List<String> labels = new ArrayList<>();
                for (AmbiguityCategory c : categories) {
                    labels.add(c.getNumber() + "=" + c.getLabel());
                }
                sb.append(" Categories : ").append(String.join(", ", labels)).append('\n');
            }
            if (!ambiguousTerms.isEmpty()) {
                sb.append(" Terms      : ").append(String.join(", ", ambiguousTerms)).append('\n');
            }
            if (reason != null && !reason.isBlank()) {
                appendWrapped(sb, reason, " Reason     : ", "              ");
            }
            if (error != null) {
                appendWrapped(sb, error, " Error      : ", "              ");
            }
            if (refined && !testsAppended) {
                String leak = leakedValues.isEmpty() ? "OK (no expected values copied into the refined prompt)"
                        : "LEAK! refined prompt contains expected value(s): " + String.join(", ", leakedValues);
                appendWrapped(sb, leak, " Leak check : ", "              ");
            }

            sb.append(light).append('\n');
            sb.append(" BEFORE (original prompt)\n");
            sb.append(light).append('\n');
            appendWrapped(sb, originalPrompt, "   ", "   ");

            if (refined && refinedPrompt != null) {
                sb.append(light).append('\n');
                sb.append(testsAppended ? " AFTER (prompt + test cases, sent to code generation)\n"
                        : " AFTER (refined prompt, sent to code generation)\n");
                sb.append(light).append('\n');
                appendWrapped(sb, refinedPrompt, "   ", "   ");
            }
            sb.append(heavy).append('\n');
            return sb.toString();
        }

        /** Word-wraps each line of text to REPORT_WIDTH, keeping existing line breaks (e.g. SQL blocks). */
        private static void appendWrapped(StringBuilder sb, String text, String firstPrefix, String restPrefix) {
            String prefix = firstPrefix;
            int max = REPORT_WIDTH - firstPrefix.length();
            for (String line : String.valueOf(text).split("\\R", -1)) {
                StringBuilder current = new StringBuilder();
                for (String word : line.split(" ")) {
                    if (current.length() > 0 && current.length() + 1 + word.length() > max) {
                        sb.append(prefix).append(current).append('\n');
                        prefix = restPrefix;
                        current.setLength(0);
                    }
                    if (current.length() > 0) {
                        current.append(' ');
                    }
                    current.append(word);
                }
                sb.append(prefix).append(current).append('\n');
                prefix = restPrefix;
            }
        }
    }
}
