package com.buildgraph.prototype.recommendation.engine.matching;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

@Component
/* 사용자 백터를 산출하는 컴포넌트 */
public class PartMatchUserVector {

    /* 가중치 정책의 일부를 나타내는 자료값 */
    private static final Map<String, List<String>> DIMENSIONS_BY_CATEGORY =
            Map.of(
                    "CPU", List.of(
                            "performance",
                            "parallelism",
                            "powerEfficiency",
                            "value"
                    ),
                    "MOTHERBOARD", List.of(
                            "expansion",
                            "value"
                    ),
                    "RAM", List.of(
                            "capacity",
                            "speed",
                            "value"
                    ),
                    "GPU", List.of(
                            "performance",
                            "vram",
                            "powerEfficiency",
                            "value"
                    ),
                    "STORAGE", List.of(
                            "speed",
                            "capacity",
                            "value"
                    ),
                    "PSU", List.of(
                            "efficiency",
                            "value"
                    ),
                    "CASE", List.of(
                            "cooling",
                            "spaceEfficiency",
                            "value"
                    ),
                    "COOLER", List.of(
                            "cooling",
                            "spaceEfficiency",
                            "value"
                    )
            );

    /* 모든 부품 대상 사용자 백터를 뽑아내는 함수 */
    public Map<String, Map<String, Double>> buildUserVectors(
            List<Map<String, Object>> preferences
    ) {
        /* 사용자 백터를 담을 빈 객체 */
        Map<String, Map<String, Double>> userVectors = new LinkedHashMap<>();

        for (String category : DIMENSIONS_BY_CATEGORY.keySet()) {
            Map<String, Double> userVector = buildUserVector(
                    category,
                    preferences
            );

            userVectors.put(category, userVector);
        }

        return userVectors;
    }

    /* 품목별로 사용자 백터 산출 방식이 다름: 정책 형태 */
    public Map<String, Double> buildUserVector(
            String category,
            List<Map<String, Object>> preferences
    ) {
        /* 1. 정책에 따른 빈 1.0 가중치의 기본 백터를 품목별 생성하기
           2. 사용자 선호도 기반으로 "사용자 백터"를 산출하기 */
        Map<String, Double> vector = createBaseVector(category);
        applyPreferences(category, vector, preferences);

        return normalize(vector);
    }

    /* 핵심 함수: 정책을 적용해 사용자 백터 산출 함수 */
    private void applyPreferences(
            String category,
            Map<String, Double> vector,
            List<Map<String, Object>> preferences
    ) {
        List<String> allowedDimensions = DIMENSIONS_BY_CATEGORY.get(category);

        for (Map<String, Object> preference : preferences) {
            String trait = String.valueOf(preference.get("trait"));

            String dimension = switch (trait) {
                case "PERFORMANCE" -> "performance";
                case "PARALLELISM" -> "parallelism";
                case "POWER_EFFICIENCY" -> "powerEfficiency";
                case "VALUE" -> "value";
                case "CAPACITY" -> "capacity";
                case "SPEED" -> "speed";
                case "EXPANSION" -> "expansion";
                case "VRAM" -> "vram";
                case "COOLING" -> "cooling";
                case "SPACE_EFFICIENCY" -> "spaceEfficiency";
                default -> null;
            };

            /* 없을 경우 "1.0" 기본값 처리 */
            if (dimension == null || !allowedDimensions.contains(dimension)) {
                continue;
            }

            /* 중요도에 따라 추가 가중치 부여하기 */
            String importance = String.valueOf(preference.get("importance"));
            double importanceWeight = switch (importance) {
                case "HIGH" -> 3.0;
                case "MEDIUM" -> 2.0;
                case "LOW" -> 1.0;
                default -> 0.0;
            };

            /* 계산된 백터 넣기 */
            vector.put(
                    dimension,
                    vector.get(dimension) * importanceWeight
            );
        }
    }

    /* 기본 백터 생성기 */
    private Map<String, Double> createBaseVector(String category) {
        List<String> dimensions = DIMENSIONS_BY_CATEGORY.get(category);
        Map<String, Double> vector = new LinkedHashMap<>();

        for (String dimension : dimensions) {
            vector.put(dimension, 1.0);
        }

        return vector;
    }

    /* 정규화 함수: 한 품목의 모든 선호 차원의 합이 1이 되도록 하기 */
    private Map<String, Double> normalize(Map<String, Double> vector) {
        double sum = vector.values()
                .stream()
                .mapToDouble(Double::doubleValue)
                .sum();

        Map<String, Double> normalizedVector = new LinkedHashMap<>();
        for (Map.Entry<String, Double> entry : vector.entrySet()) {
            normalizedVector.put(
                    entry.getKey(),
                    entry.getValue() / sum
            );
        }

        return normalizedVector;
    }
}
