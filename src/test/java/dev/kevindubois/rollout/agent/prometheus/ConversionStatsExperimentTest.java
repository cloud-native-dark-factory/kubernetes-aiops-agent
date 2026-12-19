package dev.kevindubois.rollout.agent.prometheus;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class ConversionStatsExperimentTest {

    @Test
    void promotesCandidateOnStatisticallySignificantLiftMeetingMinLift() {
        var baseline = ConversionStats.CohortStats.of("baseline", 1000, 420);
        var candidate = ConversionStats.CohortStats.of("single-step", 1000, 520);

        var eval = ConversionStats.evaluateExperiment(baseline, candidate, 0.05, 200);

        assertThat(eval.lift()).isCloseTo(0.10, within(0.0001));
        assertThat(eval.zScore()).isGreaterThan(ConversionStats.Z_95);
        assertThat(eval.sufficientSamples()).isTrue();
        assertThat(eval.significantLift()).isTrue();
        assertThat(eval.significantRegression()).isFalse();
        assertThat(eval.outcome()).isEqualTo(ConversionStats.ExperimentOutcome.PROMOTE_CANDIDATE);
        assertThat(eval.formatExperimentLine())
                .startsWith("EXPERIMENT METRICS: baseline=42.0%, candidate=52.0%, lift=+10.0pp, z=")
                .contains("minLift=5.0pp, minSamples=200, outcome=PROMOTE_CANDIDATE");
    }

    @Test
    void exactMinLiftBoundaryPromotesWithoutFloatingPointDrift() {
        // 0.45 - 0.40 is 0.04999999999999999 in IEEE-754 double, but mathematically equals 0.05.
        var baseline = ConversionStats.CohortStats.of("baseline", 1000, 400);
        var candidate = ConversionStats.CohortStats.of("single-step", 1000, 450);

        var eval = ConversionStats.evaluateExperiment(baseline, candidate, 0.05, 200);

        assertThat(eval.zScore()).isGreaterThan(ConversionStats.Z_95);
        assertThat(eval.significantLift()).isTrue();
        assertThat(eval.outcome()).isEqualTo(ConversionStats.ExperimentOutcome.PROMOTE_CANDIDATE);
    }

    @Test
    void positiveLiftBelowMinLiftRemainsInconclusive() {
        var baseline = ConversionStats.CohortStats.of("baseline", 1000, 420);
        var candidate = ConversionStats.CohortStats.of("single-step", 1000, 450);

        var eval = ConversionStats.evaluateExperiment(baseline, candidate, 0.05, 200);

        assertThat(eval.lift()).isCloseTo(0.03, within(0.0001));
        assertThat(eval.sufficientSamples()).isTrue();
        assertThat(eval.significantLift()).isFalse();
        assertThat(eval.significantRegression()).isFalse();
        assertThat(eval.outcome()).isEqualTo(ConversionStats.ExperimentOutcome.INCONCLUSIVE);
        assertThat(eval.formatExperimentLine()).contains("lift=+3.0pp").contains("outcome=INCONCLUSIVE");
    }

    @Test
    void insufficientSamplesRemainsInconclusiveEvenWithLargeLift() {
        var baseline = ConversionStats.CohortStats.of("baseline", 80, 32);
        var candidate = ConversionStats.CohortStats.of("single-step", 80, 56);

        var eval = ConversionStats.evaluateExperiment(baseline, candidate, 0.05, 200);

        assertThat(eval.lift()).isCloseTo(0.30, within(0.0001));
        assertThat(eval.sufficientSamples()).isFalse();
        assertThat(eval.significantLift()).isFalse();
        assertThat(eval.significantRegression()).isFalse();
        assertThat(eval.outcome()).isEqualTo(ConversionStats.ExperimentOutcome.INCONCLUSIVE);
    }

    @Test
    void losingVariantWithSignificantRegressionDiscardsCandidate() {
        var baseline = ConversionStats.CohortStats.of("baseline", 1000, 420);
        var candidate = ConversionStats.CohortStats.of("single-step", 1000, 300);

        var eval = ConversionStats.evaluateExperiment(baseline, candidate, 0.05, 200);

        assertThat(eval.lift()).isCloseTo(-0.12, within(0.0001));
        assertThat(eval.zScore()).isLessThan(-ConversionStats.Z_95);
        assertThat(eval.sufficientSamples()).isTrue();
        assertThat(eval.significantLift()).isFalse();
        assertThat(eval.significantRegression()).isTrue();
        assertThat(eval.outcome()).isEqualTo(ConversionStats.ExperimentOutcome.DISCARD_CANDIDATE);
        assertThat(eval.formatExperimentLine())
                .contains("baseline=42.0%, candidate=30.0%, lift=-12.0pp")
                .contains("outcome=DISCARD_CANDIDATE");
    }
}
