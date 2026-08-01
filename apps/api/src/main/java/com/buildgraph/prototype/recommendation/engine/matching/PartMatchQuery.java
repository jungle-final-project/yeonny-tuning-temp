package com.buildgraph.prototype.recommendation.engine.matching;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Repository;
import org.springframework.jdbc.core.JdbcTemplate;

import com.buildgraph.prototype.common.DbValueMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;


@Repository
@RequiredArgsConstructor
public class PartMatchQuery {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public List<Map<String, Object>> findAllPartVectors(List<Map<String, Object>> constraints) {
        String constraintsJson;

        try {
            constraintsJson = objectMapper.writeValueAsString(constraints);
        } catch (JsonProcessingException error) {
            throw new IllegalArgumentException("제약조건 JSON 변환 실패", error);
        }

        return jdbcTemplate.queryForList("""
                SELECT
                    p.id AS part_id,
                    p.public_id::text AS id,
                    p.category,
                    p.name,
                    p.manufacturer,
                    p.price,
                    p.attributes,
                    pv.vector_values
                FROM part_vectors pv
                JOIN parts p ON p.id = pv.part_id
                WHERE p.status = 'ACTIVE'
                    AND p.deleted_at IS NULL

                    /* 해당 품목의 제약조건을 위반하는 부품 제외 */
                    AND NOT EXISTS (
                        SELECT 1
                        FROM jsonb_array_elements(
                            CAST(? AS jsonb)
                        ) constraint_item
                        WHERE constraint_item->>'category' = p.category
                            AND (
                                (
                                    constraint_item->>'manufacturer' IS NOT NULL
                                    AND UPPER(COALESCE(p.manufacturer, ''))
                                        <> UPPER(constraint_item->>'manufacturer')
                                )
                                OR
                                (
                                    constraint_item->>'maxPrice' IS NOT NULL
                                    AND p.price >
                                        (constraint_item->>'maxPrice')::integer
                                )
                            )
                    )

                    AND (
                        p.category <> 'GPU'
                        OR p.name !~* '(GPU 없음|피규어|장식|모형|워터[[:space:]]*블럭|워터[[:space:]]*블록|WATER[[:space:]]*BLOCK|WATERBLOCK|백플레이트|브라켓)'
                    )
                ORDER BY p.category, p.id
                """,
                constraintsJson
        )
                .stream()
                .map(row -> {
                    /* mapper로 결과를 객체로 감싸서 반환 */
                    Map<String, Object> part = new LinkedHashMap<>(row);

                    part.put(
                            "attributes",
                            DbValueMapper.json(
                                    row,
                                    "attributes",
                                    Map.of()
                            )
                    );

                    part.put(
                            "vector_values",
                            DbValueMapper.json(
                                    row,
                                    "vector_values",
                                    Map.of()
                            )
                    );

                    return part;
                })
                .toList();
    }

    /* 카테고리별 부품 벡터 조회 */
    public List<Map<String, Object>> findPartVectorsByCategory(
            String category,
            Map<String, Object> requiredConstraint
    ) {
        String manufacturer =
                (String) requiredConstraint.get("manufacturer");

        Integer maxPrice =
                requiredConstraint.get("maxPrice") == null
                        ? null
                        : ((Number) requiredConstraint.get("maxPrice"))
                                .intValue();

        return jdbcTemplate.queryForList("""
                SELECT
                    p.id AS part_id,
                    p.public_id::text AS id,
                    p.category,
                    p.name,
                    p.manufacturer,
                    p.price,
                    p.attributes,
                    pv.vector_values
                FROM part_vectors pv
                JOIN parts p ON p.id = pv.part_id
                WHERE p.category = ?
                    AND p.status = 'ACTIVE'
                    AND p.deleted_at IS NULL

                    AND (
                        CAST(? AS text) IS NULL
                        OR UPPER(p.manufacturer)
                            = UPPER(CAST(? AS text))
                    )

                    AND (
                        CAST(? AS integer) IS NULL
                        OR p.price <= CAST(? AS integer)
                    )

                    AND (
                        p.category <> 'GPU'
                        OR p.name !~* '(GPU 없음|피규어|장식|모형|워터[[:space:]]*블럭|워터[[:space:]]*블록|WATER[[:space:]]*BLOCK|WATERBLOCK|백플레이트|브라켓)'
                    )
                ORDER BY p.id
                """,
                category,
                manufacturer,
                manufacturer,
                maxPrice,
                maxPrice
        )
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

                    part.put(
                            "vector_values",
                            DbValueMapper.json(
                                    row,
                                    "vector_values",
                                    Map.of()
                            )
                    );

                    return part;
                })
                .toList();
    }
}
