package com.buildgraph.prototype.agent.orchestration;

public interface AgentRunner {
    void run(String sessionId, AgentSessionRoot root, AgentRunProfile profile);
}
