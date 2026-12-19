package dev.kevindubois.rollout.agent.experiment;

import dev.kevindubois.rollout.agent.analysis.AnalysisOutcome;
import dev.kevindubois.rollout.agent.analysis.AnalysisResult;
import dev.kevindubois.rollout.agent.analysis.AnalysisService;
import dev.kevindubois.rollout.agent.analysis.FactoryAction;
import dev.kevindubois.rollout.agent.analysis.PauseGate;
import dev.kevindubois.rollout.agent.analysis.RoutingContext;
import dev.kevindubois.rollout.agent.prometheus.ConversionStats;
import dev.kevindubois.rollout.agent.prometheus.PrometheusClient;
import dev.kevindubois.rollout.agent.prometheus.PrometheusSample;
import dev.kevindubois.rollout.agent.verify.DarkFactorySpec;
import dev.kevindubois.rollout.agent.verify.SpecParser;
import io.quarkus.logging.Log;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Evaluates two-variant A/B experiments for {@code POST /experiment/evaluate}.
 * Combines deterministic Prometheus conversion statistics ({@link ConversionStats})
 * and HTTP 5xx health guardrails with {@link AnalysisService} (running with
 * {@code delegateRemediation = false} so experiments never trigger code-repair sandboxes).
 */
@ApplicationScoped
public class ExperimentService {

    public static final double DEFAULT_MIN_LIFT = 0.05;
    public static final int DEFAULT_MIN_SAMPLES = 30;
    public static final double DEFAULT_MAX_ERROR_RATE = 0.05;

    private final PrometheusClient prometheusClient;
    private final AnalysisService analysisService;

    @Inject
    public ExperimentService(PrometheusClient prometheusClient, AnalysisService analysisService) {
        this.prometheusClient = Objects.requireNonNull(prometheusClient, "prometheusClient");
        this.analysisService = Objects.requireNonNull(analysisService, "analysisService");
    }

