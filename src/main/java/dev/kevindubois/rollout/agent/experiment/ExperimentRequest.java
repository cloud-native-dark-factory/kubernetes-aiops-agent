package dev.kevindubois.rollout.agent.experiment;

import dev.kevindubois.rollout.agent.verify.DarkFactorySpec;

/**
 * Request payload for {@code POST /experiment/evaluate}, comparing a baseline
 * variant against a candidate variant using deterministic Prometheus conversion
 * statistics and System One health/sufficiency checks.
 *
 * @param namespace         Kubernetes namespace running the experiment pods (required)
 * @param baselineSelector  label selector for baseline variant pods (takes precedence over spec;
 *                          defaults to {@code variant=baseline})
 * @param candidateSelector label selector for candidate variant pods (takes precedence over spec;
 *                          defaults to {@code variant=single-step})
 * @param specYaml          optional {@code dark-factory-spec.yaml} document declaring experiment
 *                          variants, {@code minLift}, {@code minSamples}, and {@code http_error_rate} SLO
 * @param finalMeasurement  when true, inconclusive or below-{@code minLift} experiments discard the
 *                          candidate instead of continuing (defaults to {@code false})
 */
public record ExperimentRequest(
        String namespace,
        String baselineSelector,
        String candidateSelector,
        String specYaml,
        Boolean finalMeasurement
) {

    public static final String DEFAULT_BASELINE_VARIANT = "baseline";
    public static final String DEFAULT_CANDIDATE_VARIANT = "single-step";
    public static final String DEFAULT_BASELINE_SELECTOR = "variant=" + DEFAULT_BASELINE_VARIANT;
    public static final String DEFAULT_CANDIDATE_SELECTOR = "variant=" + DEFAULT_CANDIDATE_VARIANT;

    public ExperimentRequest {
        finalMeasurement = Boolean.TRUE.equals(finalMeasurement);
    }

    public boolean isFinalMeasurement() {
        return Boolean.TRUE.equals(finalMeasurement);
    }

    public String resolvedBaselineSelector() {
        return resolvedBaselineSelector(null);
    }

    public String resolvedBaselineSelector(DarkFactorySpec.Experiment exp) {
        if (baselineSelector != null && !baselineSelector.isBlank()) {
            return baselineSelector.trim();
        }
        if (exp != null && exp.baselineVariant() != null && !exp.baselineVariant().isBlank()) {
            return "variant=" + exp.baselineVariant().trim();
        }
        return DEFAULT_BASELINE_SELECTOR;
    }

    public String resolvedCandidateSelector() {
        return resolvedCandidateSelector(null);
    }

    public String resolvedCandidateSelector(DarkFactorySpec.Experiment exp) {
        if (candidateSelector != null && !candidateSelector.isBlank()) {
            return candidateSelector.trim();
        }
        if (exp != null && exp.candidateVariant() != null && !exp.candidateVariant().isBlank()) {
            return "variant=" + exp.candidateVariant().trim();
        }
        return DEFAULT_CANDIDATE_SELECTOR;
    }
}
