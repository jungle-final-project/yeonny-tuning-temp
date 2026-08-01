package com.buildgraph.prototype.recommendation.engine.partvector;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

public class PartVectorCalculatorUtil {
    private PartVectorCalculatorUtil() {

    }

    /* 유일한 외부 진입점인 public 함수: 이를 통해 분기별 호출이 된다 */
    public static Map<String, Object> calculateRawVector(
            String category,
            Map<String, Object> part
    ) {
        return switch (category) {
            case "CPU" -> calcCpuVector(part);
            case "MOTHERBOARD" -> calcMotherboardVector(part);
            case "RAM" -> calcRamVector(part);
            case "GPU" -> calcGpuVector(part);
            case "STORAGE" -> calcStorageVector(part);
            case "PSU" -> calcPsuVector(part);
            case "CASE" -> calcCaseVector(part);
            case "COOLER" -> calcCoolerVector(part);
            default -> throw new IllegalArgumentException("정확한 품목명이 아닙니다: " + category);
        };
    }

    /* 이하 다음과 같은 "부품"의 raw백터 산출 함수가 있다:
       cpu, 메인보드, 램, gpu, ssd, 파워, 케이스, 쿨러 */
    private static Map<String, Object> calcCpuVector(
            Map<String, Object> part
    ) {
        /* 속성값 추출하기 */
        Map<String, Object> attr = attributes(part);

        double benchmarkScore = requiredPositiveNumber(part.get("benchmark_score"),"CPU benchmark_score");
        double cores = firstPositiveNumber(attr.get("cores"), attr.get("coreCount"));
        double threads = firstPositiveNumber(attr.get("threads"), attr.get("threadCount"));
        double tdpW = firstPositiveNumber( attr.get("tdpW"), attr.get("wattage"));
        double price = requiredPositiveNumber(part.get("price"), "CPU price");

        /* raw 백터 산출식
           병렬성: 코어 + 스레드 * 0.5
           전력 효율성: 밴치마크/전력요구
           가성비: 밴치마크/가격 */
        double additionalThreads = Math.max(0.0, threads - cores);
        double parallelism = cores + additionalThreads * 0.5;
        double powerEfficiency = benchmarkScore / tdpW;
        double value = benchmarkScore / price;

        return Map.of(
                "performance", benchmarkScore,
                "parallelism", parallelism,
                "powerEfficiency", powerEfficiency,
                "value", value
        );
    }

    private static Map<String, Object> calcMotherboardVector(Map<String, Object> part) {
        /* 속성값 추출하기 */
        Map<String, Object> attr = attributes(part);

        double memorySlots = numberOrZero(attr.get("memorySlots"));
        double maxMemoryGb = numberOrZero(attr.get("maxMemoryGb"));
        double m2Slots = numberOrZero(attr.get("m2Slots"));
        double sataPorts = numberOrZero(attr.get("sataPorts"));
        double price = requiredPositiveNumber(
                part.get("price"),
                "MOTHERBOARD price"
        );


        /* raw 백터 산출식
           확장성 점수.. 다음과 같은 조건이 만족해야 1점 획득.. 이후 평균 내기:
           램 슬롯 * 4, 램 128gb, M.2 슬롯 * 4, SATA포트 * 4

           가성비: 확장성 점수/가격 */
        double extensibility = (
                memorySlots / 4.0
                + maxMemoryGb / 128.0
                + m2Slots / 4.0
                + sataPorts / 4.0
        ) / 4.0;

        double value = extensibility / price;

        return Map.of(
                "expansion", extensibility,
                "value", value
        );
    }

    private static Map<String, Object> calcRamVector(Map<String, Object> part) {
        Map<String, Object> attr = attributes(part);

        double capacityGb = requiredPositiveNumber(attr.get("capacityGb"), "RAM capacityGb");
        double speedMhz = requiredPositiveNumber(attr.get("speedMhz"), "RAM speedMhz");
        double price = requiredPositiveNumber(part.get("price"), "RAM price");

        /* 식: 가성비 = (용량 * 속도)/가격 */
        double value = (capacityGb * speedMhz) / price;

        return Map.of(
                "capacity", capacityGb,
                "speed", speedMhz,
                "value", value
        );
    }

    private static Map<String, Object> calcGpuVector(Map<String, Object> part) {
        Map<String, Object> attr = attributes(part);

        double benchmarkScore = requiredPositiveNumber(part.get("benchmark_score"), "GPU benchmark_score");
        double vramGb = requiredPositiveNumber(attr.get("vramGb"), "GPU vramGb");
        double wattage = firstPositiveNumber(attr.get("wattage"), attr.get("tdpW"));
        double price = requiredPositiveNumber(part.get("price"), "GPU price");

        /* 식: 전력 효율 = 밴치마크/소비전력, 가성비 = 밴치마크/가격 */
        double powerEfficiency = benchmarkScore / wattage;
        double value = benchmarkScore / price;

        return Map.of(
                "performance", benchmarkScore,
                "vram", vramGb,
                "powerEfficiency", powerEfficiency,
                "value", value
        );
    }

    private static Map<String, Object> calcStorageVector(Map<String, Object> part) {
        Map<String, Object> attr = attributes(part);

        double capacityGb = requiredPositiveNumber(attr.get("capacityGb"), "STORAGE capacityGb");
        double readMbS = firstPositiveNumber(attr.get("readMbps"), attr.get("readMbS"));
        double writeMbS = firstPositiveNumber(attr.get("writeMbps"), attr.get("writeMbS"));
        double price = requiredPositiveNumber(part.get("price"), "STORAGE price");

        /* 속도 = (2 * 읽기 * 쓰기)/(읽기 + 쓰기).. 왜? => 한 쪽이 괴대평가 받지 않도록(통상 읽기 비중이 높다)
           가성비 = (용량 * 속도)/가격 */
        double speed = (2.0 * readMbS * writeMbS) / (readMbS + writeMbS);
        double value = (capacityGb * speed) / price;

        return Map.of(
                "speed", speed,
                "capacity", capacityGb,
                "value", value
        );
    }

