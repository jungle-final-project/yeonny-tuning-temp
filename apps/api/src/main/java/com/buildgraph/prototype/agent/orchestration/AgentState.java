package com.buildgraph.prototype.agent.orchestration;

public record AgentState(
        AgentStatus from,
        AgentStatus to,
        String actor,
        String at,
        String reason
) {
}
