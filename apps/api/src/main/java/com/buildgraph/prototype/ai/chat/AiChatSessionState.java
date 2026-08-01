package com.buildgraph.prototype.ai.chat;

import java.util.Map;

public record AiChatSessionState(
    String sessionId,
    Map<String, Object> context
) {
}