    /**
     * Evaluates an A/B experiment and returns a deterministic {@link ExperimentResponse}
     * ({@code promote_candidate}, {@code discard}, or {@code continue}).
     *
     * @throws IllegalArgumentException if {@code request} is null, {@code namespace} is blank,
     *                                  or {@code specYaml} fails validation
     */
    public ExperimentResponse evaluate(ExperimentRequest request) throws Exception {
        if (request == null) {
            throw new IllegalArgumentException("Experiment evaluation request body is required");
        }
        if (request.namespace() == null || request.namespace().isBlank()) {
            throw new IllegalArgumentException("namespace is required");
        }

        DarkFactorySpec spec = SpecParser.parseOrDefault(request.specYaml());
        DarkFactorySpec.Experiment expSpec = spec.experiment();
        String namespace = request.namespace().trim();
        boolean finalMeasurement = request.isFinalMeasurement();

        String baselineSelector = request.resolvedBaselineSelector(expSpec);
        String candidateSelector = request.resolvedCandidateSelector(expSpec);
        LabelValue baselineLabel = parseLabelSelector(baselineSelector, "variant",
                ExperimentRequest.DEFAULT_BASELINE_VARIANT);
        LabelValue candidateLabel = parseLabelSelector(candidateSelector, "variant",
                ExperimentRequest.DEFAULT_CANDIDATE_VARIANT);
        String groupLabel = baselineLabel.key().equals(candidateLabel.key()) ? baselineLabel.key() : "variant";
        String baselineVariant = baselineLabel.value();
        String candidateVariant = candidateLabel.value();

        double minLift = resolveMinLift(expSpec);
        int minSamples = resolveMinSamples(expSpec);
        double maxErrorRate = resolveMaxErrorRate(spec);

        String ns = sanitizeLabelValue(namespace);
        String window = prometheusClient.queryWindow();
        Map<String, Double> attemptsByCohort = queryIndexed(
                String.format("sum by (%s) (increase(%s{namespace=\"%s\"}[%s]))",
                        groupLabel, prometheusClient.attemptsMetric(), ns, window),
                groupLabel);
        Map<String, Double> completedByCohort = queryIndexed(
                String.format("sum by (%s) (increase(%s{namespace=\"%s\"}[%s]))",
                        groupLabel, prometheusClient.completedMetric(), ns, window),
                groupLabel);
        Map<String, Double> httpTotalByCohort = queryIndexed(
                String.format("sum by (%s) (increase(http_server_requests_seconds_count{namespace=\"%s\"}[%s]))",
                        groupLabel, ns, window),
                groupLabel);
        Map<String, Double> http5xxByCohort = queryIndexed(
                String.format("sum by (%s) (increase(http_server_requests_seconds_count{namespace=\"%s\",status=~\"5..\"}[%s]))",
                        groupLabel, ns, window),
                groupLabel);

        ConversionStats.CohortStats baselineStats = ConversionStats.CohortStats.of(
                baselineVariant,
                Math.round(safeCount(attemptsByCohort, baselineVariant)),
                Math.round(safeCount(completedByCohort, baselineVariant)));
        ConversionStats.CohortStats candidateStats = ConversionStats.CohortStats.of(
                candidateVariant,
                Math.round(safeCount(attemptsByCohort, candidateVariant)),
                Math.round(safeCount(completedByCohort, candidateVariant)));

        ConversionStats.ExperimentEvaluation eval = ConversionStats.evaluateExperiment(
                baselineStats, candidateStats, minLift, minSamples);

        double candidateHttpTotal = safeCount(httpTotalByCohort, candidateVariant);
        double candidateHttp5xx = safeCount(http5xxByCohort, candidateVariant);
        boolean httpTelemetryAvailable = candidateHttpTotal > 0.0;
        double candidate5xxRate = httpTelemetryAvailable ? candidateHttp5xx / candidateHttpTotal : 0.0;
        boolean httpGuardrailPassed = httpTelemetryAvailable && Double.isFinite(candidate5xxRate)
                && candidate5xxRate <= maxErrorRate;

        String prompt = buildPrompt(spec, baselineVariant, candidateVariant, eval, candidate5xxRate, maxErrorRate);
        // delegateRemediation=false ensures experiments never trigger code-repair sandboxes,
        // while keeping repairBudget >= 1 so FactoryDecisionPolicy distinguishes REPAIR vs STOP accurately.
        AnalysisOutcome outcome = analysisService.analyze(
                prompt,
                namespace,
                baselineSelector,
                candidateSelector,
                null,
                null,
                null,
                PauseGate.DISABLED,
                new RoutingContext(0, 1, finalMeasurement),
                false);
        FactoryAction action = resolveAction(outcome);

        ExperimentResponse response = decide(
                eval, baselineVariant, candidateVariant, httpTelemetryAvailable, httpGuardrailPassed,
                candidate5xxRate, maxErrorRate, outcome, action, finalMeasurement);

        Log.infof("Experiment evaluated for namespace=%s (%s vs %s): decision=%s, winner=%s, "
                        + "lift=%+.1fpp, z=%.2f, samples=%d/%d, healthGuardrailPassed=%s, action=%s",
                namespace, baselineVariant, candidateVariant, response.decision(), response.winner(),
                eval.lift() * 100.0, eval.zScore(), baselineStats.attempts(), candidateStats.attempts(),
                response.healthGuardrailPassed(), action != null ? action.wireName() : "none");

        return response;
    }

