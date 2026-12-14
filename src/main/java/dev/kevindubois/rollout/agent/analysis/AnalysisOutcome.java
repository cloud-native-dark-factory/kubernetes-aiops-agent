package dev.kevindubois.rollout.agent.analysis;

/**
 * Result of the analysis pipeline including orchestration effects that happen
 * after the workflow itself, such as the routed {@link FactoryAction}, the
 * policy-resolved {@link IssueCategory}, whether the failure is operational,
 * the combined diagnostic data, and any rollout pause requested by the
 * uncertainty or final-measurement gate.
 *
 * @param result             the final analysis result (after any escalation or final-measurement guard)
 * @param pausedRollout      the rollout name that was paused for review, or null
 * @param action             deterministic factory action ({@code promote}, {@code gather_more_evidence},
 *                           {@code repair}, or {@code stop})
 * @param operationalFailure true when the policy resolved the failure to {@link IssueCategory#OPERATIONAL}
 * @param diagnosticData     combined diagnostic report gathered during the workflow (may be empty)
 * @param resolvedCategory   policy-resolved {@link IssueCategory} (null when remediation should be skipped)
 */
public record AnalysisOutcome(
        AnalysisResult result,
        String pausedRollout,
        FactoryAction action,
        boolean operationalFailure,
        String diagnosticData,
        IssueCategory resolvedCategory) {

    public AnalysisOutcome {
        diagnosticData = diagnosticData == null ? "" : diagnosticData;
    }

    public AnalysisOutcome(AnalysisResult result, String pausedRollout, FactoryAction action,
                           boolean operationalFailure, String diagnosticData) {
        this(result, pausedRollout, action, operationalFailure, diagnosticData,
                operationalFailure ? IssueCategory.OPERATIONAL
                        : (action == FactoryAction.REPAIR ? IssueCategory.CODE_BUG
                        : (result != null ? result.issueCategory() : null)));
    }

    public AnalysisOutcome(AnalysisResult result, String pausedRollout, FactoryAction action) {
        this(result, pausedRollout, action,
                result != null && result.issueCategory() == IssueCategory.OPERATIONAL, "");
    }

    public AnalysisOutcome(AnalysisResult result, String pausedRollout) {
        this(result, pausedRollout,
                result != null && result.promote() ? FactoryAction.PROMOTE : FactoryAction.REPAIR);
    }

    public static AnalysisOutcome of(AnalysisResult result) {
        return new AnalysisOutcome(result, null);
    }
}
