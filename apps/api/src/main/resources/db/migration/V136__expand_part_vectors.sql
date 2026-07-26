/* 품목별 N차원 벡터 저장 구조 확장 */
ALTER TABLE part_vectors
    ADD COLUMN vector_values JSONB NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN schema_version VARCHAR(20) NOT NULL DEFAULT 'V1',
    ALTER COLUMN performance_score DROP NOT NULL,
    ALTER COLUMN value_score DROP NOT NULL;
