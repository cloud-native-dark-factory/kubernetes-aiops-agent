package dev.kevindubois.rollout.agent.analysis;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.Optional;

/**
 * Deterministic Java policy that combines the System One atomic probabilities
 * ({@code conclusion_contradicted}, {@code evidence_sufficient},
 * {@code failure_mode}) with retry-budget state to route each measurement to
 * {@link FactoryAction#PROMOTE}, {@link FactoryAction#GATHER_MORE_EVIDENCE},
 * {@link FactoryAction#REPAIR}, or {@link FactoryAction#STOP}.
 *
 * <p>Automated code repair (GitHub PR) requires the combined code-patchable
 * probability ({@code code_defect + business_regression}) to beat
 * {@code operational_failure} by at least {@code categoryMargin}. Ambiguous
 * splits resolve to {@link IssueCategory#OPERATIONAL} so a human triages a
 * GitHub issue instead of receiving an uncertain LLM patch. When the grader is
 * unavailable, the policy fails open to the chat model's {@link IssueCategory}.
 */
@ApplicationScoped
public class FactoryDecisionPolicy {

    /** Default margin by which repairable failure modes must beat operational_failure before opening a PR. */
    public static final double DEFAULT_CATEGORY_MARGIN = 0.15;

    private final int defaultRepairBudget;
    private final double contradictedThreshold;
    private final double sufficientThreshold;
    private final double failureModeThreshold;
    private final double categoryMargin;

    public FactoryDecisionPolicy(int defaultRepairBudget, double contradictedThreshold,
                                 double sufficientThreshold, double failureModeThreshold) {
        this(defaultRepairBudget, contradictedThreshold, sufficientThreshold, failureModeThreshold,
                DEFAULT_CATEGORY_MARGIN);
    }

    @Inject
    public FactoryDecisionPolicy(
            @ConfigProperty(name = "factory.repair.budget", defaultValue = "3") int defaultRepairBudget,
            @ConfigProperty(name = "factory.decision.contradicted-threshold", defaultValue = "0.50") double contradictedThreshold,
            @ConfigProperty(name = "factory.decision.sufficient-threshold", defaultValue = "0.50") double sufficientThreshold,
            @ConfigProperty(name = "factory.decision.failure-mode-threshold", defaultValue = "0.50") double failureModeThreshold,
            @ConfigProperty(name = "factory.decision.category-margin", defaultValue = "0.15") double categoryMargin) {
        this.defaultRepairBudget = Math.max(0, defaultRepairBudget);
        this.contradictedThreshold = contradictedThreshold;
        this.sufficientThreshold = sufficientThreshold;
        this.failureModeThreshold = failureModeThreshold;
        this.categoryMargin = Math.max(0.0, categoryMargin);
    }

    public int defaultRepairBudget() {
        return defaultRepairBudget;
    }

    public double categoryMargin() {
        return categoryMargin;
    }

