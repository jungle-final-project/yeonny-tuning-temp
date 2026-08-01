package com.buildgraph.prototype.ai.orchestration;

import com.buildgraph.prototype.ai.engine_legacy.ConfidenceLevel;
import com.buildgraph.prototype.ai.tool.ToolStatus;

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
