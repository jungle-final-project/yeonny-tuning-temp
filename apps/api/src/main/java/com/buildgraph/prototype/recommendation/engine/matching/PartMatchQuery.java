package com.buildgraph.prototype.recommendation.engine.matching;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Repository;
import org.springframework.jdbc.core.JdbcTemplate;

import com.buildgraph.prototype.common.DbValueMapper;


import lombok.RequiredArgsConstructor;


@Repository
@RequiredArgsConstructor
public class PartMatchQuery {

    private final JdbcTemplate jdbcTemplate;

    /* where, params 기준으로 편집된 sql 구문으로 가져오기 */
    public List<Map<String, Object>> findAllPartVectorsBySqlFilter(
            List<String> where,
            List<Object> params
    ) {
        List<String> finalWhere = new ArrayList<>();
        finalWhere.add("p.status = 'ACTIVE'");
        finalWhere.add("p.deleted_at IS NULL");
        finalWhere.addAll(where);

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
                WHERE """ + String.join(" AND ", finalWhere) + """
                ORDER BY p.category, p.id
                """,
                params.toArray()
        )
                .stream()
                .map(this::partVectorRow)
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

    /* 보조 함수 */
    private Map<String, Object> partVectorRow(Map<String, Object> row) {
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
    }
}
