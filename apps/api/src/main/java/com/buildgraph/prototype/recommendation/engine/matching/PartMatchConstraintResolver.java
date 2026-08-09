package com.buildgraph.prototype.recommendation.engine.matching;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.buildgraph.prototype.recommendation.engine.matching.dto.PartMatchConstraint;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class PartMatchConstraintResolver {

    private final PartMatchQuery query;

    /* raw JSON 형태를 PartMatchConstraint 객체로 변환하는 함수 */
    public List<PartMatchConstraint> normalize(
            List<Map<String, Object>> rawConstraints) {
        if (rawConstraints == null || rawConstraints.isEmpty()) {
            return List.of();
        }

        return rawConstraints.stream()
                .map(raw -> new PartMatchConstraint(
                        text(raw.get("scope")),
                        text(raw.get("field")),
                        text(raw.get("operator")),
                        raw.get("value")))
                .filter(constraint -> constraint.scope() != null
                        && constraint.field() != null
                        && constraint.operator() != null)
                .toList();
    }

    /* SQL로 접근하여 filtering 수행 주관 함수 */
    public List<Map<String, Object>> primaryFilter(List<PartMatchConstraint> constraints) {
        /* query 검색에 들어갈 빈 인자 객체 생성 */
        List<String> where = new ArrayList<>();
        List<Object> params = new ArrayList<>();

        for (PartMatchConstraint constraint : constraints) {
            if ("BUILD".equals(constraint.scope())) {
                continue;
            }

            switch (constraint.field()) {
                case "price" -> appendPriceFilter(where, params, constraint);
                case "manufacturer" -> appendManufacturerFilter(where, params, constraint);
                case "capacity" -> appendJsonNumberFilter(where, params, constraint, "capacityGb");
                case "power" -> appendJsonNumberFilter(where, params, constraint, "capacityW");
                case "performance" -> appendVectorNumberFilter(where, params, constraint, "performance");
                default -> {
                }
            }
        }

        return query.findAllPartVectorsBySqlFilter(where, params);
    }


    /* 보조 함수 */
    private static String text(Object value) {
        if (value == null) {
            return null;
        }

        String text = value.toString().trim();
        return text.isBlank() ? null : text;
    }

    /* 항목이 price일때 룰 베이스 논리 연산자 */
    private void appendPriceFilter(
            List<String> where,
            List<Object> params,
            PartMatchConstraint constraint
    ) {
        Object value = constraint.value();

        switch (constraint.operator()) {
            case "LTE" -> {
                where.add("(p.category <> ? OR p.price <= ?)");
                params.add(constraint.scope());
                params.add(value);
            }
            case "GTE" -> {
                where.add("(p.category <> ? OR p.price >= ?)");
                params.add(constraint.scope());
                params.add(value);
            }
            case "BETWEEN" -> {
                List<?> range = (List<?>) value;
                where.add("(p.category <> ? OR p.price BETWEEN ? AND ?)");
                params.add(constraint.scope());
                params.add(range.get(0));
                params.add(range.get(1));
            }
            case "AROUND" -> {
                int target = ((Number) value).intValue();
                int margin = (int) (target * 0.1);

                where.add("(p.category <> ? OR p.price BETWEEN ? AND ?)");
                params.add(constraint.scope());
                params.add(target - margin);
                params.add(target + margin);
            }
            default -> {
            }
        }
    }

    /* 제조사 기준 */
    private void appendManufacturerFilter(
            List<String> where,
            List<Object> params,
            PartMatchConstraint constraint
    ) {
        if (!"EQ".equals(constraint.operator())) {
            return;
        }

        where.add("(p.category <> ? OR UPPER(COALESCE(p.manufacturer, '')) = UPPER(?))");
        params.add(constraint.scope());
        params.add(constraint.value());
    }

    /* 비교 인자 */
    private void appendJsonNumberFilter(
            List<String> where,
            List<Object> params,
            PartMatchConstraint constraint,
            String attributeKey
    ) {
        Object value = constraint.value();

        String jsonValue = "(p.attributes->>?)::numeric";

        switch (constraint.operator()) {
            case "EQ" -> {
                where.add("(p.category <> ? OR " + jsonValue + " = ?)");
                params.add(constraint.scope());
                params.add(attributeKey);
                params.add(value);
            }
            case "LTE" -> {
                where.add("(p.category <> ? OR " + jsonValue + " <= ?)");
                params.add(constraint.scope());
                params.add(attributeKey);
                params.add(value);
            }
            case "GTE" -> {
                where.add("(p.category <> ? OR " + jsonValue + " >= ?)");
                params.add(constraint.scope());
                params.add(attributeKey);
                params.add(value);
            }
            case "BETWEEN" -> {
                List<?> range = (List<?>) value;
                where.add("(p.category <> ? OR " + jsonValue + " BETWEEN ? AND ?)");
                params.add(constraint.scope());
                params.add(attributeKey);
                params.add(range.get(0));
                params.add(range.get(1));
            }
            default -> {
            }
        }
    }

    /* vector 기반 숫자들 비교 연산 */
    private void appendVectorNumberFilter(
            List<String> where,
            List<Object> params,
            PartMatchConstraint constraint,
            String vectorKey
    ) {
        Object value = constraint.value();

        String vectorValue = "NULLIF(pv.vector_values->>?, '')::numeric";

        switch (constraint.operator()) {
            case "EQ" -> {
                where.add("(p.category <> ? OR " + vectorValue + " = ?)");
                params.add(constraint.scope());
                params.add(vectorKey);
                params.add(value);
            }
            case "LTE" -> {
                where.add("(p.category <> ? OR " + vectorValue + " <= ?)");
                params.add(constraint.scope());
                params.add(vectorKey);
                params.add(value);
            }
            case "GTE" -> {
                where.add("(p.category <> ? OR " + vectorValue + " >= ?)");
                params.add(constraint.scope());
                params.add(vectorKey);
                params.add(value);
            }
            case "BETWEEN" -> {
                List<?> range = (List<?>) value;
                where.add("(p.category <> ? OR " + vectorValue + " BETWEEN ? AND ?)");
                params.add(constraint.scope());
                params.add(vectorKey);
                params.add(range.get(0));
                params.add(range.get(1));
            }
            default -> {
            }
        }
    }
}
