ALTER TABLE ai_chat_sessions
    ADD COLUMN conversation_summary TEXT,
    ADD COLUMN summary_token_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN summarized_until_message_id BIGINT;

ALTER TABLE ai_chat_messages
    RENAME COLUMN roles TO role;

ALTER TABLE ai_chat_messages
    RENAME COLUMN messages TO content;

ALTER TABLE ai_chat_messages
    ALTER COLUMN content TYPE TEXT,
    ADD COLUMN token_count INTEGER NOT NULL DEFAULT 0;

CREATE INDEX idx_ai_chat_messages_session_id_id
    ON ai_chat_messages(session_id, id DESC);