    /**
     * Routes the completed analysis and optional System One verdict into a single
     * {@link FactoryDecision}.
     */
    public FactoryDecision decide(AnalysisResult result, Optional<GraderVerdict> verdictOpt, RoutingContext context) {
        RoutingContext ctx = context != null ? context : new RoutingContext(0, defaultRepairBudget, false);
        if (verdictOpt == null || verdictOpt.isEmpty()) {
            return fallbackWithoutGrader(result, ctx);
        }

        GraderVerdict v = verdictOpt.get();
        boolean contradicted = v.contradicted() >= contradictedThreshold;
        boolean sufficient = v.sufficient() >= sufficientThreshold;
        FailureMode mode = v.failureMode();
        double modeProb = v.selectedFailureModeProbability();
        double repairableProb = v.repairableProbability();
        double operationalProb = v.operationalProbability();
        double margin = repairableProb - operationalProb;

        // 1. Operational / infrastructure failures always halt automated code repair
        //    and resolve to IssueCategory.OPERATIONAL so a GitHub issue is opened.
        if ((mode == FailureMode.OPERATIONAL_FAILURE && modeProb >= failureModeThreshold)
                || (!result.promote() && result.issueCategory() == IssueCategory.OPERATIONAL && !contradicted && margin < categoryMargin)) {
            return new FactoryDecision(FactoryAction.STOP,
                    "Operational failure detected; halting automated code repair",
                    v, IssueCategory.OPERATIONAL);
        }

        // 2. Thin evidence never triggers code repair. On early measurements the rollout
        //    gathers more data; on a final measurement AnalysisService blocks 100% promotion.
        if (!sufficient) {
            return new FactoryDecision(FactoryAction.GATHER_MORE_EVIDENCE,
                    String.format("Evidence insufficient (P(sufficient)=%.2f < %.2f)",
                            v.sufficient(), sufficientThreshold),
                    v, IssueCategory.NO_ISSUES);
        }

        // 3. Confirmed code defect or business regression with sufficient evidence:
        //    require a clear margin over operational_failure before opening a PR;
        //    otherwise open a triage issue instead. Do not fabricate an operational
        //    issue when System One classifies the canary as healthy.
        boolean repairableMode = repairableProb >= failureModeThreshold;
        boolean uncontradictedRollback = !result.promote() && !contradicted
                && result.issueCategory() != IssueCategory.OPERATIONAL;

        if (uncontradictedRollback && mode == FailureMode.HEALTHY && !repairableMode) {
            return new FactoryDecision(FactoryAction.STOP,
                    String.format("Analysis rolled back while decision model classified canary as healthy (P(healthy)=%.2f); halting without remediation",
                            v.probabilityOf(FailureMode.HEALTHY)),
                    v, null);
        }

        if (repairableMode || uncontradictedRollback) {
            if (margin < categoryMargin) {
                return new FactoryDecision(FactoryAction.STOP,
                        String.format("Ambiguous failure category (P(code/business)=%.2f vs P(operational)=%.2f, margin < %.2f); opening issue instead of PR",
                                repairableProb, operationalProb, categoryMargin),
                        v, IssueCategory.OPERATIONAL);
            }
            if (!ctx.budgetRemaining()) {
                return new FactoryDecision(FactoryAction.STOP,
                        String.format("Repair budget exhausted (%d/%d attempts)", ctx.attempt(), ctx.repairBudget()),
                        v, null);
            }
            String defectLabel = mode == FailureMode.BUSINESS_REGRESSION
                    ? "business metric regression" : "code defect";
            return new FactoryDecision(FactoryAction.REPAIR,
                    String.format("Sufficient evidence of %s (attempt %d/%d)",
                            defectLabel, ctx.attempt() + 1, ctx.repairBudget()),
                    v, IssueCategory.CODE_BUG);
        }

        // 4. Unresolved contradiction (for example LLM rolled back a healthy canary, or
        //    promoted despite an unexplained dispute) halts autonomous promotion.
        if (contradicted) {
            return new FactoryDecision(FactoryAction.STOP,
                    String.format("Conclusion contradicted by evidence (P(contradicted)=%.2f)",
                            v.contradicted()),
                    v, null);
        }

        // 5. Healthy canary with sufficient, uncontradicted evidence.
        return new FactoryDecision(FactoryAction.PROMOTE,
                String.format("Evidence supports promotion (P(sufficient)=%.2f, P(contradicted)=%.2f)",
                        v.sufficient(), v.contradicted()),
                v, IssueCategory.NO_ISSUES);
    }

    private FactoryDecision fallbackWithoutGrader(AnalysisResult result, RoutingContext ctx) {
        if (result.promote()) {
            return new FactoryDecision(FactoryAction.PROMOTE,
                    "Grader unavailable; following analysis promote decision",
                    null, IssueCategory.NO_ISSUES);
        }
        if (result.issueCategory() == IssueCategory.OPERATIONAL) {
            return new FactoryDecision(FactoryAction.STOP,
                    "Grader unavailable; operational failure requires escalation issue",
                    null, IssueCategory.OPERATIONAL);
        }
        if (!ctx.budgetRemaining()) {
            return new FactoryDecision(FactoryAction.STOP,
                    String.format("Grader unavailable; repair budget exhausted (%d/%d attempts)",
                            ctx.attempt(), ctx.repairBudget()),
                    null, null);
        }
        return new FactoryDecision(FactoryAction.REPAIR,
                String.format("Grader unavailable; delegating repair (attempt %d/%d)",
                        ctx.attempt() + 1, ctx.repairBudget()),
                null, IssueCategory.CODE_BUG);
    }
}
