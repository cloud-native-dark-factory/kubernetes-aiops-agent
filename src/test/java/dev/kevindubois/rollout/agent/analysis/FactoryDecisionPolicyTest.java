package dev.kevindubois.rollout.agent.analysis;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class FactoryDecisionPolicyTest {

    private final FactoryDecisionPolicy policy = new FactoryDecisionPolicy(3, 0.50, 0.50, 0.50);

    private static AnalysisResult result(boolean promote, IssueCategory category) {
        return new AnalysisResult(promote, 90, "analysis", "rootCause", "remediation",
                "summary", category, List.of());
    }

    @Test
    void healthyWithSufficientEvidenceRoutesToPromote() {
        GraderVerdict verdict = GraderVerdict.of(0.05, 0.92, FailureMode.HEALTHY, 0.96);

        FactoryDecision decision = policy.decide(result(true, IssueCategory.NO_ISSUES),
                Optional.of(verdict), RoutingContext.DEFAULT);

        assertThat(decision.action()).isEqualTo(FactoryAction.PROMOTE);
    }

    @Test
    void thinEvidenceRoutesToGatherMoreEvidenceEvenWhenHealthy() {
        GraderVerdict verdict = GraderVerdict.of(0.10, 0.20, FailureMode.HEALTHY, 0.85);

        FactoryDecision decision = policy.decide(result(true, IssueCategory.NO_ISSUES),
                Optional.of(verdict), RoutingContext.DEFAULT);

        assertThat(decision.action()).isEqualTo(FactoryAction.GATHER_MORE_EVIDENCE);
    }

    @Test
    void silentBusinessRegressionRoutesToRepairWhenBudgetRemains() {
        GraderVerdict verdict = GraderVerdict.of(0.08, 0.90, FailureMode.BUSINESS_REGRESSION, 0.94);

        FactoryDecision decision = policy.decide(result(false, IssueCategory.CODE_BUG),
                Optional.of(verdict), new RoutingContext(1, 3, false));

        assertThat(decision.action()).isEqualTo(FactoryAction.REPAIR);
    }

    @Test
    void repairBudgetExhaustionRoutesToStop() {
        GraderVerdict verdict = GraderVerdict.of(0.05, 0.95, FailureMode.CODE_DEFECT, 0.96);

        FactoryDecision decision = policy.decide(result(false, IssueCategory.CODE_BUG),
                Optional.of(verdict), new RoutingContext(3, 3, false));

        assertThat(decision.action()).isEqualTo(FactoryAction.STOP);
        assertThat(decision.resolvedCategory()).isNull();
        assertThat(decision.reason()).contains("budget exhausted");
    }

    @Test
    void operationalFailureAlwaysRoutesToStop() {
        GraderVerdict verdict = GraderVerdict.of(0.05, 0.95, FailureMode.OPERATIONAL_FAILURE, 0.93);

        FactoryDecision decision = policy.decide(result(false, IssueCategory.OPERATIONAL),
                Optional.of(verdict), new RoutingContext(0, 3, false));

        assertThat(decision.action()).isEqualTo(FactoryAction.STOP);
    }

    @Test
    void contradictedFalsePromoteOnBusinessRegressionRoutesToRepair() {
        GraderVerdict verdict = GraderVerdict.of(0.92, 0.90, FailureMode.BUSINESS_REGRESSION, 0.91);

        FactoryDecision decision = policy.decide(result(true, IssueCategory.NO_ISSUES),
                Optional.of(verdict), new RoutingContext(0, 3, false));

        assertThat(decision.action()).isEqualTo(FactoryAction.REPAIR);
    }

    @Test
    void ambiguousCodeVsOperationalDistributionRoutesToOperationalIssueInsteadOfPr() {
        GraderVerdict verdict = new GraderVerdict(
                0.08, 0.92, FailureMode.CODE_DEFECT, 0.50,
                Map.of("code_defect", 0.50, "operational_failure", 0.42, "business_regression", 0.02, "healthy", 0.06));

        FactoryDecision decision = policy.decide(result(false, IssueCategory.CODE_BUG),
                Optional.of(verdict), new RoutingContext(0, 3, false));

        assertThat(decision.action()).isEqualTo(FactoryAction.STOP);
        assertThat(decision.resolvedCategory()).isEqualTo(IssueCategory.OPERATIONAL);
        assertThat(decision.reason()).contains("Ambiguous failure category");
    }

    @Test
    void splitCodeAndBusinessMassBeatingOperationalByMarginRoutesToRepairPr() {
        GraderVerdict verdict = new GraderVerdict(
                0.10, 0.95, FailureMode.BUSINESS_REGRESSION, 0.48,
                Map.of("business_regression", 0.48, "code_defect", 0.34, "operational_failure", 0.08, "healthy", 0.10));

        FactoryDecision decision = policy.decide(result(false, IssueCategory.CODE_BUG),
                Optional.of(verdict), new RoutingContext(0, 3, false));

        assertThat(decision.action()).isEqualTo(FactoryAction.REPAIR);
        assertThat(decision.resolvedCategory()).isEqualTo(IssueCategory.CODE_BUG);
    }

    @Test
    void operationalGraderOverridesMislabelledCodeBugFromChatModel() {
        GraderVerdict verdict = new GraderVerdict(
                0.12, 0.94, FailureMode.OPERATIONAL_FAILURE, 0.85,
                Map.of("operational_failure", 0.85, "code_defect", 0.10, "business_regression", 0.02, "healthy", 0.03));

        FactoryDecision decision = policy.decide(result(false, IssueCategory.CODE_BUG),
                Optional.of(verdict), new RoutingContext(0, 3, false));

        assertThat(decision.action()).isEqualTo(FactoryAction.STOP);
        assertThat(decision.resolvedCategory()).isEqualTo(IssueCategory.OPERATIONAL);
    }

    @Test
    void rollbackWhileSystemOneClassifiesHealthyHaltsWithoutOperationalIssue() {
        GraderVerdict verdict = new GraderVerdict(
                0.10, 0.95, FailureMode.HEALTHY, 0.80,
                Map.of("healthy", 0.80, "code_defect", 0.10, "business_regression", 0.05, "operational_failure", 0.05));

        FactoryDecision decision = policy.decide(result(false, IssueCategory.CODE_BUG),
                Optional.of(verdict), new RoutingContext(0, 3, false));

        assertThat(decision.action()).isEqualTo(FactoryAction.STOP);
        assertThat(decision.resolvedCategory()).isNull();
        assertThat(decision.reason()).contains("classified canary as healthy");
    }

    @Test
    void operationalFailureOverridesChatModelPromote() {
        GraderVerdict verdict = new GraderVerdict(
                0.88, 0.92, FailureMode.OPERATIONAL_FAILURE, 0.84,
                Map.of("operational_failure", 0.84, "code_defect", 0.08, "business_regression", 0.04, "healthy", 0.04));

        FactoryDecision decision = policy.decide(result(true, IssueCategory.NO_ISSUES),
                Optional.of(verdict), new RoutingContext(0, 3, false));

        assertThat(decision.action()).isEqualTo(FactoryAction.STOP);
        assertThat(decision.resolvedCategory()).isEqualTo(IssueCategory.OPERATIONAL);
    }

    @Test
    void exactMarginBoundaryRoutesToRepairPr() {
        GraderVerdict verdict = new GraderVerdict(
                0.08, 0.95, FailureMode.CODE_DEFECT, 0.55,
                Map.of("code_defect", 0.55, "operational_failure", 0.40, "business_regression", 0.0, "healthy", 0.05));

        FactoryDecision decision = policy.decide(result(false, IssueCategory.CODE_BUG),
                Optional.of(verdict), new RoutingContext(0, 3, false));

        assertThat(decision.action()).isEqualTo(FactoryAction.REPAIR);
        assertThat(decision.resolvedCategory()).isEqualTo(IssueCategory.CODE_BUG);
    }

    @Test
    void graderVerdictProbabilityHelpersHandleSingleEntryAndFullDistributions() {
        assertThat(GraderVerdict.of(0.05, 0.95, FailureMode.HEALTHY, 0.96).repairableProbability()).isEqualTo(0.0);
        assertThat(GraderVerdict.of(0.05, 0.95, FailureMode.CODE_DEFECT, 0.90).repairableProbability()).isEqualTo(0.90);
        assertThat(GraderVerdict.of(0.05, 0.95, FailureMode.BUSINESS_REGRESSION, 0.85).repairableProbability()).isEqualTo(0.85);
        assertThat(GraderVerdict.of(0.05, 0.95, FailureMode.OPERATIONAL_FAILURE, 0.88).operationalProbability()).isEqualTo(0.88);
    }

    @Test
    void fallbackWithoutGraderHonorsCategoryAndBudget() {
        FactoryDecision promote = policy.decide(result(true, IssueCategory.NO_ISSUES), Optional.empty(), RoutingContext.DEFAULT);
        FactoryDecision repair = policy.decide(result(false, IssueCategory.CODE_BUG), Optional.empty(), new RoutingContext(0, 2, false));
        FactoryDecision exhausted = policy.decide(result(false, IssueCategory.CODE_BUG), Optional.empty(), new RoutingContext(2, 2, false));
        FactoryDecision operational = policy.decide(result(false, IssueCategory.OPERATIONAL), Optional.empty(), RoutingContext.DEFAULT);

        assertThat(promote.action()).isEqualTo(FactoryAction.PROMOTE);
        assertThat(repair.action()).isEqualTo(FactoryAction.REPAIR);
        assertThat(repair.resolvedCategory()).isEqualTo(IssueCategory.CODE_BUG);
        assertThat(exhausted.action()).isEqualTo(FactoryAction.STOP);
        assertThat(exhausted.resolvedCategory()).isNull();
        assertThat(operational.action()).isEqualTo(FactoryAction.STOP);
        assertThat(operational.resolvedCategory()).isEqualTo(IssueCategory.OPERATIONAL);
    }
}
