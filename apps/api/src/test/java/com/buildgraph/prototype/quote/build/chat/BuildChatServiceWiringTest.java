package com.buildgraph.prototype.quote.build.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.buildgraph.prototype.ai.chat.adapter.QuoteAgentAiChatEngineAdapter;
import com.buildgraph.prototype.quote.build.chat.execution.BuildChatTestMode;
import com.buildgraph.prototype.quote.build.chat.snapshot.BuildChatTierSnapshotStore;
import com.buildgraph.prototype.quote.build.evaluation.BuildEvaluationService;
import com.buildgraph.prototype.part.tool.ToolCheckService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

class BuildChatServiceWiringTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
            .withBean(ToolCheckService.class, () -> mock(ToolCheckService.class))
            .withBean(BuildEvaluationService.class, () -> mock(BuildEvaluationService.class))
            .withBean(QuoteAgentAiChatEngineAdapter.class, () -> mock(QuoteAgentAiChatEngineAdapter.class))
            .withBean(BuildChatTestMode.class, () -> new BuildChatTestMode(false, ""))
            .withBean(BuildChatTierSnapshotStore.class)
            .withBean(BuildChatService.class);

    @Test
    void springRuntimeWiresOnlyActiveBuildChatDependencies() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(BuildChatService.class);

            BuildChatService service = context.getBean(BuildChatService.class);
            assertThat(ReflectionTestUtils.getField(service, "quoteAgentAdapter"))
                    .isSameAs(context.getBean(QuoteAgentAiChatEngineAdapter.class));
            assertThat(ReflectionTestUtils.getField(service, "buildEvaluationService"))
                    .isSameAs(context.getBean(BuildEvaluationService.class));
        });
    }
}