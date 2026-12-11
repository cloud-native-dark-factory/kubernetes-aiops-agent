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

    private static final String REDACTED_REPLACEMENT = Matcher.quoteReplacement(REDACTED);

    /** Matches paired {@code [HOLDOUT_FIXTURE]...[/HOLDOUT_FIXTURE]} blocks. */
    private static final Pattern PAIRED_FIXTURE_BLOCK = Pattern.compile(
            "\\[HOLDOUT_FIXTURE\\b[^\\]]*].*?\\[/HOLDOUT_FIXTURE]",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /** Matches inline {@code [HOLDOUT_FIXTURE: ...]} markers. */
    private static final Pattern INLINE_FIXTURE_BLOCK = Pattern.compile(
            "\\[HOLDOUT_FIXTURE\\s*:[^\\]]*]",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /** Matches email literals explicitly belonging to holdout/fixture/sealed data. */
    private static final Pattern HOLDOUT_EMAIL = Pattern.compile(
            "(?i)\\b(?:[a-z0-9._%+-]*(?:holdout|fixture|sealed)[a-z0-9._%+-]*@[a-z0-9.-]+\\.[a-z]{2,}"
                    + "|[a-z0-9._%+-]+@[a-z0-9.-]*(?:holdout|fixture|sealed)[a-z0-9.-]*\\.[a-z]{2,})\\b");

    private HoldoutSanitizer() {
    }

    /**
     * Strips {@code [HOLDOUT_FIXTURE: ...]} blocks, holdout-tagged email
     * addresses, and all caller-supplied {@code redactedLiterals} (case-insensitive,
     * longest match first) from {@code text}.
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
                .distinct()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .toList();

        for (String literal : ordered) {
            Pattern literalPattern = Pattern.compile(
                    Pattern.quote(literal), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            result = literalPattern.matcher(result).replaceAll(REDACTED_REPLACEMENT);
        }
        return result;
    }

    /**
     * Returns a copy of {@code result} with {@code analysis}, {@code rootCause},
     * {@code remediation}, and {@code summary} sanitized.
     */
    public static AnalysisResult sanitize(AnalysisResult result, List<String> redactedLiterals) {
        if (result == null) {
            return null;
        }
        return new AnalysisResult(
                result.promote(),
                result.confidence(),
                sanitize(result.analysis(), redactedLiterals),
                sanitize(result.rootCause(), redactedLiterals),
                sanitize(result.remediation(), redactedLiterals),
                sanitize(result.summary(), redactedLiterals),
                result.issueCategory(),
                result.suspectClasses(),
                result.metricComparisons());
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
