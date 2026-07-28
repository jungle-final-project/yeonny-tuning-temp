package com.buildgraph.prototype.agent.orchestration;

import com.buildgraph.prototype.agent.chat.ConfidenceLevel;
import com.buildgraph.prototype.agent.tool.ToolStatus;

import java.util.Map;

public record AgentToolInvocationDraft(
        String toolName,
        ToolStatus status,
        ConfidenceLevel confidence,
        String summary,
        Map<String, Object> requestPayload,
        Map<String, Object> resultPayload,
        Integer latencyMs
) {
}
