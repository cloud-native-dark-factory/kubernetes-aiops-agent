package dev.kevindubois.rollout.agent.analysis;

/**
 * Combined routing output from {@link FactoryDecisionPolicy}.
 *
 * @param action           deterministic next action ({@code promote}, {@code gather_more_evidence}, {@code repair}, {@code stop})
 * @param reason           short human-readable explanation of why this action was chosen
 * @param verdict          raw System One verdict used to derive the action, or {@code null} when the grader was unavailable
 * @param resolvedCategory remediation category decided by the policy ({@link IssueCategory#CODE_BUG} for automated PR,
 *                         {@link IssueCategory#OPERATIONAL} for GitHub triage issue, {@link IssueCategory#NO_ISSUES} when healthy,
 *                         or {@code null} when {@code AnalysisService} must skip remediation entirely — callers should not pass
 *                         {@code null} to {@code RemediationAgent}, which treats {@code null} as falling back to the analysis enum)
 */
public record FactoryDecision(
        FactoryAction action,
        String reason,
        GraderVerdict verdict,
        IssueCategory resolvedCategory
) {
    public FactoryDecision(FactoryAction action, String reason, GraderVerdict verdict) {
        this(action, reason, verdict, null);
    }
}
