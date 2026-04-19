package com.example.llmdyn.research;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedWriter;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Runs repeated ablation conditions against /api/test-runner/run-all and writes
 * per-run and summary CSVs for thesis reporting.
 */
public class AblationStudyRunner {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    record Condition(String name, String promptProfile, boolean includeProjectContext, boolean includeJpaGuidelines) {}

    record RunRow(
            String condition,
            int runIndex,
            String status,
            String error,
            boolean http5xx,
            int totalTests,
            int totalPassed,
            int totalFailed,
            double scenarioPassRate,
            int firstFailureDenominator,
            int cmpFirstFailureCount,
            double cmpFirstFailureRate,
            double elapsedSec
    ) {}

    public static void main(String[] args) throws Exception {
        Map<String, String> cli = parseArgs(args);

        String baseUrl = cli.getOrDefault("baseUrl", "http://localhost:8080");
        String group = cli.getOrDefault("group", "db-crud-jpa");
        int repeats = Integer.parseInt(cli.getOrDefault("repeats", "30"));
        Path outRoot = Path.of(cli.getOrDefault("outDir", "research-results"));
        double sleepSec = Double.parseDouble(cli.getOrDefault("sleepSec", "0.5"));

        List<Condition> conditions = List.of(
                new Condition("A_guidelines_on", "ENHANCED", true, true),
                new Condition("B_guidelines_off", "ENHANCED", true, false)
        );

        Path runDir = outRoot.resolve("ablation-" + group + "-" + LocalDateTime.now().format(TS));
        Path rawDir = runDir.resolve("raw");
        Files.createDirectories(rawDir);

        HttpClient client = HttpClient.newHttpClient();
        List<RunRow> allRows = new ArrayList<>();

        System.out.println("[INFO] Output: " + runDir.toAbsolutePath());

        for (Condition condition : conditions) {
            for (int i = 1; i <= repeats; i++) {
                long start = System.nanoTime();
                RunRow row;
                try {
                    String url = buildUrl(baseUrl, group, condition);
                    HttpRequest req = HttpRequest.newBuilder(URI.create(url)).GET().build();
                    HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());

                    if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                        throw new IOException("HTTP " + resp.statusCode() + ": " + resp.body());
                    }

                    JsonNode json = MAPPER.readTree(resp.body());

                    Path rawFile = rawDir.resolve(condition.name + "-run" + String.format("%03d", i) + ".json");
                    Files.writeString(rawFile, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(json));

                    int totalTests = json.path("totalTests").asInt(0);
                    int totalPassed = json.path("totalPassed").asInt(0);
                    int totalFailed = json.path("totalFailed").asInt(0);
                    int ffDen = json.path("firstFailureDenominator").asInt(0);

                    int cmpCount = 0;
                    for (JsonNode n : json.path("firstFailureErrorCodeDistribution")) {
                        String code = n.path("errorCode").asText("");
                        int freq = n.path("frequency").asInt(0);
                        if (code.startsWith("CMP_")) {
                            cmpCount += freq;
                        }
                    }

                    double passRate = totalTests == 0 ? 0.0 : ((double) totalPassed / totalTests);
                    double cmpRate = ffDen == 0 ? 0.0 : ((double) cmpCount / ffDen);
                    double elapsedSecRun = (System.nanoTime() - start) / 1_000_000_000.0;

                    row = new RunRow(
                            condition.name,
                            i,
                            "OK",
                            "",
                            false,
                            totalTests,
                            totalPassed,
                            totalFailed,
                            passRate,
                            ffDen,
                            cmpCount,
                            cmpRate,
                            elapsedSecRun
                    );
                } catch (Exception ex) {
                    double elapsedSecRun = (System.nanoTime() - start) / 1_000_000_000.0;
                    row = new RunRow(
                            condition.name,
                            i,
                            "ERROR",
                            sanitize(ex.getMessage()),
                            isHttp5xx(ex),
                            0,
                            0,
                            0,
                            0.0,
                            0,
                            0,
                            0.0,
                            elapsedSecRun
                    );
                }

                allRows.add(row);
                Thread.sleep((long) (sleepSec * 1000));
            }
        }

        writeRunsCsv(runDir.resolve("runs.csv"), allRows);
        writeSummaryCsv(runDir.resolve("summary.csv"), allRows, conditions);

        failFastIfSystemicServerFailure(runDir, allRows);

        System.out.println("[DONE] Results in: " + runDir.toAbsolutePath());
    }

    private static String buildUrl(String baseUrl, String group, Condition c) {
        String query = "promptProfile=" + enc(c.promptProfile)
                + "&includeProjectContext=" + enc(Boolean.toString(c.includeProjectContext))
                + "&group=" + enc(group)
                + "&includeJpaGuidelines=" + enc(Boolean.toString(c.includeJpaGuidelines));

        return baseUrl.replaceAll("/+$", "") + "/api/test-runner/run-all?" + query;
    }

    private static void writeRunsCsv(Path file, List<RunRow> rows) throws IOException {
        try (BufferedWriter w = Files.newBufferedWriter(file)) {
            w.write("condition,runIndex,status,error,http5xx,totalTests,totalPassed,totalFailed,scenarioPassRate,firstFailureDenominator,cmpFirstFailureCount,cmpFirstFailureRate,elapsedSec");
            w.newLine();

            for (RunRow r : rows) {
                w.write(String.join(",",
                        csv(r.condition()),
                        Integer.toString(r.runIndex()),
                        csv(r.status()),
                        csv(r.error()),
                        Boolean.toString(r.http5xx()),
                        Integer.toString(r.totalTests()),
                        Integer.toString(r.totalPassed()),
                        Integer.toString(r.totalFailed()),
                        fmt(r.scenarioPassRate()),
                        Integer.toString(r.firstFailureDenominator()),
                        Integer.toString(r.cmpFirstFailureCount()),
                        fmt(r.cmpFirstFailureRate()),
                        fmt(r.elapsedSec())
                ));
                w.newLine();
            }
        }
    }

    private static void writeSummaryCsv(Path file, List<RunRow> rows, List<Condition> conditions) throws IOException {
        try (BufferedWriter w = Files.newBufferedWriter(file)) {
            w.write("condition,okRuns,sumTotalTests,sumTotalPassed,sumTotalFailed,scenarioPassRate,scenarioPassRateCiLow,scenarioPassRateCiHigh,allPassRuns,allPassRunRate,allPassRunRateCiLow,allPassRunRateCiHigh,cmpFirstFailureRate");
            w.newLine();

            for (Condition c : conditions) {
                List<RunRow> ok = rows.stream()
                        .filter(r -> r.condition().equals(c.name) && r.status().equals("OK"))
                        .sorted(Comparator.comparingInt(RunRow::runIndex))
                        .toList();

                int okRuns = ok.size();
                int sumTests = ok.stream().mapToInt(RunRow::totalTests).sum();
                int sumPassed = ok.stream().mapToInt(RunRow::totalPassed).sum();
                int sumFailed = ok.stream().mapToInt(RunRow::totalFailed).sum();

                double scenarioRate = sumTests == 0 ? 0.0 : ((double) sumPassed / sumTests);
                double[] scenarioCi = wilson(sumPassed, sumTests);

                int allPassRuns = (int) ok.stream().filter(r -> r.totalFailed() == 0).count();
                double allPassRate = okRuns == 0 ? 0.0 : ((double) allPassRuns / okRuns);
                double[] allPassCi = wilson(allPassRuns, okRuns);

                int ffDenSum = ok.stream().mapToInt(RunRow::firstFailureDenominator).sum();
                int cmpSum = ok.stream().mapToInt(RunRow::cmpFirstFailureCount).sum();
                double cmpRate = ffDenSum == 0 ? 0.0 : ((double) cmpSum / ffDenSum);

                w.write(String.join(",",
                        csv(c.name),
                        Integer.toString(okRuns),
                        Integer.toString(sumTests),
                        Integer.toString(sumPassed),
                        Integer.toString(sumFailed),
                        fmt(scenarioRate),
                        fmt(scenarioCi[0]),
                        fmt(scenarioCi[1]),
                        Integer.toString(allPassRuns),
                        fmt(allPassRate),
                        fmt(allPassCi[0]),
                        fmt(allPassCi[1]),
                        fmt(cmpRate)
                ));
                w.newLine();
            }
        }
    }

    private static double[] wilson(int success, int total) {
        if (total <= 0) {
            return new double[]{0.0, 0.0};
        }
        double z = 1.96;
        double p = (double) success / total;
        double denom = 1.0 + (z * z) / total;
        double center = (p + (z * z) / (2.0 * total)) / denom;
        double margin = (z / denom) * Math.sqrt((p * (1.0 - p) / total) + ((z * z) / (4.0 * total * total)));
        double low = Math.max(0.0, center - margin);
        double high = Math.min(1.0, center + margin);
        return new double[]{low, high};
    }

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> out = new HashMap<>();
        for (int i = 0; i < args.length - 1; i++) {
            if (args[i].startsWith("--")) {
                out.put(args[i].substring(2), args[i + 1]);
                i++;
            }
        }
        return out;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String csv(String s) {
        String v = s == null ? "" : s;
        v = v.replace("\"", "\"\"");
        return "\"" + v + "\"";
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.6f", v);
    }

    private static String sanitize(String s) {
        if (s == null) {
            return "";
        }
        return s.replace('\n', ' ').replace('\r', ' ');
    }

    private static boolean isHttp5xx(Exception ex) {
        String message = ex == null ? "" : sanitize(ex.getMessage());
        return message.startsWith("HTTP 5");
    }

    private static void failFastIfSystemicServerFailure(Path runDir, List<RunRow> rows) throws IOException {
        if (rows == null || rows.isEmpty()) {
            return;
        }

        long okCount = rows.stream().filter(r -> "OK".equals(r.status())).count();
        long http5xxCount = rows.stream().filter(RunRow::http5xx).count();
        if (okCount > 0 || http5xxCount != rows.size()) {
            return;
        }

        String msg = "[FAIL-FAST] All runs failed due to HTTP 5xx from /api/test-runner/run-all. "
                + "This usually indicates backend runtime failure (e.g., closed EntityManagerFactory), "
                + "not a valid ablation outcome.";
        System.err.println(msg);

        Path diagnostics = runDir.resolve("diagnostics.txt");
        try (BufferedWriter w = Files.newBufferedWriter(diagnostics)) {
            w.write(msg);
            w.newLine();
            w.write("sampleError=" + rows.get(0).error());
            w.newLine();
            w.write("action=Check Spring logs and fix backend error before rerunning ablation.");
            w.newLine();
        }

        throw new IllegalStateException(msg + " Details written to: " + diagnostics.toAbsolutePath());
    }
}

