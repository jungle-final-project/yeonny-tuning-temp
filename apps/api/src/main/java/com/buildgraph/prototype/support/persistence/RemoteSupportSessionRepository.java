package com.buildgraph.prototype.support.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

public interface RemoteSupportSessionRepository extends JpaRepository<RemoteSupportSessionEntity, Long> {
}
