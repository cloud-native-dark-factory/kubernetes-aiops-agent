package dev.kevindubois.rollout.agent.experiment;

/**
 * Response payload for {@code POST /experiment/evaluate}.
 *
 * @param decision              {@code "promote_candidate"}, {@code "discard"}, or {@code "continue"}
 *                              (null on request or server error)
 * @param promoteCandidate      true only when {@code decision} is {@code "promote_candidate"}
 * @param winner                candidate variant name on promote, baseline variant name on discard,
 *                              or null while continuing (or on error)
 * @param baselineRate          baseline cohort conversion rate in [0, 1]
 * @param candidateRate         candidate cohort conversion rate in [0, 1]
 * @param lift                  absolute conversion lift ({@code candidateRate - baselineRate})
 * @param zScore                two-proportion pooled z-score comparing candidate against baseline
 * @param baselineSamples       number of observed conversion attempts in the baseline cohort
 * @param candidateSamples      number of observed conversion attempts in the candidate cohort
 * @param minLift               required minimum absolute lift threshold
 * @param minSamples            required minimum conversion attempts per variant
 * @param healthGuardrailPassed true when HTTP 5xx error rate and System One health checks passed
 * @param reason                concise explanation of the decision
 * @param error                 error detail when the request failed, null on success
 */
public record ExperimentResponse(
        String decision,
        boolean promoteCandidate,
        String winner,
        double baselineRate,
        double candidateRate,
        double lift,
        double zScore,
        long baselineSamples,
        long candidateSamples,
        double minLift,
        int minSamples,
        boolean healthGuardrailPassed,
        String reason,
        String error
) {

    public static final String DECISION_PROMOTE = "promote_candidate";
    public static final String DECISION_DISCARD = "discard";
    public static final String DECISION_CONTINUE = "continue";

    public static ExperimentResponse error(String error) {
        String safeError = error != null ? error : "Experiment evaluation failed";
        return new ExperimentResponse(
                null,
                false,
                null,
                0.0,
                0.0,
                0.0,
                0.0,
                0L,
                0L,
                0.0,
                0,
                false,
                safeError,
                safeError);
    }
}
