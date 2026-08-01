package com.buildgraph.prototype.ai.orchestration;

public interface AgentRunner {
    void run(String sessionId, AgentSessionRoot root, AgentRunProfile profile);
}
