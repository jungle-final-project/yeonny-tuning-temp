package com.buildgraph.prototype.ai.orchestration;

public record AgentState(
        AgentStatus from,
        AgentStatus to,
        String actor,
        String at,
        String reason
) {
}
