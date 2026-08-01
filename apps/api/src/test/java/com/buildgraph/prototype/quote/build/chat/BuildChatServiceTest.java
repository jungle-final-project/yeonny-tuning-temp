package com.buildgraph.prototype.quote.build.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.buildgraph.prototype.ai.engine_legacy.AiChatEngineRequest;
import com.buildgraph.prototype.ai.engine_legacy.AiChatEngineResponse;
import com.buildgraph.prototype.ai.engine_legacy.AiChatIntent;
import com.buildgraph.prototype.ai.chat.adapter.QuoteAgentAiChatEngineAdapter;
import com.buildgraph.prototype.quote.build.chat.execution.BuildChatTestMode;
import com.buildgraph.prototype.quote.build.chat.snapshot.BuildChatTierSnapshotStore;
import com.buildgraph.prototype.quote.build.evaluation.BuildEvaluationService;
import com.buildgraph.prototype.part.tool.ToolCheckService;
import com.buildgraph.prototype.user.CurrentUserService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

class BuildChatServiceTest {

    @Test
    void chatDelegatesToQuoteAgentWithHomeSurfaceAndUserContext() {
        QuoteAgentAiChatEngineAdapter adapter = mock(QuoteAgentAiChatEngineAdapter.class);
        when(adapter.respondLlmRequired(any(AiChatEngineRequest.class), eq("PROFILE")))
                .thenReturn(followUpResponse("용도를 알려주세요.", "session-1"));
        BuildChatService service = service(adapter);
        CurrentUserService.CurrentUser user = new CurrentUserService.CurrentUser(
                17L, "user-id", "user@example.com", "사용자", "USER", null
        );

        Map<String, Object> response = service.chat(
                Map.of("message", "300만원 PC 추천", "selectedCategory", "GPU"),
                "PROFILE",
                user
        );

        ArgumentCaptor<AiChatEngineRequest> requestCaptor =
                ArgumentCaptor.forClass(AiChatEngineRequest.class);
        verify(adapter).respondLlmRequired(requestCaptor.capture(), eq("PROFILE"));
        AiChatEngineRequest request = requestCaptor.getValue();
        assertThat(request.message()).isEqualTo("300만원 PC 추천");
        assertThat(request.surface()).isEqualTo("HOME");
        assertThat(request.selectedCategory()).isEqualTo("GPU");
        assertThat(request.userInternalId()).isEqualTo(17L);
        assertThat(response)
                .containsEntry("answerType", "GENERAL")
                .containsEntry("message", "용도를 알려주세요.")
                .containsEntry("agentSessionId", "session-1");
        assertThat(response.get("builds")).isEqualTo(List.of());
    }

    @Test
    void chatUsesSelfQuoteSurfaceAndForwardsDraftContext() {
        QuoteAgentAiChatEngineAdapter adapter = mock(QuoteAgentAiChatEngineAdapter.class);
        when(adapter.respondLlmRequired(any(AiChatEngineRequest.class), isNull()))
                .thenReturn(followUpResponse("확인했습니다.", "session-2"));
        BuildChatService service = service(adapter);
        Map<String, Object> body = Map.of(
                "message", "GPU를 바꿔줘",
                "buildId", "build-1",
                "draftId", "draft-1",
                "uiContext", Map.of("surface", "SELF_QUOTE")
        );

        service.chat(body);

        ArgumentCaptor<AiChatEngineRequest> requestCaptor =
                ArgumentCaptor.forClass(AiChatEngineRequest.class);
        verify(adapter).respondLlmRequired(requestCaptor.capture(), isNull());
        AiChatEngineRequest request = requestCaptor.getValue();
        assertThat(request.surface()).isEqualTo("SELF_QUOTE");
        assertThat(request.buildId()).isEqualTo("build-1");
        assertThat(request.draftId()).isEqualTo("draft-1");
        assertThat(request.context()).isEqualTo(body);
    }

