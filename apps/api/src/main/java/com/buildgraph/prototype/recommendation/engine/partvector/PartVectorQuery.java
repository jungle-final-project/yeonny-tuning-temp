package com.buildgraph.prototype.recommendation.engine.partvector;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.buildgraph.prototype.common.DbValueMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;


@Repository
public class PartVectorQuery {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public PartVectorQuery(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    /* 조회되어 반환되는 객체 상태:
       하나의 Map 기준으로, 부품과 이와 연계된 속성(벤치마크) 4개 가져옴 */
    public List<Map<String, Object>> findAllVectorSources() {
        return jdbcTemplate.queryForList("""
                SELECT
                    p.id AS part_id,
                    p.category,
                    p.price,
                    p.attributes,
                    benchmark.score AS benchmark_score
                FROM parts p
                LEFT JOIN LATERAL (
                    SELECT bs.score
                    FROM benchmark_summaries bs
                    WHERE bs.part_id = p.id
                        AND bs.deleted_at IS NULL
                        AND bs.score IS NOT NULL
                    ORDER BY bs.created_at DESC, bs.id DESC
                    LIMIT 1
                ) benchmark ON true
                WHERE p.status = 'ACTIVE'
                    AND p.deleted_at IS NULL
                    AND (
                        p.category <> 'GPU'
                        OR p.name !~*
                            '(GPU 없음|피규어|장식|모형|워터[[:space:]]*블럭|워터[[:space:]]*블록|WATER[[:space:]]*BLOCK|WATERBLOCK|백플레이트|브라켓)'
                    )
                    AND p.price > 0
                ORDER BY p.category, p.id
                """)
                .stream()
                .map(row -> {
                    Map<String, Object> part =
                            new LinkedHashMap<>(row);

                    part.put(
                            "attributes",
                            DbValueMapper.json(
                                    row,
                                    "attributes",
                                    Map.of()
                            )
                    );

                    return part;
                })
                .toList();
    }

    /* 전체 재계산 전에 기존 벡터를 제거하여 제외된 상품의 오래된 벡터가 남지 않게 한다 */
    public int deleteAll() {
        return jdbcTemplate.update("DELETE FROM part_vectors");
    }

    /* 저장되어 있는 부품 벡터 개수 조회 */
    public int countAll() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM part_vectors",
                Integer.class
        );

        return count == null ? 0 : count;
    }

    public int countInvalidVectors() {
        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM part_vectors
                WHERE vector_values IS NULL
                    OR vector_values = '{}'::jsonb
                """,
                Integer.class
        );

        return count == null ? 0 : count;
    }

    /* Bach 저장을 수행하는 함수 */
    public int saveAll(List<Map<String, Object>> vectors) {
        if (vectors == null || vectors.isEmpty()) {
            return 0;
        }

        jdbcTemplate.batchUpdate("""
                INSERT INTO part_vectors (
                    part_id,
                    vector_values,
                    schema_version,
                    calculated_at
                )
                VALUES (?, ?::jsonb, 'V2_CATEGORY_ND', now())
                ON CONFLICT (part_id)
                DO UPDATE SET
                    vector_values = EXCLUDED.vector_values,
                    schema_version = EXCLUDED.schema_version,
                    calculated_at = now()
                """,
                vectors,
                100,
                this::setVectorParameters
        );

        return vectors.size();
    }

    /* 형변환... 각 column에 맞게 들어가도록 수행 */
    private void setVectorParameters(
            PreparedStatement preparedStatement,
            Map<String, Object> vector
    ) throws SQLException {
        preparedStatement.setLong(
                1,
                ((Number) vector.get("part_id")).longValue()
        );

        Map<String, Object> vectorValues = new LinkedHashMap<>(vector);
        vectorValues.remove("part_id");
        vectorValues.remove("category");

        try {
            preparedStatement.setString(
                    2,
                    objectMapper.writeValueAsString(vectorValues)
            );
        } catch (JsonProcessingException error) {
            throw new SQLException("부품 벡터 JSON 변환 실패", error);
        }
    }
}
