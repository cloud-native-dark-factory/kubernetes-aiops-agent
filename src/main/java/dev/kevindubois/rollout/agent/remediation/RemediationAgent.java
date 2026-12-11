package dev.kevindubois.rollout.agent.remediation;

import dev.kevindubois.rollout.agent.analysis.AnalysisResult;
import dev.kevindubois.rollout.agent.analysis.IssueCategory;
import dev.kevindubois.rollout.agent.remediation.a2a.RemediationRequest;
import dev.kevindubois.rollout.agent.utils.TextUtils;
import io.quarkus.logging.Log;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.function.Function;

/**
 * Triggers remediation after a rollback decision. When the final analysis
 * rolled back a code bug and a repository is configured, composes the
 * {@link RemediationRequest} and hands it to {@link RemediationDelegator},
 * which calls the remote remediation agent over A2A on a background thread —
 * the analysis decision returns to Argo Rollouts immediately while the
 * sandboxed fix runs.
 *
 * <p>Called by {@code AnalysisService} after the decision event is published,
 * so the remediation event appears after the analysis narrative in the
 * activity feed and uses the final (post-escalation) result. Healthy rollouts
 * and analyses without a repository are skipped.
 */
@ApplicationScoped
public class RemediationAgent {

    private static final int MAX_CONTEXT_LENGTH = 4000;

    @Inject
    RemediationDelegator remediationDelegator;

    public void remediate(AnalysisResult analysisResult, String repoUrl, String baseBranch, String message) {
        remediate(analysisResult, analysisResult != null ? analysisResult.issueCategory() : null,
                repoUrl, baseBranch, message, Function.identity());
    }

    /**
     * Delegates remediation using the policy-resolved {@link IssueCategory} so a
     * System One operational or ambiguous-category verdict always opens a GitHub
     * issue even if the chat model mislabelled {@code analysisResult.issueCategory()}.
     */
    public void remediate(AnalysisResult analysisResult, IssueCategory resolvedCategory,
                          String repoUrl, String baseBranch, String message) {
        remediate(analysisResult, resolvedCategory, repoUrl, baseBranch, message, Function.identity());
    }

    /**
     * Composes a {@link RemediationRequest} after passing all text fields through
     * {@code sanitizer} (for example {@code HoldoutSanitizer}) and delegates it
     * over A2A in the background.
     *
     * @return {@code true} if remediation was delegated, {@code false} if skipped
     */
    public boolean remediate(AnalysisResult analysisResult, String repoUrl, String baseBranch,
                             String message, Function<String, String> sanitizer) {
        return remediate(analysisResult, analysisResult != null ? analysisResult.issueCategory() : null,
                repoUrl, baseBranch, message, sanitizer);
    }

    /**
     * Composes a {@link RemediationRequest} using the policy-resolved
     * {@link IssueCategory} and {@code sanitizer}, delegating over A2A in the
     * background.
     *
     * @return {@code true} if remediation was delegated, {@code false} if skipped
     */
    public boolean remediate(AnalysisResult analysisResult, IssueCategory resolvedCategory,
                             String repoUrl, String baseBranch, String message,
                             Function<String, String> sanitizer) {
        if (analysisResult == null || analysisResult.promote() || repoUrl == null || repoUrl.isBlank()) {
            Log.debug("Skipping remediation - promote=true or no repoUrl configured");
            return false;
        }
        Function<String, String> clean = sanitizer != null ? sanitizer : Function.identity();
        IssueCategory effectiveCategory = resolvedCategory != null ? resolvedCategory : analysisResult.issueCategory();

        RemediationRequest request = new RemediationRequest(
                repoUrl,
                baseBranch != null && !baseBranch.isBlank() ? baseBranch : "main",
                effectiveCategory != null ? effectiveCategory.name() : null,
                clean.apply(analysisResult.summary()),
                clean.apply(analysisResult.rootCause()),
                clean.apply(analysisResult.analysis()),
                TextUtils.truncate(clean.apply(message), MAX_CONTEXT_LENGTH));

        remediationDelegator.delegate(request);
        return true;
    }
}
