package com.buildgraph.prototype.ai.orchestration;

public record AgentSessionCreateRequest(
        String requirementId,
        String buildId,
        String asTicketId
) {
}