    private ExperimentResponse decide(ConversionStats.ExperimentEvaluation eval,
                                      String baselineVariant,
                                      String candidateVariant,
                                      boolean httpTelemetryAvailable,
                                      boolean httpGuardrailPassed,
                                      double candidate5xxRate,
                                      double maxErrorRate,
                                      AnalysisOutcome outcome,
                                      FactoryAction action,
                                      boolean finalMeasurement) {
        boolean analysisHealthFailed = action == FactoryAction.REPAIR || action == FactoryAction.STOP;
        boolean httpBreached = httpTelemetryAvailable && !httpGuardrailPassed;
        if (httpBreached || analysisHealthFailed) {
            String reason = httpBreached
                    ? String.format(Locale.ROOT,
                    "Candidate '%s' breached HTTP 5xx health guardrail (%.2f%% > %.2f%% ceiling)",
                    candidateVariant, candidate5xxRate * 100.0, maxErrorRate * 100.0)
                    : buildAnalysisGuardrailReason(candidateVariant, action, outcome);
            return buildResponse(ExperimentResponse.DECISION_DISCARD, false, baselineVariant, eval, false, reason);
        }

        if (!httpTelemetryAvailable) {
            if (finalMeasurement) {
                return buildResponse(ExperimentResponse.DECISION_DISCARD, false, baselineVariant, eval, false,
                        "Candidate HTTP 5xx telemetry unavailable in Prometheus at experiment end; refusing unverified promotion");
            }
            return buildResponse(ExperimentResponse.DECISION_CONTINUE, false, null, eval, false,
                    "Waiting for candidate HTTP telemetry in Prometheus before verifying health guardrails");
        }

        if (eval.significantLift() && action != FactoryAction.GATHER_MORE_EVIDENCE) {
            String reason = String.format(Locale.ROOT,
                    "Candidate '%s' achieved statistically significant lift of %+.1fpp "
                            + "(%.1f%% vs %.1f%%, z=%.2f, minLift=%.1fpp) with healthy guardrails",
                    candidateVariant, eval.lift() * 100.0,
                    eval.candidate().rate() * 100.0, eval.baseline().rate() * 100.0,
                    eval.zScore(), eval.minLift() * 100.0);
            return buildResponse(ExperimentResponse.DECISION_PROMOTE, true, candidateVariant, eval, true, reason);
        }

        if (eval.significantRegression()) {
            String reason = String.format(Locale.ROOT,
                    "Candidate '%s' showed statistically significant conversion regression of %+.1fpp "
                            + "(%.1f%% vs %.1f%%, z=%.2f)",
                    candidateVariant, eval.lift() * 100.0,
                    eval.candidate().rate() * 100.0, eval.baseline().rate() * 100.0,
                    eval.zScore());
            return buildResponse(ExperimentResponse.DECISION_DISCARD, false, baselineVariant, eval, true, reason);
        }

        if (finalMeasurement) {
            String reason;
            if (!eval.sufficientSamples()) {
                reason = String.format(Locale.ROOT,
                        "Inconclusive at experiment end: insufficient samples (baseline=%d, candidate=%d, minSamples=%d)",
                        eval.baseline().attempts(), eval.candidate().attempts(), eval.minSample());
            } else if (action == FactoryAction.GATHER_MORE_EVIDENCE) {
                reason = "Inconclusive at experiment end: decision model judged evidence still insufficient (gather_more_evidence)";
            } else if (eval.lift() < eval.minLift()) {
                reason = String.format(Locale.ROOT,
                        "Inconclusive at experiment end: lift %+.1fpp below minLift %.1fpp (z=%.2f)",
                        eval.lift() * 100.0, eval.minLift() * 100.0, eval.zScore());
            } else {
                reason = String.format(Locale.ROOT,
                        "Inconclusive at experiment end: lift %+.1fpp not statistically significant (z=%.2f)",
                        eval.lift() * 100.0, eval.zScore());
            }
            return buildResponse(ExperimentResponse.DECISION_DISCARD, false, baselineVariant, eval, true, reason);
        }

        String reason;
        if (eval.significantLift() && action == FactoryAction.GATHER_MORE_EVIDENCE) {
            reason = String.format(Locale.ROOT,
                    "Lift %+.1fpp (z=%.2f) observed, but decision model requested more evidence (gather_more_evidence)",
                    eval.lift() * 100.0, eval.zScore());
        } else if (!eval.sufficientSamples()) {
            reason = String.format(Locale.ROOT,
                    "Gathering more samples (baseline=%d, candidate=%d, minSamples=%d)",
                    eval.baseline().attempts(), eval.candidate().attempts(), eval.minSample());
        } else {
            reason = String.format(Locale.ROOT,
                    "Experiment inconclusive so far (lift=%+.1fpp, z=%.2f, minLift=%.1fpp); continuing measurement",
                    eval.lift() * 100.0, eval.zScore(), eval.minLift() * 100.0);
        }
        return buildResponse(ExperimentResponse.DECISION_CONTINUE, false, null, eval, true, reason);
    }

    private static ExperimentResponse buildResponse(String decision,
                                                    boolean promoteCandidate,
                                                    String winner,
                                                    ConversionStats.ExperimentEvaluation eval,
                                                    boolean healthGuardrailPassed,
                                                    String reason) {
        return new ExperimentResponse(
                decision,
                promoteCandidate,
                winner,
                eval.baseline().rate(),
                eval.candidate().rate(),
                eval.lift(),
                eval.zScore(),
                eval.baseline().attempts(),
                eval.candidate().attempts(),
                eval.minLift(),
                eval.minSample(),
                healthGuardrailPassed,
                reason,
                null);
    }

