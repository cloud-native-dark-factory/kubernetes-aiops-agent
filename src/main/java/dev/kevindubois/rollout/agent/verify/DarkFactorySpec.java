package dev.kevindubois.rollout.agent.verify;

import java.util.List;
import java.util.Locale;

/**
 * Structured representation of {@code dark-factory-spec.yaml} declaring
 * functional checks, Prometheus business SLOs, and an optional A/B experiment
 * hypothesis.
 */
public record DarkFactorySpec(
        String apiVersion,
        String name,
        List<FunctionalCheck> functionalChecks,
        List<Slo> slos,
        Experiment experiment
) {

    public static final String DEFAULT_API_VERSION = "dark-factory.io/v1alpha1";

    public DarkFactorySpec {
        functionalChecks = functionalChecks == null ? List.of() : List.copyOf(functionalChecks);
        slos = slos == null ? List.of() : List.copyOf(slos);
    }

    /**
     * HTTP functional invariant verified against the preview deployment.
     */
    public record FunctionalCheck(
            String name,
            String method,
            String path,
            int expectedStatus,
            String bodyContains
    ) {
        public FunctionalCheck {
            method = (method == null || method.isBlank()) ? "GET" : method.trim().toUpperCase(Locale.ROOT);
            expectedStatus = expectedStatus <= 0 ? 200 : expectedStatus;
        }
    }

    /**
     * Prometheus business or reliability SLO invariant evaluated across cohorts.
     */
    public record Slo(
            String name,
            String metric,
            String operator,
            double threshold,
            int minSamples
    ) {
        public Slo {
            operator = (operator == null || operator.isBlank()) ? ">=" : operator.trim();
            minSamples = Math.max(0, minSamples);
        }
    }

    /**
     * Optional Phase 5 A/B experiment hypothesis comparing a baseline variant
     * against a candidate variant on a target business metric.
     */
    public record Experiment(
            String name,
            String hypothesis,
            String metric,
            String baselineVariant,
            String candidateVariant,
            double minLift,
            int minSamples,
            String duration
    ) {
        public Experiment {
            minSamples = Math.max(0, minSamples);
        }
    }

    /**
     * Fallback spec used when {@code POST /verify} is called without an explicit
     * {@code specYaml} payload.
     */
    public static DarkFactorySpec defaultSpec() {
        return new DarkFactorySpec(
                DEFAULT_API_VERSION,
                "default",
                List.of(),
                List.of(new Slo("signup_conversion", "signup_conversion_rate", ">=", 0.30, 30)),
                null);
    }

    /**
     * Renders the declared functional checks, business SLO thresholds, and
     * optional experiment hypothesis concisely for the analysis prompt without
     * including any holdout fixtures.
     */
    public String toPromptSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append("DARK FACTORY SPEC");
        if (name != null && !name.isBlank()) {
            sb.append(" (name=").append(cleanInline(name));
            if (apiVersion != null && !apiVersion.isBlank()) {
                sb.append(", apiVersion=").append(cleanInline(apiVersion));
            }
            sb.append(')');
        }
        sb.append(":\n");

        if (!functionalChecks.isEmpty()) {
            sb.append("Functional checks:\n");
            for (FunctionalCheck check : functionalChecks) {
                sb.append("- ");
                if (check.name() != null && !check.name().isBlank()) {
                    sb.append(cleanInline(check.name())).append(": ");
                }
                sb.append(cleanInline(check.method())).append(' ').append(cleanInline(check.path()))
                        .append(" -> HTTP ").append(check.expectedStatus());
                if (check.bodyContains() != null && !check.bodyContains().isBlank()) {
                    sb.append(" (body contains '").append(cleanInline(check.bodyContains())).append("')");
                }
                sb.append('\n');
            }
        }

        if (!slos.isEmpty()) {
            sb.append("Business SLOs:\n");
            for (Slo slo : slos) {
                sb.append("- ");
                if (slo.name() != null && !slo.name().isBlank()) {
                    sb.append(cleanInline(slo.name())).append(": ");
                }
                sb.append(cleanInline(slo.metric())).append(' ').append(cleanInline(slo.operator())).append(' ')
                        .append(formatNumber(slo.threshold()));
                if (slo.minSamples() > 0) {
                    sb.append(" (minSamples=").append(slo.minSamples()).append(')');
                }
                sb.append('\n');
            }
        }

        if (experiment != null) {
            sb.append("Experiment: ");
            if (experiment.name() != null && !experiment.name().isBlank()) {
                sb.append(cleanInline(experiment.name())).append(' ');
            }
            sb.append('(')
                    .append(cleanInline(nonBlank(experiment.baselineVariant(), "baseline")))
                    .append(" vs ")
                    .append(cleanInline(nonBlank(experiment.candidateVariant(), "candidate")))
                    .append(", metric=").append(cleanInline(nonBlank(experiment.metric(), "unspecified")))
                    .append(", minLift=").append(formatNumber(experiment.minLift()))
                    .append(", minSamples=").append(experiment.minSamples());
            if (experiment.duration() != null && !experiment.duration().isBlank()) {
                sb.append(", duration=").append(cleanInline(experiment.duration()));
            }
            sb.append(')');
            if (experiment.hypothesis() != null && !experiment.hypothesis().isBlank()) {
                sb.append(" — ").append(cleanInline(experiment.hypothesis()));
            }
            sb.append('\n');
        }

        return sb.toString().trim();
    }

    private static String cleanInline(String value) {
        if (value == null) {
            return "";
        }
        return value.replaceAll("[\\r\\n\\p{Cntrl}]+", " ").trim().replace("\"", "'");
    }

    private static String formatNumber(double value) {
        if (value == Math.rint(value)) {
            return String.format(Locale.ROOT, "%.1f", value);
        }
        return String.format(Locale.ROOT, "%.4f", value)
                .replaceAll("0+$", "")
                .replaceAll("\\.$", ".0");
    }

    private static String nonBlank(String value, String fallback) {
        return value != null && !value.isBlank() ? value.trim() : fallback;
    }
}
