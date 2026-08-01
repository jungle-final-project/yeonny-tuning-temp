package com.buildgraph.prototype.ai.engine_legacy;

import java.util.Map;

public record AiChatAction(
        AiChatActionType type,
        String label,
        Map<String, Object> payload
) {
}