    private static String buildAnalysisGuardrailReason(String candidateVariant,
                                                       FactoryAction action,
                                                       AnalysisOutcome outcome) {
        String detail = "";
        if (outcome != null && outcome.result() != null) {
            AnalysisResult res = outcome.result();
            if (res.summary() != null && !res.summary().isBlank()) {
                detail = ": " + res.summary().trim();
            } else if (res.rootCause() != null && !res.rootCause().isBlank()) {
                detail = ": " + res.rootCause().trim();
            }
        }
        return String.format(Locale.ROOT,
                "Candidate '%s' failed health guardrail (analysis action=%s)%s",
                candidateVariant, action.wireName(), detail);
    }

    private double resolveMinLift(DarkFactorySpec.Experiment exp) {
        return (exp != null && exp.minLift() > 0.0) ? exp.minLift() : DEFAULT_MIN_LIFT;
    }

    private int resolveMinSamples(DarkFactorySpec.Experiment exp) {
        if (exp != null && exp.minSamples() > 0) {
            return exp.minSamples();
        }
        return Math.max(prometheusClient.minBusinessSample(), DEFAULT_MIN_SAMPLES);
    }

    private static double resolveMaxErrorRate(DarkFactorySpec spec) {
        if (spec != null) {
            for (DarkFactorySpec.Slo slo : spec.slos()) {
                if (slo != null && "http_error_rate".equalsIgnoreCase(slo.metric())
                        && slo.threshold() >= 0.0 && slo.threshold() <= 1.0) {
                    return slo.threshold();
                }
            }
        }
        return DEFAULT_MAX_ERROR_RATE;
    }

    private static double safeCount(Map<String, Double> map, String key) {
        double value = map.getOrDefault(key, 0.0);
        return (Double.isFinite(value) && value > 0.0) ? value : 0.0;
    }

    private Map<String, Double> queryIndexed(String promql, String groupLabel) {
        if (!prometheusClient.enabled()) {
            return Map.of();
        }
        Optional<List<PrometheusSample>> samples = prometheusClient.query(promql);
        if (samples.isEmpty()) {
            return Map.of();
        }
        Map<String, Double> indexed = new LinkedHashMap<>();
        for (PrometheusSample sample : samples.get()) {
            String key = sample.label(groupLabel);
            if (!key.isBlank()) {
                indexed.merge(key, sample.value(), Double::sum);
            }
        }
        return indexed;
    }

    private static FactoryAction resolveAction(AnalysisOutcome outcome) {
        if (outcome == null) {
            return null;
        }
        if (outcome.action() != null) {
            return outcome.action();
        }
        if (outcome.result() != null) {
            return outcome.result().promote() ? FactoryAction.PROMOTE : FactoryAction.STOP;
        }
        return null;
    }

    private static String buildPrompt(DarkFactorySpec spec,
                                      String baselineVariant,
                                      String candidateVariant,
                                      ConversionStats.ExperimentEvaluation eval,
                                      double candidate5xxRate,
                                      double maxErrorRate) {
        return String.format(Locale.ROOT,
                "Evaluate A/B experiment candidate variant '%s' against baseline variant '%s' for health guardrails "
                        + "and evidence sufficiency.%n%s%nCandidate HTTP 5xx rate=%.2f%% (ceiling=%.2f%%)%n%n%s",
                candidateVariant,
                baselineVariant,
                eval.formatExperimentLine(),
                candidate5xxRate * 100.0,
                maxErrorRate * 100.0,
                spec.toPromptSummary());
    }

    private static String sanitizeLabelValue(String value) {
        if (value == null || value.isBlank()) {
            return "default";
        }
        return value.replaceAll("[^a-zA-Z0-9_.-]", "");
    }

    private record LabelValue(String key, String value) {
    }

    private static LabelValue parseLabelSelector(String selector, String defaultKey, String defaultValue) {
        if (selector == null || selector.isBlank()) {
            return new LabelValue(defaultKey, defaultValue);
        }
        LabelValue fallback = new LabelValue(defaultKey, defaultValue);
        for (String part : selector.split(",")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length == 2 && !kv[0].isBlank() && !kv[1].isBlank()) {
                String k = kv[0].trim().replaceAll("[^a-zA-Z0-9_]", "");
                String v = kv[1].trim().replaceAll("[^a-zA-Z0-9_.-]", "");
                if ("variant".equals(k) || "role".equals(k)) {
                    return new LabelValue(k, v);
                }
                fallback = new LabelValue(k, v);
            }
        }
        return fallback;
    }
}
