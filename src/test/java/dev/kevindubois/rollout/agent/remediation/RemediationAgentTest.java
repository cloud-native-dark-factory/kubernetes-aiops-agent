package dev.kevindubois.rollout.agent.remediation;

import dev.kevindubois.rollout.agent.analysis.AnalysisResult;
import dev.kevindubois.rollout.agent.analysis.IssueCategory;
import dev.kevindubois.rollout.agent.remediation.a2a.RemediationRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class RemediationAgentTest {

    @Test
    void resolvedCategoryOverridesChatModelCategoryInRemediationRequest() {
        RemediationDelegator delegator = mock(RemediationDelegator.class);
        RemediationAgent agent = new RemediationAgent();
        agent.remediationDelegator = delegator;

        // Chat model mislabelled an OOM as CODE_BUG, while System One resolved OPERATIONAL.
        AnalysisResult result = new AnalysisResult(
                false, 88, "Pods hit OOMKilled under load", "OOM", "Check heap limits",
                "OOM rollback", IssueCategory.CODE_BUG, List.of());

        agent.remediate(result, IssueCategory.OPERATIONAL,
                "https://github.com/cloud-native-dark-factory/dark-factory-dashboard", "main", "diagnostics");

        ArgumentCaptor<RemediationRequest> captor = ArgumentCaptor.forClass(RemediationRequest.class);
        verify(delegator).delegate(captor.capture());
        assertThat(captor.getValue().issueCategory()).isEqualTo("OPERATIONAL");
    }
}
