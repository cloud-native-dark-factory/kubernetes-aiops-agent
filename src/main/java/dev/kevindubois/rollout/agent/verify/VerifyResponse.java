package dev.kevindubois.rollout.agent.verify;

/**
 * Response payload for {@code POST /verify}. All text fields ({@code analysis},
 * {@code rootCause}, {@code remediation}, {@code sanitizedSummary}) have holdout
 * fixture literals stripped via {@link HoldoutSanitizer}.
 *
 * @param action               routed factory action ({@code promote}, {@code gather_more_evidence},
 *                             {@code repair}, or {@code stop}), or null on request/server error
 * @param promote              true only when the final verdict promotes the candidate
 * @param confidence           self-reported analysis confidence in [0, 100]
 * @param analysis             sanitized analysis summary
 * @param rootCause            sanitized root cause
 * @param remediation          sanitized remediation guidance
 * @param sanitizedSummary     sanitized one-line summary safe for CI logs and remediation titles
 * @param pollsUsed            number of analysis polls executed (1..maxPolls)
 * @param attempt              repair attempt count evaluated for this request
 * @param repairBudget         resolved repair budget applied for this request
 * @param remediationTriggered true when {@code RemediationAgent} was asynchronously invoked
 * @param error                error detail when the request failed, null on success
 */
public record VerifyResponse(
        String action,
        boolean promote,
        int confidence,
        String analysis,
        String rootCause,
        String remediation,
        String sanitizedSummary,
        int pollsUsed,
        int attempt,
        int repairBudget,
        boolean remediationTriggered,
        String error
) {

    public static VerifyResponse error(String error, String rootCause, int attempt, int repairBudget) {
        String safeError = error != null ? error : "Verification failed";
        return new VerifyResponse(
                null,
                false,
                0,
                safeError,
                rootCause != null ? rootCause : "Error",
                "",
                safeError,
                0,
                Math.max(0, attempt),
                Math.max(0, repairBudget),
                false,
                safeError);
    }
}
