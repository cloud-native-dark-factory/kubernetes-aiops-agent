package dev.kevindubois.rollout.agent.experiment;

import dev.kevindubois.rollout.agent.analysis.AnalysisOutcome;
import dev.kevindubois.rollout.agent.analysis.AnalysisResult;
import dev.kevindubois.rollout.agent.analysis.AnalysisService;
import dev.kevindubois.rollout.agent.analysis.FactoryAction;
import dev.kevindubois.rollout.agent.analysis.IssueCategory;
import dev.kevindubois.rollout.agent.analysis.PauseGate;
import dev.kevindubois.rollout.agent.analysis.RoutingContext;
import dev.kevindubois.rollout.agent.prometheus.PrometheusClient;
import dev.kevindubois.rollout.agent.prometheus.PrometheusSample;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ExperimentServiceTest {

    private static final String SPEC_YAML = """
            apiVersion: dark-factory.io/v1alpha1
            name: dark-factory-dashboard
            slos:
              - name: signup_conversion_floor
                metric: signup_conversion_rate
                operator: ">="
                threshold: 0.30
                minSamples: 40
              - name: http_error_rate_ceiling
                metric: http_error_rate
                operator: "<="
                threshold: 0.05
                minSamples: 100
            experiment:
              name: streamline-trial-signup
              hypothesis: "Single-step trial signup increases conversion by at least 5pp."
              metric: signup_conversion_rate
              baselineVariant: baseline
              candidateVariant: single-step
              minLift: 0.05
              minSamples: 200
              duration: 3m
            """;

    @Mock
    PrometheusClient prometheusClient;

    @Mock
    AnalysisService analysisService;

    private ExperimentService experimentService;

    @BeforeEach
    void setUp() {
        lenient().when(prometheusClient.enabled()).thenReturn(true);
        lenient().when(prometheusClient.queryWindow()).thenReturn("3m");
        lenient().when(prometheusClient.attemptsMetric()).thenReturn("signup_attempts_total");
        lenient().when(prometheusClient.completedMetric()).thenReturn("signup_completed_total");
        lenient().when(prometheusClient.minBusinessSample()).thenReturn(30);
        experimentService = new ExperimentService(prometheusClient, analysisService);
    }

    @Test
    void winningVariantPromotesWhenSystemOneAndHttpHealthy() throws Exception {
        stubPrometheus("baseline", 1000, 420, 2000, 10,
                "single-step", 1000, 540, 2000, 20);
        when(analysisService.analyze(anyString(), eq("quarkus-demo"), eq("variant=baseline"),
                eq("variant=single-step"), isNull(), isNull(), isNull(),
                eq(PauseGate.DISABLED), any(RoutingContext.class), eq(false)))
                .thenReturn(outcome(FactoryAction.PROMOTE, true, "Healthy experiment cohorts"));

        ExperimentRequest request = new ExperimentRequest("quarkus-demo", null, null, SPEC_YAML, false);
        ExperimentResponse response = experimentService.evaluate(request);

        assertThat(response.decision()).isEqualTo("promote_candidate");
        assertThat(response.promoteCandidate()).isTrue();
        assertThat(response.winner()).isEqualTo("single-step");
        assertThat(response.baselineRate()).isCloseTo(0.42, within(0.0001));
        assertThat(response.candidateRate()).isCloseTo(0.54, within(0.0001));
        assertThat(response.lift()).isCloseTo(0.12, within(0.0001));
        assertThat(response.zScore()).isGreaterThan(5.0);
        assertThat(response.baselineSamples()).isEqualTo(1000L);
        assertThat(response.candidateSamples()).isEqualTo(1000L);
        assertThat(response.minLift()).isEqualTo(0.05);
        assertThat(response.minSamples()).isEqualTo(200);
        assertThat(response.healthGuardrailPassed()).isTrue();
        assertThat(response.error()).isNull();

        verifyNeverDelegatesRemediation("quarkus-demo", "variant=baseline", "variant=single-step", 1);
    }

    @Test
    void httpHealthGuardrailBreachDiscardsEvenWithHighConversion() throws Exception {
        // Candidate has +18pp conversion lift, but 12% HTTP 5xx exceeds the 5% SLO ceiling.
        stubPrometheus("baseline", 1000, 420, 1000, 5,
                "single-step", 1000, 600, 1000, 120);
        when(analysisService.analyze(anyString(), eq("quarkus-demo"), eq("variant=baseline"),
                eq("variant=single-step"), isNull(), isNull(), isNull(),
                eq(PauseGate.DISABLED), any(RoutingContext.class), eq(false)))
                .thenReturn(outcome(FactoryAction.PROMOTE, true, "High conversion"));

        ExperimentRequest request = new ExperimentRequest("quarkus-demo", null, null, SPEC_YAML, false);
        ExperimentResponse response = experimentService.evaluate(request);

        assertThat(response.decision()).isEqualTo("discard");
        assertThat(response.promoteCandidate()).isFalse();
        assertThat(response.winner()).isEqualTo("baseline");
        assertThat(response.healthGuardrailPassed()).isFalse();
        assertThat(response.reason()).contains("HTTP 5xx").contains("12.00%");
        assertThat(response.error()).isNull();

        verifyNeverDelegatesRemediation("quarkus-demo", "variant=baseline", "variant=single-step", 1);
    }

    @Test
    void systemOneRepairOrStopActionDiscardsCandidate() throws Exception {
        stubPrometheus("baseline", 1000, 420, 1000, 5,
                "single-step", 1000, 560, 1000, 5);
        when(analysisService.analyze(anyString(), eq("quarkus-demo"), eq("variant=baseline"),
                eq("variant=single-step"), isNull(), isNull(), isNull(),
                eq(PauseGate.DISABLED), any(RoutingContext.class), eq(false)))
                .thenReturn(outcome(FactoryAction.REPAIR, false, "Candidate logs show NullPointerException"));

        ExperimentRequest request = new ExperimentRequest("quarkus-demo", null, null, SPEC_YAML, false);
        ExperimentResponse response = experimentService.evaluate(request);

        assertThat(response.decision()).isEqualTo("discard");
        assertThat(response.promoteCandidate()).isFalse();
        assertThat(response.winner()).isEqualTo("baseline");
        assertThat(response.healthGuardrailPassed()).isFalse();
        assertThat(response.reason()).contains("action=repair");

        verifyNeverDelegatesRemediation("quarkus-demo", "variant=baseline", "variant=single-step", 1);
    }

    @Test
    void systemOneGatherMoreEvidenceContinuesUntilFinalMeasurement() throws Exception {
        stubPrometheus("baseline", 1000, 420, 1000, 5,
                "single-step", 1000, 540, 1000, 5);
        when(analysisService.analyze(anyString(), eq("quarkus-demo"), eq("variant=baseline"),
                eq("variant=single-step"), isNull(), isNull(), isNull(),
                eq(PauseGate.DISABLED), any(RoutingContext.class), eq(false)))
                .thenReturn(outcome(FactoryAction.GATHER_MORE_EVIDENCE, true, "Thin traffic window"));

        ExperimentResponse intermediate = experimentService.evaluate(
                new ExperimentRequest("quarkus-demo", null, null, SPEC_YAML, false));
        assertThat(intermediate.decision()).isEqualTo("continue");
        assertThat(intermediate.promoteCandidate()).isFalse();
        assertThat(intermediate.winner()).isNull();
        assertThat(intermediate.healthGuardrailPassed()).isTrue();
        assertThat(intermediate.reason()).contains("gather_more_evidence");

        ExperimentResponse finalResp = experimentService.evaluate(
                new ExperimentRequest("quarkus-demo", null, null, SPEC_YAML, true));
        assertThat(finalResp.decision()).isEqualTo("discard");
        assertThat(finalResp.promoteCandidate()).isFalse();
        assertThat(finalResp.winner()).isEqualTo("baseline");
        assertThat(finalResp.healthGuardrailPassed()).isTrue();
        assertThat(finalResp.reason()).contains("experiment end");

        ArgumentCaptor<RoutingContext> ctxCaptor = ArgumentCaptor.forClass(RoutingContext.class);
        verify(analysisService, times(2)).analyze(anyString(), eq("quarkus-demo"), eq("variant=baseline"),
                eq("variant=single-step"), isNull(), isNull(), isNull(),
                eq(PauseGate.DISABLED), ctxCaptor.capture(), eq(false));
        assertThat(ctxCaptor.getAllValues())
                .extracting(RoutingContext::finalMeasurement)
                .containsExactly(false, true);
        assertThat(ctxCaptor.getAllValues())
                .extracting(RoutingContext::repairBudget)
                .containsOnly(1);
    }

    @Test
    void inconclusiveAtFinalMeasurementDiscardsCandidate() throws Exception {
        // +2.5pp lift is positive but below the 5pp minLift threshold.
        stubPrometheus("baseline", 1000, 420, 1000, 5,
                "single-step", 1000, 445, 1000, 5);
        when(analysisService.analyze(anyString(), eq("quarkus-demo"), eq("variant=baseline"),
                eq("variant=single-step"), isNull(), isNull(), isNull(),
                eq(PauseGate.DISABLED), any(RoutingContext.class), eq(false)))
                .thenReturn(outcome(FactoryAction.PROMOTE, true, "Healthy"));

        ExperimentResponse midRun = experimentService.evaluate(
                new ExperimentRequest("quarkus-demo", null, null, SPEC_YAML, false));
        assertThat(midRun.decision()).isEqualTo("continue");
        assertThat(midRun.winner()).isNull();
        assertThat(midRun.promoteCandidate()).isFalse();

        ExperimentResponse endRun = experimentService.evaluate(
                new ExperimentRequest("quarkus-demo", null, null, SPEC_YAML, true));
        assertThat(endRun.decision()).isEqualTo("discard");
        assertThat(endRun.promoteCandidate()).isFalse();
        assertThat(endRun.winner()).isEqualTo("baseline");
        assertThat(endRun.healthGuardrailPassed()).isTrue();
        assertThat(endRun.reason()).contains("below minLift");

        verifyNeverDelegatesRemediation("quarkus-demo", "variant=baseline", "variant=single-step", 2);
    }

    @Test
    void requestSelectorsOverrideSpecVariantsAndSignificantRegressionDiscardsEarly() throws Exception {
        stubPrometheus("control", 500, 220, 500, 2,
                "express-checkout", 500, 140, 500, 2);
        when(analysisService.analyze(anyString(), eq("quarkus-demo"), eq("app=demo,variant=control"),
                eq("app=demo,variant=express-checkout"), isNull(), isNull(), isNull(),
                eq(PauseGate.DISABLED), any(RoutingContext.class), eq(false)))
                .thenReturn(outcome(FactoryAction.PROMOTE, true, "HTTP healthy"));

        ExperimentRequest request = new ExperimentRequest(
                "quarkus-demo",
                "app=demo,variant=control",
                "app=demo,variant=express-checkout",
                SPEC_YAML,
                false);
        ExperimentResponse response = experimentService.evaluate(request);

        assertThat(response.decision()).isEqualTo("discard");
        assertThat(response.promoteCandidate()).isFalse();
        assertThat(response.winner()).isEqualTo("control");
        assertThat(response.healthGuardrailPassed()).isTrue();
        assertThat(response.lift()).isLessThan(-0.10);

        verifyNeverDelegatesRemediation("quarkus-demo", "app=demo,variant=control",
                "app=demo,variant=express-checkout", 1);
    }

    @Test
    void missingHttpTelemetryFailsClosedAndNeverPromotes() throws Exception {
        stubPrometheus("baseline", 400, 160, 0, 0,
                "single-step", 400, 224, 0, 0);
        when(analysisService.analyze(anyString(), eq("quarkus-demo"), eq("variant=baseline"),
                eq("variant=single-step"), isNull(), isNull(), isNull(),
                eq(PauseGate.DISABLED), any(RoutingContext.class), eq(false)))
                .thenReturn(outcome(FactoryAction.PROMOTE, true, "Healthy"));

        ExperimentResponse midRun = experimentService.evaluate(
                new ExperimentRequest("quarkus-demo", null, null, SPEC_YAML, false));
        assertThat(midRun.decision()).isEqualTo("continue");
        assertThat(midRun.promoteCandidate()).isFalse();
        assertThat(midRun.healthGuardrailPassed()).isFalse();

        ExperimentResponse endRun = experimentService.evaluate(
                new ExperimentRequest("quarkus-demo", null, null, SPEC_YAML, true));
        assertThat(endRun.decision()).isEqualTo("discard");
        assertThat(endRun.promoteCandidate()).isFalse();
        assertThat(endRun.winner()).isEqualTo("baseline");
        assertThat(endRun.healthGuardrailPassed()).isFalse();
        assertThat(endRun.reason()).contains("HTTP 5xx telemetry unavailable");
    }

    @Test
    void stopActionWithNullResolvedCategoryDiscardsCandidate() throws Exception {
        stubPrometheus("baseline", 400, 160, 500, 1,
                "single-step", 400, 224, 500, 1);
        AnalysisResult result = new AnalysisResult(false, 85, "Analysis halted", "Operational error",
                "Discard", "Operational stop", IssueCategory.OPERATIONAL, List.of());
        when(analysisService.analyze(anyString(), eq("quarkus-demo"), eq("variant=baseline"),
                eq("variant=single-step"), isNull(), isNull(), isNull(),
                eq(PauseGate.DISABLED), any(RoutingContext.class), eq(false)))
                .thenReturn(new AnalysisOutcome(result, null, FactoryAction.STOP, false, "", null));

        ExperimentResponse response = experimentService.evaluate(
                new ExperimentRequest("quarkus-demo", null, null, SPEC_YAML, false));

        assertThat(response.decision()).isEqualTo("discard");
        assertThat(response.promoteCandidate()).isFalse();
        assertThat(response.healthGuardrailPassed()).isFalse();
        assertThat(response.winner()).isEqualTo("baseline");
    }

    private void stubPrometheus(String baselineVariant, double bAttempts, double bCompleted,
                                double bHttpTotal, double bHttp5xx,
                                String candidateVariant, double cAttempts, double cCompleted,
                                double cHttpTotal, double cHttp5xx) {
        when(prometheusClient.query(argThat(q -> q != null && q.contains("signup_attempts_total"))))
                .thenReturn(Optional.of(List.of(
                        new PrometheusSample(Map.of("variant", baselineVariant), bAttempts),
                        new PrometheusSample(Map.of("variant", candidateVariant), cAttempts))));
        when(prometheusClient.query(argThat(q -> q != null && q.contains("signup_completed_total"))))
                .thenReturn(Optional.of(List.of(
                        new PrometheusSample(Map.of("variant", baselineVariant), bCompleted),
                        new PrometheusSample(Map.of("variant", candidateVariant), cCompleted))));
        when(prometheusClient.query(argThat(q -> q != null
                && q.contains("http_server_requests_seconds_count") && !q.contains("status=~\"5..\""))))
                .thenReturn(Optional.of(List.of(
                        new PrometheusSample(Map.of("variant", baselineVariant), bHttpTotal),
                        new PrometheusSample(Map.of("variant", candidateVariant), cHttpTotal))));
        when(prometheusClient.query(argThat(q -> q != null
                && q.contains("http_server_requests_seconds_count") && q.contains("status=~\"5..\""))))
                .thenReturn(Optional.of(List.of(
                        new PrometheusSample(Map.of("variant", baselineVariant), bHttp5xx),
                        new PrometheusSample(Map.of("variant", candidateVariant), cHttp5xx))));
    }

    private void verifyNeverDelegatesRemediation(String namespace, String baselineSelector,
                                                 String candidateSelector, int expectedCalls) throws Exception {
        verify(analysisService, times(expectedCalls)).analyze(
                anyString(),
                eq(namespace),
                eq(baselineSelector),
                eq(candidateSelector),
                isNull(),
                isNull(),
                isNull(),
                eq(PauseGate.DISABLED),
                argThat(ctx -> ctx != null && ctx.repairBudget() == 1),
                eq(false));
    }

    private static AnalysisOutcome outcome(FactoryAction action, boolean promote, String summary) {
        AnalysisResult result = new AnalysisResult(
                promote, 90, summary, promote ? "No issues" : summary, "",
                summary, promote ? IssueCategory.NO_ISSUES : IssueCategory.CODE_BUG, List.of());
        return new AnalysisOutcome(result, null, action, false, "");
    }
}
