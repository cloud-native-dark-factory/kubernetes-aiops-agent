package dev.kevindubois.rollout.agent.verify;

import com.fasterxml.jackson.annotation.JsonAlias;

import java.util.List;

/**
 * Request payload for {@code POST /verify}, used by CI pipelines (Argo Workflows,
 * Tekton, or local scripts) to verify an ephemeral preview deployment against
 * {@code dark-factory-spec.yaml} and optional sealed holdout results.
 *
 * @param namespace           Kubernetes namespace containing baseline and candidate preview pods (required)
 * @param baselineSelector    label selector for baseline pods (defaults to {@code role=stable})
 * @param candidateSelector   label selector for candidate pods (defaults to {@code role=canary})
 * @param specYaml            raw {@code dark-factory-spec.yaml} content (optional; falls back to default SLOs)
 * @param holdoutSummary      optional concise summary of violated holdout spec invariants and metric deltas
 * @param redactedLiterals    optional list of holdout fixture literals to strip from response and remediation payloads
 * @param repoUrl             optional GitHub repository URL for automated repair delegation
 * @param prBranch            optional PR head branch used as {@code baseBranch} for repair commits
 * @param attempt             0-based count of automated repair attempts already spent (defaults to 0)
 * @param repairBudget        optional repair attempt cap (defaults to {@code factory.repair.budget})
 * @param maxPolls            bounded number of {@code gather_more_evidence} polls (defaults to 3, capped at 6)
 * @param pollIntervalSeconds wait between polls in seconds (defaults to 15)
 * @param triggerRemediation  when true, triggers {@code RemediationAgent} asynchronously on {@code repair}
 *                            (or operational {@code stop}) if {@code repoUrl} is set (defaults to false)
 */
public record VerifyRequest(
        String namespace,
        String baselineSelector,
        String candidateSelector,
        String specYaml,
        @JsonAlias("holdoutReport") String holdoutSummary,
        List<String> redactedLiterals,
        String repoUrl,
        String prBranch,
        Integer attempt,
        Integer repairBudget,
        Integer maxPolls,
        Integer pollIntervalSeconds,
        Boolean triggerRemediation
) {

    public static final String DEFAULT_BASELINE_SELECTOR = "role=stable";
    public static final String DEFAULT_CANDIDATE_SELECTOR = "role=canary";
    public static final int DEFAULT_MAX_POLLS = 3;
    public static final int MAX_POLLS_CAP = 6;
    public static final int DEFAULT_POLL_INTERVAL_SECONDS = 15;

    public VerifyRequest {
        redactedLiterals = redactedLiterals == null ? List.of() : List.copyOf(redactedLiterals);
        attempt = attempt == null ? 0 : Math.max(0, attempt);
        triggerRemediation = Boolean.TRUE.equals(triggerRemediation);
    }

    public String resolvedBaselineSelector() {
        return baselineSelector == null || baselineSelector.isBlank()
                ? DEFAULT_BASELINE_SELECTOR
                : baselineSelector.trim();
    }

    public String resolvedCandidateSelector() {
        return candidateSelector == null || candidateSelector.isBlank()
                ? DEFAULT_CANDIDATE_SELECTOR
                : candidateSelector.trim();
    }

    public String resolvedBaseBranch() {
        return prBranch != null && !prBranch.isBlank() ? prBranch.trim() : "main";
    }

    public int resolvedMaxPolls() {
        if (maxPolls == null || maxPolls <= 0) {
            return DEFAULT_MAX_POLLS;
        }
        return Math.min(maxPolls, MAX_POLLS_CAP);
    }

    public int resolvedPollIntervalSeconds() {
        if (pollIntervalSeconds == null) {
            return DEFAULT_POLL_INTERVAL_SECONDS;
        }
        return Math.max(0, pollIntervalSeconds);
    }
}
