package com.buildgraph.prototype.support.pcagent.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

public interface AgentLogUploadRepository extends JpaRepository<AgentLogUploadEntity, Long> {
}
