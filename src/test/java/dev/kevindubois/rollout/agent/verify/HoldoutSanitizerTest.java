package dev.kevindubois.rollout.agent.verify;

import dev.kevindubois.rollout.agent.analysis.AnalysisResult;
import dev.kevindubois.rollout.agent.analysis.IssueCategory;
import dev.kevindubois.rollout.agent.remediation.a2a.RemediationRequest;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class HoldoutSanitizerTest {

    @Test
    void stripsRedactedLiteralsCaseInsensitivelyAndLongestFirst() {
        String raw = """
                Invariant signup_completion failed for ALICE.SECRET@EXAMPLE.COM and alice.secret@example.com.
                Payload {"coupon":"VIP-HOLDOUT-2026","email":"alice.secret"} returned HTTP 200 with 0 completions.
                """;

        String sanitized = HoldoutSanitizer.sanitize(raw,
                List.of("alice.secret", "alice.secret@example.com", "VIP-HOLDOUT-2026"));

        assertThat(sanitized)
                .doesNotContainIgnoringCase("alice.secret")
                .doesNotContainIgnoringCase("example.com")
                .doesNotContain("VIP-HOLDOUT-2026")
                .contains("Invariant signup_completion failed")
                .contains(HoldoutSanitizer.REDACTED);
    }

    @Test
    void stripsInlineAndPairedHoldoutFixtureBlocksAndHoldoutEmails() {
        String raw = """
                invariant signup_conversion_rate >= 0.30 failed: canary=0.0% (0/40) vs stable=42.0% (504/1200), z=-5.60
                [HOLDOUT_FIXTURE: email=qa-77@corp.internal, token=xyz-991]
                [HOLDOUT_FIXTURE]
                {"user":"secret-user","plan":"enterprise-trial"}
                [/HOLDOUT_FIXTURE]
                Log line: signup rejected for holdout-user-42@acme.test and user@holdout.internal
                """;

        String sanitized = HoldoutSanitizer.sanitize(raw, List.of());

        assertThat(sanitized)
                .doesNotContain("qa-77@corp.internal")
                .doesNotContain("xyz-991")
                .doesNotContain("secret-user")
                .doesNotContain("enterprise-trial")
                .doesNotContain("holdout-user-42@acme.test")
                .doesNotContain("user@holdout.internal")
                .contains("invariant signup_conversion_rate >= 0.30 failed")
                .contains("canary=0.0% (0/40) vs stable=42.0% (504/1200), z=-5.60")
                .contains(HoldoutSanitizer.REDACTED);
    }

    @Test
    void preservesStackTracesInvariantNamesAndMetricDeltas() {
        String raw = """
                Violated spec invariant: signup_completion (SLO signup_conversion_rate >= 0.30)
                BUSINESS METRICS: stable signupConversionRate=42.0% (504/1200), canary signupConversionRate=0.0% (0/40), z=-5.32
                ERROR java.lang.NullPointerException: Cannot invoke "String.trim()" because "email" is null
                    at dev.kevindubois.demo.SignupService.complete(SignupService.java:64)
                    at dev.kevindubois.demo.SignupResource.submit(SignupResource.java:29)
                Request body contained secret-fixture-payload-99
                """;

        String sanitized = HoldoutSanitizer.sanitize(raw, List.of("secret-fixture-payload-99"));

        assertThat(sanitized)
                .contains("Violated spec invariant: signup_completion (SLO signup_conversion_rate >= 0.30)")
                .contains("canary signupConversionRate=0.0% (0/40), z=-5.32")
                .contains("java.lang.NullPointerException")
                .contains("at dev.kevindubois.demo.SignupService.complete(SignupService.java:64)")
                .contains("at dev.kevindubois.demo.SignupResource.submit(SignupResource.java:29)")
                .doesNotContain("secret-fixture-payload-99");
    }

    @Test
    void sanitizesAnalysisResultAndRemediationRequestFields() {
        AnalysisResult result = new AnalysisResult(
                false,
                94,
                "Invariant signup_completion failed for hidden@secret.test [HOLDOUT_FIXTURE: id=9]",
                "SignupService dropped hidden@secret.test without error",
                "Fix SignupService.complete() instead of matching hidden@secret.test",
                "Signup failed for hidden@secret.test",
                IssueCategory.CODE_BUG,
                List.of("SignupService"));

        AnalysisResult cleanedResult = HoldoutSanitizer.sanitize(result, List.of("hidden@secret.test"));
        assertThat(cleanedResult.analysis()).doesNotContain("hidden@secret.test").doesNotContain("id=9");
        assertThat(cleanedResult.rootCause()).doesNotContain("hidden@secret.test").contains("SignupService");
        assertThat(cleanedResult.remediation()).doesNotContain("hidden@secret.test").contains("SignupService.complete()");
        assertThat(cleanedResult.summary()).doesNotContain("hidden@secret.test");
        assertThat(cleanedResult.suspectClasses()).containsExactly("SignupService");

        RemediationRequest req = new RemediationRequest(
                "https://github.com/org/app",
                "fix/pr-42",
                "CODE_BUG",
                "Fix for hidden@secret.test",
                "NPE on hidden@secret.test",
                "Stack trace for hidden@secret.test",
                "Logs: hidden@secret.test [HOLDOUT_FIXTURE: secret=1]");

        RemediationRequest cleanedReq = HoldoutSanitizer.sanitize(req, List.of("hidden@secret.test"));
        assertThat(cleanedReq.title()).doesNotContain("hidden@secret.test");
        assertThat(cleanedReq.rootCause()).doesNotContain("hidden@secret.test");
        assertThat(cleanedReq.analysis()).doesNotContain("hidden@secret.test");
        assertThat(cleanedReq.diagnosticContext()).doesNotContain("hidden@secret.test").doesNotContain("secret=1");
        assertThat(cleanedReq.baseBranch()).isEqualTo("fix/pr-42");
    }

    @Test
    void handlesNonColonFixturesTldLessEmailsShortLiteralsAndMetricComparisons() {
        String raw = "Failed [HOLDOUT_FIXTURE token=xyz] for alice@holdout near at dev.kevindubois.SecretService.run() with code sec";
        String sanitized = HoldoutSanitizer.sanitize(raw, List.of("sec"));

        assertThat(sanitized)
                .doesNotContain("token=xyz")
                .doesNotContain("alice@holdout")
                .contains("dev.kevindubois.SecretService.run()")
                .endsWith("with code " + HoldoutSanitizer.REDACTED);

        AnalysisResult withMetrics = new AnalysisResult(
                false, 90, "analysis", "root", "rem", "sum", IssueCategory.CODE_BUG,
                List.of("SignupService"),
                List.of(new AnalysisResult.MetricComparison("signup", "0/40 for secret-token-9", "42%", "fail")));
        AnalysisResult cleaned = HoldoutSanitizer.sanitize(withMetrics, List.of("secret-token-9"));
        assertThat(cleaned.metricComparisons().get(0).canary())
                .doesNotContain("secret-token-9")
                .contains("0/40");
    }
}