    private static Map<String, Object> calcPsuVector(Map<String, Object> part) {
        Map<String, Object> attributes = attributes(part);

        double efficiency = psuEfficiencyScore(attributes.get("efficiency"));
        double price = requiredPositiveNumber( part.get("price"), "PSU price");
        double value = efficiency / price;

        return Map.of(
                "efficiency", efficiency,
                "value", value
        );
    }

    private static Map<String, Object> calcCaseVector(Map<String, Object> part) {
        Map<String, Object> attr = attributes(part);

        double airflowFocus = Boolean.TRUE.equals(attr.get("airflowFocus")) ? 1.0 : 0.0;
        double maxGpuLengthMm = requiredPositiveNumber(attr.get("maxGpuLengthMm"), "CASE maxGpuLengthMm");
        double maxCoolerHeightMm = requiredPositiveNumber(attr.get("maxCpuCoolerHeightMm"), "CASE maxCpuCoolerHeightMm");
        double depthMm = requiredPositiveNumber(attr.get("depthMm"), "CASE depthMm");
        double widthMm = requiredPositiveNumber(attr.get("widthMm"), "CASE widthMm");
        double price = requiredPositiveNumber(part.get("price"), "CASE price");

        /* 식: 공간 효율성 = 들어갈 수 있는 gpu, 쿨러 최대 규격 대비.. 실제 케이스 크기
               (가성비 = 냉각 효율성 + 공간 효율성)/가격 */
        double spaceEfficiency = ( maxGpuLengthMm / depthMm + maxCoolerHeightMm / widthMm ) / 2.0;
        double value = (airflowFocus + spaceEfficiency) / price;

        return Map.of(
                "cooling", airflowFocus,
                "spaceEfficiency", spaceEfficiency,
                "value", value
        );
    }

    private static Map<String, Object> calcCoolerVector( Map<String, Object> part ) {
        Map<String, Object> attr = attributes(part);

        double coolingPerformance = requiredPositiveNumber(attr.get("tdpW"), "COOLER tdpW");
        double price = requiredPositiveNumber(part.get("price"), "COOLER price");
        String coolerType = String.valueOf( attr.getOrDefault("coolerType", "")).toUpperCase(Locale.ROOT);
        boolean liquid = coolerType.contains("LIQUID")
                || coolerType.contains("AIO")
                || coolerType.contains("WATER")
                || coolerType.contains("수랭");

        double spaceEfficiency;

        /* 공간 효율성 계산하기 => 공랭, 수랭에 따라 다른 기준을 세운다 */
        if (liquid) {
            double radiatorSizeMm = requiredPositiveNumber(attr.get("radiatorSizeMm"), "COOLER radiatorSizeMm");
            spaceEfficiency = 420.0 / radiatorSizeMm;
        } else {
            double heightMm = firstPositiveNumber(attr.get("heightMm"), attr.get("coolerHeightMm"));
            spaceEfficiency = 200.0 / heightMm;
        }

        double value = coolingPerformance / price;

        return Map.of(
                "cooling", coolingPerformance,
                "spaceEfficiency", spaceEfficiency,
                "value", value
        );
    }


    /* ==== 보조 함수들 ==== */
    private static Map<String, Object> attributes(Map<String, Object> part) {
        Object value = part.get("attributes");

        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }

        Map<String, Object> result = new LinkedHashMap<>();

        map.forEach((key, item) ->
                result.put(String.valueOf(key), item)
        );

        return result;
    }

    private static double requiredPositiveNumber(Object value, String fieldName) {
        if (!(value instanceof Number number)
                || number.doubleValue() <= 0) {
            throw new IllegalArgumentException(
                    fieldName + " 값이 없거나 0 이하입니다."
            );
        }

        return number.doubleValue();
    }

    private static double firstPositiveNumber(Object... values) {
        for (Object value : values) {
            if (value instanceof Number number
                    && number.doubleValue() > 0) {
                return number.doubleValue();
            }
        }

        throw new IllegalArgumentException(
                "필요한 양수 속성값이 없습니다."
        );
    }

    private static double numberOrZero(Object value) {
        if (value instanceof Number number) {
            return Math.max(0.0, number.doubleValue());
        }

        return 0.0;
    }

    /* psu 인증 등급을 확인하여 이를 점수로 산출한다 */
    private static double psuEfficiencyScore(Object value) {
        if (value == null) {
            throw new IllegalArgumentException("PSU efficiency 값이 없습니다.");
        }

        String efficiency = String.valueOf(value)
                .toUpperCase(Locale.ROOT)
                .replace(" ", "")
                .replace("_", "")
                .replace("-", "");

        if (efficiency.contains("TITANIUM")) return 6.0;
        if (efficiency.contains("PLATINUM")) return 5.0;
        if (efficiency.contains("GOLD")) return 4.0;
        if (efficiency.contains("SILVER")) return 3.0;
        if (efficiency.contains("BRONZE")) return 2.0;
        if (efficiency.contains("STANDARD") || efficiency.contains("WHITE")) return 1.0;
        if (efficiency.contains("83PLUS")) return 1.0;

        throw new IllegalArgumentException("지원하지 않는 PSU 효율 인증입니다: " + value);
    }
}

