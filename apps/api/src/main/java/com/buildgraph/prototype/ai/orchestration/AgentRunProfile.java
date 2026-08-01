package com.buildgraph.prototype.ai.orchestration;

import java.util.List;

public record AgentRunProfile(
        AgentPurpose purpose,
        List<String> ragSourceTypes,
        List<String> toolNames,
        String summaryTarget
) {
}
