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
import io.quarkus.logging.Log;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Orchestrates CI-agnostic preview verification for {@code POST /verify}:
 * parses {@code dark-factory-spec.yaml}, runs a bounded
 * {@link FactoryAction#GATHER_MORE_EVIDENCE} re-poll loop over
 * {@link AnalysisService} (marking the final poll with
 * {@code finalMeasurement = true} so thin evidence never promotes unverified),
 * sanitizes holdout fixture literals with {@link HoldoutSanitizer}, and
 * triggers {@link RemediationAgent} at most once on the final verdict.
 */
@ApplicationScoped
public class VerifyService {

    /** Sleeper strategy between verification polls; replaceable in unit tests. */
    @FunctionalInterface
    interface PollSleeper {
        void sleep(Duration duration) throws InterruptedException;

        PollSleeper SYSTEM = duration -> {
            if (duration != null && !duration.isNegative() && !duration.isZero()) {
                Thread.sleep(duration);
            }
        };
    }

    private final AnalysisService analysisService;
    private final FactoryDecisionPolicy decisionPolicy;
    private static final int MAX_HOLDOUT_SUMMARY_CHARS = 4000;
    private static final int MAX_DIAGNOSTIC_CONTEXT_CHARS = 4000;
    private static final Pattern SAFE_GIT_BRANCH = Pattern.compile("^[A-Za-z0-9._/-]{1,128}$");

    private final RemediationAgent remediationAgent;
    private final PollSleeper sleeper;

    @Inject
    public VerifyService(AnalysisService analysisService,
                         FactoryDecisionPolicy decisionPolicy,
                         RemediationAgent remediationAgent) {
        this(analysisService, decisionPolicy, remediationAgent, PollSleeper.SYSTEM);
    }

    VerifyService(AnalysisService analysisService,
                  FactoryDecisionPolicy decisionPolicy,
                  RemediationAgent remediationAgent,
                  PollSleeper sleeper) {
        this.analysisService = Objects.requireNonNull(analysisService, "analysisService");
        this.decisionPolicy = Objects.requireNonNull(decisionPolicy, "decisionPolicy");
        this.remediationAgent = Objects.requireNonNull(remediationAgent, "remediationAgent");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    /**
     * Runs bounded preview verification against the target namespace and returns
     * a sanitized {@link VerifyResponse}.
     *
     * @throws IllegalArgumentException if {@code request} is null, {@code namespace}
     *                                  is blank, or {@code specYaml} is invalid
     */
    public VerifyResponse verify(VerifyRequest request) throws Exception {
        if (request == null) {
            throw new IllegalArgumentException("Verification request body is required");
        }
        if (request.namespace() == null || request.namespace().isBlank()) {
            throw new IllegalArgumentException("namespace is required");
        }

        DarkFactorySpec spec = SpecParser.parseOrDefault(request.specYaml());
        String namespace = request.namespace().trim();
        String baselineSelector = request.resolvedBaselineSelector();
        String candidateSelector = request.resolvedCandidateSelector();
        String baseBranch = validateBranch(request.resolvedBaseBranch());
        if (request.holdoutSummary() != null && request.holdoutSummary().length() > MAX_HOLDOUT_SUMMARY_CHARS) {
            throw new IllegalArgumentException(
                    "holdoutSummary exceeds maximum length of " + MAX_HOLDOUT_SUMMARY_CHARS + " characters");
        }
        int maxPolls = request.resolvedMaxPolls();
        int pollIntervalSeconds = request.resolvedPollIntervalSeconds();
        int attempt = request.attempt();
        int repairBudget = request.repairBudget() != null
                ? Math.max(0, request.repairBudget())
                : decisionPolicy.defaultRepairBudget();
        List<String> redactedLiterals = request.redactedLiterals();

        String prompt = buildPrompt(spec, request.holdoutSummary());

        AnalysisOutcome finalOutcome = null;
        int pollsUsed = 0;

        for (int poll = 1; poll <= maxPolls; poll++) {
            boolean finalMeasurement = (poll == maxPolls);
            RoutingContext routingContext = new RoutingContext(attempt, repairBudget, finalMeasurement);

            Log.infof("Verify poll %d/%d for namespace=%s (baseline=%s, candidate=%s, finalMeasurement=%s)",
                    poll, maxPolls, namespace, baselineSelector, candidateSelector, finalMeasurement);

            // delegateRemediation=false so intermediate polls never trigger remediation
            // and final remediation only fires after HoldoutSanitizer cleans all fields.
            finalOutcome = analysisService.analyze(
                    prompt,
                    namespace,
                    baselineSelector,
                    candidateSelector,
                    null,
                    null,
                    baseBranch,
                    PauseGate.DISABLED,
                    routingContext,
                    false);
            pollsUsed = poll;

            FactoryAction action = resolveAction(finalOutcome);
            if (action == FactoryAction.GATHER_MORE_EVIDENCE && poll < maxPolls) {
                Log.infof("Verify poll %d/%d returned gather_more_evidence; waiting %ds before retry",
                        poll, maxPolls, pollIntervalSeconds);
                try {
                    sleeper.sleep(Duration.ofSeconds(pollIntervalSeconds));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    Log.warnf("Verify poll loop interrupted after poll %d/%d", poll, maxPolls);
                    break;
                }
            } else {
                break;
            }
        }

        FactoryAction finalAction = resolveAction(finalOutcome);
        AnalysisResult sanitizedResult = HoldoutSanitizer.sanitize(finalOutcome.result(), redactedLiterals);
        // Never allow promotion unless the final routed action is explicitly PROMOTE.
        boolean promote = finalAction == FactoryAction.PROMOTE && sanitizedResult.promote();

        boolean remediationTriggered = false;
        if (shouldTriggerRemediation(request, finalOutcome, finalAction, attempt, repairBudget)) {
            IssueCategory resolvedCategory = finalOutcome.resolvedCategory() != null
                    ? finalOutcome.resolvedCategory()
                    : (finalAction == FactoryAction.STOP && finalOutcome.operationalFailure()
                    ? IssueCategory.OPERATIONAL
                    : (finalAction == FactoryAction.REPAIR ? IssueCategory.CODE_BUG : sanitizedResult.issueCategory()));
            AnalysisResult remediationResult = withPromoteFalseAndCategory(sanitizedResult, resolvedCategory);
            String diagnosticContext = buildSanitizedRemediationContext(
                    prompt, finalOutcome.diagnosticData(), redactedLiterals);
            Function<String, String> sanitizer = text -> HoldoutSanitizer.sanitize(text, redactedLiterals);
            remediationTriggered = remediationAgent.remediate(
                    remediationResult,
                    request.repoUrl().trim(),
                    baseBranch,
                    diagnosticContext,
                    sanitizer);
        }

        Log.infof("Verify completed for namespace=%s: action=%s, promote=%s, pollsUsed=%d, remediationTriggered=%s",
                namespace, finalAction.wireName(), promote, pollsUsed, remediationTriggered);

        return new VerifyResponse(
                finalAction.wireName(),
                promote,
                sanitizedResult.confidence(),
                nonNull(sanitizedResult.analysis()),
                nonNull(sanitizedResult.rootCause()),
                nonNull(sanitizedResult.remediation()),
                nonNull(sanitizedResult.summary()),
                pollsUsed,
                attempt,
                repairBudget,
                remediationTriggered,
                null);
    }

    private static boolean shouldTriggerRemediation(VerifyRequest request, AnalysisOutcome outcome,
                                                    FactoryAction finalAction, int attempt, int repairBudget) {
        if (!request.triggerRemediation()) {
            return false;
        }
        if (request.repoUrl() == null || request.repoUrl().isBlank()) {
            return false;
        }
        return switch (finalAction) {
            case REPAIR -> attempt < repairBudget;
            case STOP -> outcome.resolvedCategory() == IssueCategory.OPERATIONAL || outcome.operationalFailure();
            case PROMOTE, GATHER_MORE_EVIDENCE -> false;
        };
    }

    private static String validateBranch(String branch) {
        if (branch == null || branch.isBlank()) {
            return "main";
        }
        String trimmed = branch.trim();
        if (!SAFE_GIT_BRANCH.matcher(trimmed).matches()
                || trimmed.startsWith("-")
                || trimmed.startsWith("/")
                || trimmed.endsWith("/")
                || trimmed.contains("..")
                || trimmed.contains("//")
                || trimmed.endsWith(".lock")) {
            throw new IllegalArgumentException("Invalid prBranch name");
        }
        return trimmed;
    }

    private static FactoryAction resolveAction(AnalysisOutcome outcome) {
        if (outcome.action() != null) {
            return outcome.action();
        }
        return outcome.result().promote() ? FactoryAction.PROMOTE : FactoryAction.REPAIR;
    }

    private static String buildPrompt(DarkFactorySpec spec, String holdoutSummary) {
        StringBuilder sb = new StringBuilder();
        sb.append("Verify the candidate preview deployment against the baseline deployment and the declared Dark Factory spec.\n\n");
        sb.append(spec.toPromptSummary());
        if (holdoutSummary != null && !holdoutSummary.isBlank()) {
            String cleanSummary = holdoutSummary.replaceAll("[\\r\\n\\p{Cntrl}]+", " ").trim();
            sb.append("\n\nHOLDOUT INVARIANT SUMMARY:\n").append(cleanSummary);
        }
        return sb.toString();
    }

    private static String buildSanitizedRemediationContext(String prompt, String diagnosticData,
                                                           List<String> redactedLiterals) {
        StringBuilder sb = new StringBuilder();
        if (prompt != null && !prompt.isBlank()) {
            sb.append(prompt);
        }
        if (diagnosticData != null && !diagnosticData.isBlank()) {
            if (!sb.isEmpty()) {
                sb.append("\n\n");
            }
            int remaining = Math.max(0, MAX_DIAGNOSTIC_CONTEXT_CHARS - sb.length());
            sb.append(diagnosticData.length() > remaining
                    ? diagnosticData.substring(0, remaining)
                    : diagnosticData);
        }
        return HoldoutSanitizer.sanitize(sb.toString(), redactedLiterals);
    }

    private static AnalysisResult withPromoteFalseAndCategory(AnalysisResult result, IssueCategory category) {
        return new AnalysisResult(
                false,
                result.confidence(),
                result.analysis(),
                result.rootCause(),
                result.remediation(),
                result.summary(),
                category != null ? category : result.issueCategory(),
                result.suspectClasses(),
                result.metricComparisons());
    }

    private static String nonNull(String value) {
        return value != null ? value.trim() : "";
    }
}
