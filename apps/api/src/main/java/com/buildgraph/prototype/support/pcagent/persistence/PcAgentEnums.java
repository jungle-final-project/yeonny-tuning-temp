package com.buildgraph.prototype.support.pcagent.persistence;

enum AgentDeviceStatus {
    PENDING_REGISTERED, ACTIVE, UPDATE_REQUIRED, BLOCKED, REVOKED, UNINSTALLED
}

enum AgentConsentType {
    LOCAL_COLLECTION, SERVER_UPLOAD, QUALITY_IMPROVEMENT, REMOTE_CONNECTION,
    REMOTE_FULL_CONTROL, HIGH_RISK_REMOTE_ACTION
}

enum AgentUpdateChannel { STABLE }
enum AgentRolloutStatus { ACTIVE, PAUSED, ROLLED_BACK }
enum AgentUploadJobStatus { QUEUED, UPLOADING, UPLOADED, FAILED_RETRYABLE, FAILED_FINAL, CANCELLED, EXPIRED }
enum AgentDeleteRequestScope { LOCAL_LOGS, SERVER_LOGS, ALL }
enum AgentDeleteRequestStatus { REQUESTED, PROCESSING, COMPLETED, FAILED }
enum AgentIdempotencyStatus { IN_PROGRESS, COMPLETED }
enum LogUploadStatus { UPLOADED, PROCESSING, FAILED }