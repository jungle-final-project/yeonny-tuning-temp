package com.buildgraph.prototype.ai.chat.query;

import com.buildgraph.prototype.ai.chat.AiChatSessionState;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

@Repository
@RequiredArgsConstructor
public class AiChatSessionQuery {
    
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public AiChatSessionState findOrCreate(Long userInternalId) {
        requireUser(userInternalId);
        List<AiChatSessionState> rows = jdbcTemplate.query("""
                SELECT session_id::text AS session_id, context
                FROM ai_chat_sessions
                WHERE user_id = ?
                ORDER BY created_at DESC, id DESC
                LIMIT 1
                """,
                (rs, rowNum) -> new AiChatSessionState(
                        rs.getString("session_id"),
                        parseContext(rs.getString("context"))
                ),
                userInternalId
        );

        return rows.isEmpty() ? create(userInternalId) : rows.get(0);
    }

    private AiChatSessionState create(Long userInternalId) {
        return jdbcTemplate.queryForObject("""
                INSERT INTO ai_chat_sessions (user_id, context)
                VALUES (?, '{}'::jsonb)
                RETURNING session_id::text AS session_id, context
                """,
                (rs, rowNum) -> new AiChatSessionState(
                        rs.getString("session_id"),
                        parseContext(rs.getString("context"))
                ),
                userInternalId
        );
    }

    public void updateSession(
            Long userInternalId,
            Map<String, Object> newContext
    ) {
        requireUser(userInternalId);
        try {
            Map<String, Object> oldContext = getOldContext(userInternalId);
            Map<String, Object> updatedContext = new LinkedHashMap<>(oldContext);
            Set<String> usageTags = new LinkedHashSet<>();

            Object oldBudget = oldContext.get("budget");
            Object newBudget = newContext.get("budget");
            updatedContext.put("budget", newBudget != null ? newBudget : oldBudget);

            usageTags.addAll(stringList(oldContext.get("usageTags")));
            usageTags.addAll(stringList(newContext.get("usageTags")));
            updatedContext.put("usageTags", List.copyOf(usageTags));

            updatedContext.put(
                    "constraints",
                    mergeConstraints(
                            objectMaps(oldContext.get("constraints")),
                            objectMaps(newContext.get("constraints"))
                    )
            );

            updatedContext.put(
                    "preferences",
                    mergePreferences(
                            objectMaps(oldContext.get("preferences")),
                            objectMaps(newContext.get("preferences"))
                    )
            );

            String jsonContext = objectMapper.writeValueAsString(updatedContext);
            int updated = jdbcTemplate.update("""
                    UPDATE ai_chat_sessions
                    SET context = ?::jsonb
                    WHERE id = (
                        SELECT id
                        FROM ai_chat_sessions
                        WHERE user_id = ?
                        ORDER BY created_at DESC, id DESC
                        LIMIT 1
                    )
                    """,
                    jsonContext,
                    userInternalId
            );
            if (updated == 0) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "대화 세션을 찾을 수 없습니다.");
            }
        } catch (JsonProcessingException error) {
            throw new IllegalArgumentException("contextPatch JSON 변환 오류", error);
        }
    }

    public AiChatSessionState startNewSession(Long userInternalId) {
        requireUser(userInternalId);
        return create(userInternalId);
    }

    private Map<String, Object> getOldContext(Long userInternalId) {
        return jdbcTemplate.query("""
                SELECT context::text AS context
                FROM ai_chat_sessions
                WHERE user_id = ?
                ORDER BY created_at DESC, id DESC
                LIMIT 1
                FOR UPDATE
                """,
                rs -> {
                    if (!rs.next()) {
                        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "대화 세션을 찾을 수 없습니다.");
                    }
                    return parseContext(rs.getString("context"));
                },
                userInternalId
        );
    }

    private static void requireUser(Long userInternalId) {
        if (userInternalId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다.");
        }
    }

    private Map<String, Object> parseContext(String contextJson) {
        try {
            if (contextJson == null || contextJson.isBlank()) {
                return Map.of();
            }
            return objectMapper.readValue(
                    contextJson,
                    new TypeReference<Map<String, Object>>() {
                    }
            );
        } catch (Exception error) {
            throw new IllegalArgumentException("context 파싱 실패", error);
        }
    }

    private List<String> stringList(Object value) {
        if (!(value instanceof List<?> values)) {
            return List.of();
        }
        return values.stream()
                .filter(Objects::nonNull)
                .map(item -> Objects.toString(item, ""))
                .filter(item -> !item.isBlank())
                .toList();
    }

    private List<Map<String, Object>> mergeConstraints(
            List<Map<String, Object>> oldConstraints,
            List<Map<String, Object>> newConstraints
    ) {
        Map<String, Map<String, Object>> mergedByCategory = new LinkedHashMap<>();

        for (Map<String, Object> constraint : oldConstraints) {
            String category = text(constraint.get("category"));
            if (!category.isBlank()) {
                mergedByCategory.put(category, new LinkedHashMap<>(constraint));
            }
        }

        for (Map<String, Object> constraint : newConstraints) {
            String category = text(constraint.get("category"));
            if (category.isBlank()) {
                continue;
            }

            Map<String, Object> merged = new LinkedHashMap<>(
                    mergedByCategory.getOrDefault(category, Map.of())
            );
            merged.put("category", category);
            constraint.forEach((key, value) -> {
                if (value != null) {
                    merged.put(key, value);
                }
            });
            mergedByCategory.put(category, merged);
        }

        return List.copyOf(mergedByCategory.values());
    }

    private List<Map<String, Object>> mergePreferences(
            List<Map<String, Object>> oldPreferences,
            List<Map<String, Object>> newPreferences
    ) {
        Map<String, Map<String, Object>> mergedByTrait = new LinkedHashMap<>();

        for (Map<String, Object> preference : oldPreferences) {
            String trait = text(preference.get("trait"));
            if (!trait.isBlank()) {
                mergedByTrait.put(trait, new LinkedHashMap<>(preference));
            }
        }

        for (Map<String, Object> preference : newPreferences) {
            String trait = text(preference.get("trait"));
            if (trait.isBlank()) {
                continue;
            }

            Map<String, Object> existing = mergedByTrait.get(trait);
            String existingSource = existing == null ? "" : text(existing.get("source"));
            String newSource = text(preference.get("source"));

            if ("EXPLICIT".equals(existingSource) && "INFERRED".equals(newSource)) {
                continue;
            }

            mergedByTrait.put(trait, new LinkedHashMap<>(preference));
        }

        return List.copyOf(mergedByTrait.values());
    }

    private List<Map<String, Object>> objectMaps(Object value) {
        if (!(value instanceof List<?> values)) {
            return List.of();
        }

        return values.stream()
                .filter(Map.class::isInstance)
                .map(item -> {
                    Map<?, ?> source = (Map<?, ?>) item;
                    Map<String, Object> result = new LinkedHashMap<>();
                    source.forEach((key, itemValue) ->
                            result.put(Objects.toString(key, ""), itemValue)
                    );
                    return result;
                })
                .toList();
    }

    private String text(Object value) {
        return value == null ? "" : Objects.toString(value, "").trim();
    }


    /* 기존 압축 요약본 조회 */
    public String findConversationSummary(String sessionId) {
        return jdbcTemplate.queryForObject("""
                SELECT conversation_summary
                FROM ai_chat_sessions
                WHERE session_id = CAST(? AS UUID)
                """,
                String.class,
                sessionId
        );
    }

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
