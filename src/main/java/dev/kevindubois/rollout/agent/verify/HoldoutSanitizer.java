package dev.kevindubois.rollout.agent.verify;

import dev.kevindubois.rollout.agent.analysis.AnalysisResult;
import dev.kevindubois.rollout.agent.remediation.a2a.RemediationRequest;

import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Strips sealed holdout fixture literals and annotated fixture blocks from
 * analysis and diagnostic text before anything is returned to CI or delegated
 * to {@code sandbox-coding-agent}. Violated spec invariant names, Java stack
 * traces, and Prometheus metric deltas are preserved so the coding agent can
 * fix the underlying defect without overfitting to holdout inputs.
 */
public final class HoldoutSanitizer {

    /** Replacement marker substituted for stripped holdout values. */
    public static final String REDACTED = "[REDACTED_HOLDOUT]";

    /** Maximum caller-supplied literals processed per call. */
    public static final int MAX_REDACTED_LITERALS = 100;

    private static final String REDACTED_REPLACEMENT = Matcher.quoteReplacement(REDACTED);

    /** Matches paired {@code [HOLDOUT_FIXTURE]...[/HOLDOUT_FIXTURE]} blocks. */
    private static final Pattern PAIRED_FIXTURE_BLOCK = Pattern.compile(
            "\\[HOLDOUT_FIXTURE\\b[^\\]]*].*?\\[/HOLDOUT_FIXTURE]",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /** Matches inline {@code [HOLDOUT_FIXTURE: ...]} and {@code [HOLDOUT_FIXTURE key=val]} markers. */
    private static final Pattern INLINE_FIXTURE_BLOCK = Pattern.compile(
            "\\[HOLDOUT_FIXTURE(?:\\s*[:=][^\\]]*|\\s+[^\\]]*)?]",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /** Matches email literals explicitly belonging to holdout/fixture/sealed data (with or without dot-TLD). */
    private static final Pattern HOLDOUT_EMAIL = Pattern.compile(
            "(?i)\\b(?:[a-z0-9._%+-]*(?:holdout|fixture|sealed)[a-z0-9._%+-]*@[a-z0-9.-]+"
                    + "|[a-z0-9._%+-]+@[a-z0-9.-]*(?:holdout|fixture|sealed)[a-z0-9.-]*)\\b");

    private static final Pattern SHORT_ALNUM = Pattern.compile("^[A-Za-z0-9]{1,5}$");

    private HoldoutSanitizer() {
    }

    /**
     * Strips {@code [HOLDOUT_FIXTURE ...]} blocks, holdout-tagged email
     * addresses, and up to {@link #MAX_REDACTED_LITERALS} caller-supplied
     * {@code redactedLiterals} (case-insensitive, longest match first) from
     * {@code text}. Short plain alphanumeric literals (&lt; 6 chars) use word
     * boundaries so they do not corrupt Java class names or package paths in
     * stack traces.
     */
    public static String sanitize(String text, List<String> redactedLiterals) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = PAIRED_FIXTURE_BLOCK.matcher(text).replaceAll(REDACTED_REPLACEMENT);
        result = INLINE_FIXTURE_BLOCK.matcher(result).replaceAll(REDACTED_REPLACEMENT);
        result = HOLDOUT_EMAIL.matcher(result).replaceAll(REDACTED_REPLACEMENT);

        if (redactedLiterals == null || redactedLiterals.isEmpty()) {
            return result;
        }

        List<String> ordered = redactedLiterals.stream()
                .filter(s -> s != null && !s.isBlank())
                .map(String::trim)
                .distinct()
                .limit(MAX_REDACTED_LITERALS)
                .sorted(Comparator.comparingInt(String::length).reversed())
                .toList();

        for (String literal : ordered) {
            String expr = SHORT_ALNUM.matcher(literal).matches()
                    ? "\\b" + Pattern.quote(literal) + "\\b"
                    : Pattern.quote(literal);
            Pattern literalPattern = Pattern.compile(expr, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            result = literalPattern.matcher(result).replaceAll(REDACTED_REPLACEMENT);
        }
        return result;
    }

    /**
     * Returns a copy of {@code result} with all text fields, {@code suspectClasses},
     * and {@code metricComparisons} sanitized.
     */
    public static AnalysisResult sanitize(AnalysisResult result, List<String> redactedLiterals) {
        if (result == null) {
            return null;
        }
        List<String> cleanSuspects = result.suspectClasses() == null ? List.of()
                : result.suspectClasses().stream()
                .map(s -> sanitize(s, redactedLiterals))
                .toList();
        List<AnalysisResult.MetricComparison> cleanMetrics = result.metricComparisons() == null ? List.of()
                : result.metricComparisons().stream()
                .map(m -> new AnalysisResult.MetricComparison(
                        sanitize(m.name(), redactedLiterals),
                        sanitize(m.canary(), redactedLiterals),
                        sanitize(m.stable(), redactedLiterals),
                        m.verdict()))
                .toList();
        return new AnalysisResult(
                result.promote(),
                result.confidence(),
                sanitize(result.analysis(), redactedLiterals),
                sanitize(result.rootCause(), redactedLiterals),
                sanitize(result.remediation(), redactedLiterals),
                sanitize(result.summary(), redactedLiterals),
                result.issueCategory(),
                cleanSuspects,
                cleanMetrics);
    }

    /**
     * Returns a copy of {@code request} with {@code title}, {@code rootCause},
     * {@code analysis}, and {@code diagnosticContext} sanitized.
     */
    public static RemediationRequest sanitize(RemediationRequest request, List<String> redactedLiterals) {
        if (request == null) {
            return null;
        }
        return new RemediationRequest(
                request.repoUrl(),
                request.baseBranch(),
                request.issueCategory(),
                sanitize(request.title(), redactedLiterals),
                sanitize(request.rootCause(), redactedLiterals),
                sanitize(request.analysis(), redactedLiterals),
                sanitize(request.diagnosticContext(), redactedLiterals));
    }
}
