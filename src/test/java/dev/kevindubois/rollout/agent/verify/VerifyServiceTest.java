package dev.kevindubois.rollout.agent.verify;

import dev.kevindubois.rollout.agent.analysis.AnalysisOutcome;
import dev.kevindubois.rollout.agent.analysis.AnalysisResult;
import dev.kevindubois.rollout.agent.analysis.AnalysisService;
import dev.kevindubois.rollout.agent.analysis.FactoryAction;
import dev.kevindubois.rollout.agent.analysis.FactoryDecisionPolicy;
import dev.kevindubois.rollout.agent.analysis.IssueCategory;
import dev.kevindubois.rollout.agent.analysis.PauseGate;
import dev.kevindubois.rollout.agent.analysis.RoutingContext;
import dev.kevindubois.rollout.agent.remediation.RemediationAgent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VerifyServiceTest {

    private static final String SPEC_YAML = """
            apiVersion: dark-factory.io/v1alpha1
            name: dark-factory-dashboard
            slos:
              - name: signup_conversion
                metric: signup_conversion_rate
                operator: ">="
                threshold: 0.30
                minSamples: 30
            """;

    @Mock
    AnalysisService analysisService;

    @Mock
    RemediationAgent remediationAgent;

    private FactoryDecisionPolicy decisionPolicy;
    private List<Duration> recordedSleeps;
    private VerifyService verifyService;

    @BeforeEach
    void setUp() {
        decisionPolicy = new FactoryDecisionPolicy(3, 0.50, 0.50, 0.50);
        recordedSleeps = new ArrayList<>();
        verifyService = new VerifyService(analysisService, decisionPolicy, remediationAgent, recordedSleeps::add);
    }

    @Test
    void gatherMoreEvidenceSettlesToPromoteOnSecondPoll() throws Exception {
        AnalysisOutcome thinPoll = new AnalysisOutcome(
                result(true, 65, "Thin sample (12/500 requests)", "No issues", "Wait", "Thin sample", IssueCategory.NO_ISSUES),
                null, FactoryAction.GATHER_MORE_EVIDENCE, false, "diag-poll-1");
        AnalysisOutcome promotedPoll = new AnalysisOutcome(
                result(true, 95, "All SLOs met (42% conversion)", "No issues", "Promote", "Healthy preview", IssueCategory.NO_ISSUES),
                null, FactoryAction.PROMOTE, false, "diag-poll-2");

        when(analysisService.analyze(anyString(), eq("preview-pr-42"), eq("role=stable"), eq("role=canary"),
                isNull(), isNull(), eq("main"), eq(PauseGate.DISABLED), any(RoutingContext.class), eq(false)))
                .thenReturn(thinPoll, promotedPoll);

        VerifyRequest request = new VerifyRequest(
                "preview-pr-42", null, null, SPEC_YAML, null, null,
                "https://github.com/org/app", null, 0, null, 3, 10, true);

        VerifyResponse response = verifyService.verify(request);

        assertThat(response.action()).isEqualTo("promote");
        assertThat(response.promote()).isTrue();
        assertThat(response.pollsUsed()).isEqualTo(2);
        assertThat(response.remediationTriggered()).isFalse();
        assertThat(response.error()).isNull();
        assertThat(recordedSleeps).containsExactly(Duration.ofSeconds(10));

        ArgumentCaptor<RoutingContext> ctxCaptor = ArgumentCaptor.forClass(RoutingContext.class);
        verify(analysisService, times(2)).analyze(anyString(), eq("preview-pr-42"), eq("role=stable"),
                eq("role=canary"), isNull(), isNull(), eq("main"), eq(PauseGate.DISABLED),
                ctxCaptor.capture(), eq(false));
        assertThat(ctxCaptor.getAllValues())
                .extracting(RoutingContext::finalMeasurement)
                .containsExactly(false, false);

        verify(remediationAgent, never()).remediate(any(), anyString(), anyString(), anyString(), any(Function.class));
        verify(remediationAgent, never()).remediate(any(), any(), any(), any());
    }

    @Test
    void exhaustingMaxPollsMarksFinalMeasurementAndBlocksPromotion() throws Exception {
        AnalysisOutcome thinPoll = new AnalysisOutcome(
                result(true, 60, "Still waiting for traffic", "Insufficient sample", "Wait", "Thin sample", IssueCategory.NO_ISSUES),
                null, FactoryAction.GATHER_MORE_EVIDENCE, false, "");

        when(analysisService.analyze(anyString(), eq("preview-pr-43"), eq("role=stable"), eq("role=canary"),
                isNull(), isNull(), eq("fix/pr-43"), eq(PauseGate.DISABLED), any(RoutingContext.class), eq(false)))
                .thenReturn(thinPoll);

        VerifyRequest request = new VerifyRequest(
                "preview-pr-43", null, null, SPEC_YAML, null, null,
                "https://github.com/org/app", "fix/pr-43", 0, 3, 3, 5, true);

        VerifyResponse response = verifyService.verify(request);

        assertThat(response.action()).isEqualTo("gather_more_evidence");
        assertThat(response.promote()).isFalse();
        assertThat(response.pollsUsed()).isEqualTo(3);
        assertThat(response.remediationTriggered()).isFalse();
        assertThat(recordedSleeps).containsExactly(Duration.ofSeconds(5), Duration.ofSeconds(5));

        ArgumentCaptor<RoutingContext> ctxCaptor = ArgumentCaptor.forClass(RoutingContext.class);
        verify(analysisService, times(3)).analyze(anyString(), eq("preview-pr-43"), eq("role=stable"),
                eq("role=canary"), isNull(), isNull(), eq("fix/pr-43"), eq(PauseGate.DISABLED),
                ctxCaptor.capture(), eq(false));
        assertThat(ctxCaptor.getAllValues())
                .extracting(RoutingContext::finalMeasurement)
                .containsExactly(false, false, true);

        verify(remediationAgent, never()).remediate(any(), anyString(), anyString(), anyString(), any(Function.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void repairTriggersSanitizedRemediationOnceOnFinalVerdictUsingPrBranch() throws Exception {
        AnalysisOutcome poll1 = new AnalysisOutcome(
                result(true, 55, "Early sample", "No issues", "Wait", "Early", IssueCategory.NO_ISSUES),
                null, FactoryAction.GATHER_MORE_EVIDENCE, false, "early logs");
        AnalysisOutcome poll2 = new AnalysisOutcome(
                result(false, 96,
                        "Invariant signup_completion failed: canary 0.0% (0/40) vs stable 42.0%. Saw alice@secret.test [HOLDOUT_FIXTURE: coupon=Z99]",
                        "SignupService dropped alice@secret.test at SignupService.java:64",
                        "Fix SignupService.complete() for alice@secret.test",
                        "Silent signup drop for alice@secret.test",
                        IssueCategory.CODE_BUG),
                null,
                FactoryAction.REPAIR,
                false,
                "ERROR java.lang.NullPointerException at SignupService.complete(SignupService.java:64) payload=alice@secret.test");

        when(analysisService.analyze(anyString(), eq("preview-pr-42"), eq("role=stable"), eq("role=canary"),
                isNull(), isNull(), eq("fix/signup-pr-42"), eq(PauseGate.DISABLED), any(RoutingContext.class), eq(false)))
                .thenReturn(poll1, poll2);
        when(remediationAgent.remediate(any(), anyString(), anyString(), anyString(), any(Function.class)))
                .thenReturn(true);

        VerifyRequest request = new VerifyRequest(
                "preview-pr-42",
                "role=stable",
                "role=canary",
                SPEC_YAML,
                "invariant signup_completion failed: 0/40 completed for alice@secret.test",
                List.of("alice@secret.test"),
                "https://github.com/cloud-native-dark-factory/dark-factory-dashboard",
                "fix/signup-pr-42",
                1,
                3,
                3,
                5,
                true);

        VerifyResponse response = verifyService.verify(request);

        assertThat(response.action()).isEqualTo("repair");
        assertThat(response.promote()).isFalse();
        assertThat(response.pollsUsed()).isEqualTo(2);
        assertThat(response.attempt()).isEqualTo(1);
        assertThat(response.repairBudget()).isEqualTo(3);
        assertThat(response.remediationTriggered()).isTrue();
        assertThat(response.analysis())
                .contains("Invariant signup_completion failed")
                .contains("canary 0.0% (0/40)")
                .doesNotContain("alice@secret.test")
                .doesNotContain("coupon=Z99");
        assertThat(response.rootCause()).doesNotContain("alice@secret.test");
        assertThat(response.sanitizedSummary()).doesNotContain("alice@secret.test");

        ArgumentCaptor<AnalysisResult> resultCaptor = ArgumentCaptor.forClass(AnalysisResult.class);
        ArgumentCaptor<String> contextCaptor = ArgumentCaptor.forClass(String.class);
        verify(remediationAgent, times(1)).remediate(
                resultCaptor.capture(),
                eq("https://github.com/cloud-native-dark-factory/dark-factory-dashboard"),
                eq("fix/signup-pr-42"),
                contextCaptor.capture(),
                any(Function.class));

        AnalysisResult delegatedResult = resultCaptor.getValue();
        assertThat(delegatedResult.analysis()).doesNotContain("alice@secret.test").doesNotContain("coupon=Z99");
        assertThat(delegatedResult.rootCause()).doesNotContain("alice@secret.test").contains("SignupService.java:64");
        assertThat(delegatedResult.remediation()).doesNotContain("alice@secret.test");

        String delegatedContext = contextCaptor.getValue();
        assertThat(delegatedContext)
                .contains("signup_conversion_rate >= 0.3")
                .contains("java.lang.NullPointerException at SignupService.complete(SignupService.java:64)")
                .doesNotContain("alice@secret.test");
    }

    @Test
    void stopWhenAttemptReachesRepairBudgetNeverTriggersRemediation() throws Exception {
        AnalysisOutcome stopOutcome = new AnalysisOutcome(
                result(false, 92, "Conversion still broken", "SignupService defect", "Escalate", "Budget exhausted", IssueCategory.CODE_BUG),
                null, FactoryAction.STOP, false, "diag");

        when(analysisService.analyze(anyString(), eq("preview-pr-42"), eq("role=stable"), eq("role=canary"),
                isNull(), isNull(), eq("fix/pr-42"), eq(PauseGate.DISABLED), any(RoutingContext.class), eq(false)))
                .thenReturn(stopOutcome);

        VerifyRequest request = new VerifyRequest(
                "preview-pr-42", null, null, SPEC_YAML, null, null,
                "https://github.com/org/app", "fix/pr-42", 3, 3, 3, 0, true);

        VerifyResponse response = verifyService.verify(request);

        assertThat(response.action()).isEqualTo("stop");
        assertThat(response.promote()).isFalse();
        assertThat(response.pollsUsed()).isEqualTo(1);
        assertThat(response.attempt()).isEqualTo(3);
        assertThat(response.repairBudget()).isEqualTo(3);
        assertThat(response.remediationTriggered()).isFalse();

        verify(remediationAgent, never()).remediate(any(), anyString(), anyString(), anyString(), any(Function.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void stopWithOperationalFailureTriggersIssueCreationWhenEnabled() throws Exception {
        AnalysisOutcome oomOutcome = new AnalysisOutcome(
                result(false, 91, "OutOfMemoryError in preview pod", "Java heap space exhausted", "Raise memory limit", "OOM", IssueCategory.OPERATIONAL),
                null, FactoryAction.STOP, true, "java.lang.OutOfMemoryError: Java heap space");

        when(analysisService.analyze(anyString(), eq("preview-pr-42"), eq("role=stable"), eq("role=canary"),
                isNull(), isNull(), eq("fix/pr-42"), eq(PauseGate.DISABLED), any(RoutingContext.class), eq(false)))
                .thenReturn(oomOutcome);
        when(remediationAgent.remediate(any(), anyString(), anyString(), anyString(), any(Function.class)))
                .thenReturn(true);

        VerifyRequest request = new VerifyRequest(
                "preview-pr-42", null, null, null, null, null,
                "https://github.com/org/app", "fix/pr-42", 0, 3, 2, 0, true);

        VerifyResponse response = verifyService.verify(request);

        assertThat(response.action()).isEqualTo("stop");
        assertThat(response.promote()).isFalse();
        assertThat(response.remediationTriggered()).isTrue();
        verify(remediationAgent, times(1)).remediate(
                any(AnalysisResult.class),
                eq("https://github.com/org/app"),
                eq("fix/pr-42"),
                anyString(),
                any(Function.class));
    }

    @Test
    void triggerRemediationFalseReturnsRepairVerdictWithoutDelegating() throws Exception {
        AnalysisOutcome repairOutcome = new AnalysisOutcome(
                result(false, 95, "Broken signup", "NPE in SignupService", "Add null check", "Broken signup", IssueCategory.CODE_BUG),
                null, FactoryAction.REPAIR, false, "diag");

        when(analysisService.analyze(anyString(), eq("preview-pr-42"), eq("role=stable"), eq("role=canary"),
                isNull(), isNull(), eq("main"), eq(PauseGate.DISABLED), any(RoutingContext.class), eq(false)))
                .thenReturn(repairOutcome);

        VerifyRequest request = new VerifyRequest(
                "preview-pr-42", null, null, SPEC_YAML, null, null,
                "https://github.com/org/app", null, 0, 3, 2, 0, false);

        VerifyResponse response = verifyService.verify(request);

        assertThat(response.action()).isEqualTo("repair");
        assertThat(response.promote()).isFalse();
        assertThat(response.remediationTriggered()).isFalse();
        verify(remediationAgent, never()).remediate(any(), anyString(), anyString(), anyString(), any(Function.class));
    }

    @Test
    void capsMaxPollsAtSix() throws Exception {
        AnalysisOutcome thinPoll = new AnalysisOutcome(
                result(true, 55, "Thin sample", "Insufficient sample", "Wait", "Thin", IssueCategory.NO_ISSUES),
                null, FactoryAction.GATHER_MORE_EVIDENCE, false, "");

        when(analysisService.analyze(anyString(), eq("preview-pr-99"), anyString(), anyString(),
                isNull(), isNull(), anyString(), eq(PauseGate.DISABLED), any(RoutingContext.class), anyBoolean()))
                .thenReturn(thinPoll);

        VerifyRequest request = new VerifyRequest(
                "preview-pr-99", null, null, null, null, null, null, null, 0, 3, 25, 0, false);

        VerifyResponse response = verifyService.verify(request);

        assertThat(response.pollsUsed()).isEqualTo(VerifyRequest.MAX_POLLS_CAP);
        assertThat(response.promote()).isFalse();
    }

    private static AnalysisResult result(boolean promote, int confidence, String analysis,
                                         String rootCause, String remediation, String summary,
                                         IssueCategory category) {
        return new AnalysisResult(promote, confidence, analysis, rootCause, remediation,
                summary, category, List.of());
    }
}
