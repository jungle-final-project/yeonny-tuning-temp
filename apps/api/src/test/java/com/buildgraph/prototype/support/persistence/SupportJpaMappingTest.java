package com.buildgraph.prototype.support.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.JpaRepository;

class SupportJpaMappingTest {
    @Test
    void supportEntitiesMapToDbSchemaTables() {
        assertTable(AsTicketEntity.class, "as_tickets");
        assertTable(RemoteSupportSessionEntity.class, "remote_support_sessions");
        assertTable(VisitSupportReservationEntity.class, "visit_support_reservations");
    }

    @Test
    void supportEnumColumnsUseStringMapping() throws Exception {
        assertEnumColumn(AsTicketEntity.class, "status", AsTicketStatus.class, false);
        assertEnumColumn(AsTicketEntity.class, "analysisStatus", AsAnalysisStatus.class, false);
        assertEnumColumn(AsTicketEntity.class, "reviewStatus", AsReviewStatus.class, false);
        assertEnumColumn(AsTicketEntity.class, "supportDecision", AsSupportDecision.class, true);
        assertEnumColumn(AsTicketEntity.class, "riskLevel", RiskLevel.class, true);
        assertEnumColumn(RemoteSupportSessionEntity.class, "provider", RemoteSupportProvider.class, false);
        assertEnumColumn(RemoteSupportSessionEntity.class, "status", RemoteSupportStatus.class, false);
        assertEnumColumn(VisitSupportReservationEntity.class, "timeSlot", VisitTimeSlot.class, false);
        assertEnumColumn(VisitSupportReservationEntity.class, "status", VisitReservationStatus.class, false);
    }

    @Test
    void supportEnumsUseDbSchemaValues() {
        assertEnumValues(AsTicketStatus.class, "OPEN", "ASSIGNED", "IN_PROGRESS", "RESOLVED", "CLOSED", "CANCELLED");
        assertEnumValues(AsAnalysisStatus.class, "NOT_STARTED", "QUEUED", "ANALYZING", "RULE_READY", "LLM_READY", "FAILED");
        assertEnumValues(AsReviewStatus.class, "NOT_REQUIRED", "REQUIRED", "IN_REVIEW", "APPROVED", "REJECTED");
        assertEnumValues(AsSupportDecision.class, "SELF_SOLVABLE", "REMOTE_POSSIBLE", "VISIT_REQUIRED", "REPAIR_OR_REPLACE", "NEEDS_MORE_INFO", "MONITOR_ONLY", "UNSUPPORTED");
        assertEnumValues(RiskLevel.class, "LOW", "MEDIUM", "HIGH");
        assertEnumValues(RemoteSupportProvider.class, "EXTERNAL_LINK", "CHROME_REMOTE_DESKTOP", "ANYDESK", "TEAMVIEWER", "ZOOM", "GOOGLE_MEET");
        assertEnumValues(RemoteSupportStatus.class, "REQUESTED", "LINK_SENT", "WAITING_FOR_CODE", "CODE_READY", "IN_PROGRESS", "COMPLETED", "CANCELLED");
        assertEnumValues(VisitTimeSlot.class, "MORNING", "AFTERNOON", "EVENING");
        assertEnumValues(VisitReservationStatus.class, "REQUESTED", "SCHEDULED", "RESCHEDULE_REQUESTED", "VISIT_IN_PROGRESS", "COMPLETED", "CANCELLED");
    }

    @Test
    void supportRepositoriesExposeJpaRepository() {
        assertJpaRepository(AsTicketRepository.class, AsTicketEntity.class);
        assertJpaRepository(RemoteSupportSessionRepository.class, RemoteSupportSessionEntity.class);
        assertJpaRepository(VisitSupportReservationRepository.class, VisitSupportReservationEntity.class);
    }

    private static void assertTable(Class<?> entityType, String tableName) {
        assertThat(entityType.getAnnotation(Entity.class)).isNotNull();
        assertThat(entityType.getAnnotation(Table.class).name()).isEqualTo(tableName);
    }

    private static void assertEnumColumn(Class<?> entityType, String fieldName, Class<? extends Enum<?>> enumType, boolean nullable) throws Exception {
        var field = entityType.getDeclaredField(fieldName);
        assertThat(field.getType()).isEqualTo(enumType);
        assertThat(field.getAnnotation(Enumerated.class).value()).isEqualTo(EnumType.STRING);
        assertThat(field.getAnnotation(Column.class).nullable()).isEqualTo(nullable);
    }

    private static void assertEnumValues(Class<? extends Enum<?>> enumType, String... values) {
        assertThat(Arrays.stream(enumType.getEnumConstants()).map(Enum::name).toList()).containsExactly(values);
    }

    private static void assertJpaRepository(Class<?> repositoryType, Class<?> entityType) {
        assertThat(repositoryType.getGenericInterfaces()).anySatisfy(type -> {
            assertThat(type).isInstanceOf(ParameterizedType.class);
            ParameterizedType parameterized = (ParameterizedType) type;
            assertThat(parameterized.getRawType()).isEqualTo(JpaRepository.class);
            assertThat(parameterized.getActualTypeArguments()[0]).isEqualTo(entityType);
            assertThat(parameterized.getActualTypeArguments()[1]).isEqualTo(Long.class);
        });
    }
}