    @Test
    void chatRejectsMissingMessageBeforeCallingQuoteAgent() {
        QuoteAgentAiChatEngineAdapter adapter = mock(QuoteAgentAiChatEngineAdapter.class);
        BuildChatService service = service(adapter);

        assertThatThrownBy(() -> service.chat(Map.of()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("message는 필수입니다.");
        verify(adapter, never()).respondLlmRequired(any(), any());
    }

    @Test
    void conversationResponseDoesNotCreateLegacyFallbackBuilds() {
        QuoteAgentAiChatEngineAdapter adapter = mock(QuoteAgentAiChatEngineAdapter.class);
        when(adapter.respondLlmRequired(any(), any()))
                .thenReturn(followUpResponse("예산과 용도를 알려주세요.", "session-3"));
        BuildChatService service = service(adapter);

        Map<String, Object> response = service.chat(Map.of("message", "컴퓨터 추천해줘"));

        assertThat(response.get("answerType")).isEqualTo("GENERAL");
        assertThat(response.get("builds")).isEqualTo(List.of());
        assertThat(response).doesNotContainKey("partRecommendation");
    }

    @Test
    void fullBuildResponseKeepsOneRecommendationAndUsesRequestBudget() {
        QuoteAgentAiChatEngineAdapter adapter = mock(QuoteAgentAiChatEngineAdapter.class);
        AiChatEngineResponse.PartRecommendation cpu = part(
                "cpu-1", "CPU", "Ryzen 7", "AMD", 500_000
        );
        AiChatEngineResponse.BuildRecommendation first =
                new AiChatEngineResponse.BuildRecommendation(
                        "첫 번째 조합", "게임", "검증된 조합", 2_900_000, "HIGH", List.of(cpu)
                );
        AiChatEngineResponse.BuildRecommendation second =
                new AiChatEngineResponse.BuildRecommendation(
                        "두 번째 조합", "게임", "후순위 조합", 2_700_000, "MEDIUM", List.of(cpu)
                );
        when(adapter.respondLlmRequired(any(), any())).thenReturn(new AiChatEngineResponse(
                "전체 견적을 추천합니다.",
                AiChatIntent.FULL_BUILD_RECOMMEND,
                List.of(),
                List.of(first, second),
                List.of(),
                Map.of(),
                List.of("evidence-1"),
                List.of(),
                "session-4"
        ));
        BuildChatService service = service(adapter);

        Map<String, Object> response =
                service.chat(Map.of("message", "300만원 게이밍 PC 추천해줘"));

        assertThat(response.get("answerType")).isEqualTo("BUDGET");
        List<Map<String, Object>> builds = maps(response.get("builds"));
        assertThat(builds).hasSize(1);
        assertThat(builds.get(0))
                .containsEntry("title", "첫 번째 조합")
                .containsEntry("totalPrice", 2_900_000)
                .containsEntry("budgetWon", 3_000_000)
                .containsEntry("confidence", "HIGH");
        List<Map<String, Object>> items = maps(builds.get(0).get("items"));
        assertThat(items).hasSize(1);
        assertThat(items.get(0))
                .containsEntry("partId", "cpu-1")
                .containsEntry("quantity", 1);
    }

    @Test
    void partRecommendationMapsOnlyTheSelectedCategoryOptions() {
        QuoteAgentAiChatEngineAdapter adapter = mock(QuoteAgentAiChatEngineAdapter.class);
        when(adapter.respondLlmRequired(any(), any())).thenReturn(new AiChatEngineResponse(
                "GPU 후보입니다.",
                AiChatIntent.PART_RECOMMEND,
                List.of(),
                List.of(),
                List.of(
                        part("gpu-1", "GPU", "RTX A", "NVIDIA", 600_000),
                        part("gpu-2", "GPU", "RTX B", "NVIDIA", 650_000),
                        part("cpu-1", "CPU", "Ryzen", "AMD", 300_000)
                ),
                Map.of(),
                List.of(),
                List.of(),
                "session-5"
        ));
        BuildChatService service = service(adapter);

        Map<String, Object> response =
                service.chat(Map.of("message", "60만원대 GPU 추천해줘"));

        assertThat(response.get("answerType")).isEqualTo("PART");
        Map<String, Object> recommendation = map(response.get("partRecommendation"));
        assertThat(recommendation.get("category")).isEqualTo("GPU");
        assertThat(maps(recommendation.get("options")))
                .extracting(option -> option.get("partId"))
                .containsExactly("gpu-1", "gpu-2");
    }

    @Test
    void budgetParserKeepsSupportedKoreanBudgetExpressionsAndModes() {
        assertThat(BuildChatService.parseBudgetWon("300만원대로 맞춰줘")).isEqualTo(3_000_000);
        assertThat(BuildChatService.parseBudgetWon("2,000,000원 안에서")).isEqualTo(2_000_000);
        assertThat(BuildChatService.parseBudgetWon("삼백오십만원 편집용")).isEqualTo(3_500_000);
        assertThat(BuildChatService.parseBudgetWon("천만에요 감사합니다")).isNull();
        assertThat(BuildChatService.budgetIntent("300만원 이하 PC").mode()).isEqualTo("MAX");
        assertThat(BuildChatService.budgetIntent("300만원 이상 PC").mode()).isEqualTo("MIN");
        assertThat(BuildChatService.budgetIntent("300만원대 PC").mode()).isEqualTo("TARGET");
    }

    @Test
    void categoryParserDistinguishesRecommendationTarget() {
        assertThat(BuildChatService.detectPartCategory("GPU 추천해줘")).isEqualTo("GPU");
        assertThat(BuildChatService.detectPartCategory("케이스에 맞는 수랭 쿨러 추천"))
                .isEqualTo("COOLER");
        assertThat(BuildChatService.detectRecommendationTargetCategory("CPU와 GPU로 견적 추천"))
                .isEqualTo("GPU");
    }

    private static BuildChatService service(QuoteAgentAiChatEngineAdapter adapter) {
        return new BuildChatService(
                mock(JdbcTemplate.class),
                mock(ToolCheckService.class),
                mock(BuildEvaluationService.class),
                adapter,
                new BuildChatTestMode(false, ""),
                new BuildChatTierSnapshotStore()
        );
    }

    private static AiChatEngineResponse followUpResponse(String message, String sessionId) {
        return new AiChatEngineResponse(
                message,
                AiChatIntent.ASK_FOLLOW_UP,
                List.of(),
                List.of(),
                List.of(),
                Map.of(),
                List.of(),
                List.of(),
                sessionId
        );
    }

    private static AiChatEngineResponse.PartRecommendation part(
            String id,
            String category,
            String name,
            String manufacturer,
            int price
    ) {
        return new AiChatEngineResponse.PartRecommendation(
                id, category, name, manufacturer, price, Map.of()
        );
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object value) {
        return (List<Map<String, Object>>) value;
    }
}