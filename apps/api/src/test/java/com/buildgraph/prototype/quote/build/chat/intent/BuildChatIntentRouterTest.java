package com.buildgraph.prototype.quote.build.chat.intent;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BuildChatIntentRouterTest {
    private final BuildChatIntentRouter router = new BuildChatIntentRouter();

    @Test
    void naturalLanguageRecommendationFallsThroughToLlm() {
        BuildChatIntentDecision decision = router.decide(
                Map.of("message", "300만원 게이밍 PC 추천해줘"),
                "300만원 게이밍 PC 추천해줘"
        );
        assertThat(decision.intent()).isEqualTo(BuildChatIntent.UNSUPPORTED);
        assertThat(decision.preferredPath()).isEqualTo("LLM");
    }

    @Test
    void draftHistoryCommandRequiresUiCapability() {
        BuildChatIntentDecision decision = router.decide(
                selfQuoteRequest("변경 기록 보여줘", "QUOTE_DRAFT_HISTORY"),
                "변경 기록 보여줘"
        );
        assertThat(decision.intent()).isEqualTo(BuildChatIntent.OPEN_DRAFT_HISTORY);
        assertThat(decision.ambiguityReasons()).containsExactly("LIST");
    }

    @Test
    void boardLocationCommandCanSelectMultipleCategories() {
        BuildChatIntentDecision decision = router.decide(
                selfQuoteRequest("CPU랑 RAM 위치 보여줘", "BOARD_PART_FOCUS"),
                "CPU랑 RAM 위치 보여줘"
        );
        assertThat(decision.intent()).isEqualTo(BuildChatIntent.LOCATE_BOARD_PART);
        assertThat(decision.targetCategories()).containsExactly("CPU", "RAM");
    }

    @Test
    void uiCommandWithoutCapabilityFallsThroughToLlm() {
        BuildChatIntentDecision decision = router.decide(Map.of("message", "CPU 위치 보여줘"), "CPU 위치 보여줘");
        assertThat(decision.intent()).isEqualTo(BuildChatIntent.UNSUPPORTED);
    }

    private static Map<String, Object> selfQuoteRequest(String message, String capability) {
        return Map.of(
                "message", message,
                "uiContext", Map.of("surface", "SELF_QUOTE", "capabilities", List.of(capability))
        );
    }
}
