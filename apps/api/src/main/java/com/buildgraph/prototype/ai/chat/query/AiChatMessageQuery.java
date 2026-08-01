package com.buildgraph.prototype.ai.chat.query;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class AiChatMessageQuery {

    private final JdbcTemplate jdbcTemplate;

    /* write 하는 함수 */
    public void saveMessage(
            String sessionId,
            String role,
            String content,
            int tokenCount) {
        jdbcTemplate.update("""
                INSERT INTO ai_chat_messages (
                    session_id,
                    role,
                    content,
                    token_count
                )
                VALUES (CAST(? AS UUID), ?, ?, ?)
                """,
                sessionId,
                role,
                content,
                tokenCount);
    }

    /* batch read 하는 함수: N개 단위로 최신의 것들을 */
    public List<Map<String, Object>> findUnsummarizedMessages(
            String sessionId) {
        return jdbcTemplate.queryForList("""
                SELECT
                    m.id,
                    m.role,
                    m.content,
                    m.token_count,
                    m.created_at
                FROM ai_chat_messages m
                JOIN ai_chat_sessions s
                  ON s.session_id = m.session_id
                WHERE m.session_id = CAST(? AS UUID)
                  AND m.id > COALESCE(s.summarized_until_message_id, 0)
                ORDER BY m.id ASC
                """,
                sessionId);
    }

    /* 특정 세션 ID 기반 요약되지 않은 메시지 수(int) 반환 */
    // public int countUnsummarizedMessages(String sessionId) {
    // Integer count = jdbcTemplate.queryForObject("""
    // SELECT COUNT(*)
    // FROM ai_chat_messages m
    // JOIN ai_chat_sessions s
    // ON s.session_id = m.session_id
    // WHERE m.session_id = CAST(? AS UUID)
    // AND m.id > COALESCE(s.summarized_until_message_id, 0)
    // """,
    // Integer.class,
    // sessionId
    // );

    // return count == null ? 0 : count;
    // }

    /* 압축 요약본과 압축 범위 저장 */
    public void updateConversationSummary(
            String sessionId,
            String summary,
            int summaryTokenCount,
            long summarizedUntilMessageId
    ) {
        jdbcTemplate.update("""
                UPDATE ai_chat_sessions
                SET conversation_summary = ?,
                    summary_token_count = ?,
                    summarized_until_message_id = ?
                WHERE session_id = CAST(? AS UUID)
                """,
                summary,
                summaryTokenCount,
                summarizedUntilMessageId,
                sessionId
        );
    }
}
