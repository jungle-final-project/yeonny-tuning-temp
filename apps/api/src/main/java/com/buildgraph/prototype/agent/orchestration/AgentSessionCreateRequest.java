package com.buildgraph.prototype.agent.orchestration;

public record AgentSessionCreateRequest(
        String requirementId,
        String buildId,
        String asTicketId
) {
}
