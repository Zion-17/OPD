package opd.domain.model;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public record AppState(
        int schemaVersion,
        int revision,
        VirtualClock clock,
        String operator,
        long nextSuffix,
        List<Patient> patients,
        List<Visit> visits,
        Map<QueueCategory, List<String>> queues,
        List<String> finalOrder,
        List<AuditEntry> audit
) {
    public static final int SCHEMA_VERSION = 2;
    public static final String DEFAULT_OPERATOR = "演示操作员";

    public AppState {
        if (schemaVersion != SCHEMA_VERSION) {
            throw new IllegalArgumentException("不支持的 schemaVersion: " + schemaVersion);
        }
        if (revision < 0) {
            throw new IllegalArgumentException("revision 不能为负");
        }
        Objects.requireNonNull(clock, "clock");
        if (operator == null || operator.isBlank()) {
            throw new IllegalArgumentException("operator 不能为空");
        }
        if (nextSuffix < 1) {
            throw new IllegalArgumentException("nextSuffix 必须为正整数");
        }
        patients = List.copyOf(Objects.requireNonNull(patients, "patients"));
        visits = List.copyOf(Objects.requireNonNull(visits, "visits"));
        Objects.requireNonNull(queues, "queues");
        EnumMap<QueueCategory, List<String>> copiedQueues = new EnumMap<>(QueueCategory.class);
        for (QueueCategory category : QueueCategory.values()) {
            List<String> queue = queues.get(category);
            if (queue == null) {
                throw new IllegalArgumentException("缺少类别队列: " + category);
            }
            copiedQueues.put(category, List.copyOf(queue));
        }
        queues = Collections.unmodifiableMap(copiedQueues);
        finalOrder = List.copyOf(Objects.requireNonNull(finalOrder, "finalOrder"));
        audit = List.copyOf(Objects.requireNonNull(audit, "audit"));
    }

    public static AppState initial() {
        EnumMap<QueueCategory, List<String>> queues = new EnumMap<>(QueueCategory.class);
        for (QueueCategory category : QueueCategory.values()) {
            queues.put(category, List.of());
        }
        return new AppState(
                SCHEMA_VERSION,
                0,
                VirtualClock.initial(),
                DEFAULT_OPERATOR,
                1,
                List.of(),
                List.of(),
                queues,
                List.of(),
                List.of()
        );
    }

    public AppState withRevision(int value) {
        return new AppState(
                schemaVersion, value, clock, operator, nextSuffix,
                patients, visits, queues, finalOrder, audit);
    }

    public AppState withClock(VirtualClock value) {
        return new AppState(
                schemaVersion, revision, value, operator, nextSuffix,
                patients, visits, queues, finalOrder, audit);
    }

    public AppState withOperator(String value) {
        return new AppState(
                schemaVersion, revision, clock, value, nextSuffix,
                patients, visits, queues, finalOrder, audit);
    }

    public AppState withData(
            long newNextSuffix,
            List<Patient> newPatients,
            List<Visit> newVisits,
            Map<QueueCategory, List<String>> newQueues,
            List<String> newFinalOrder,
            List<AuditEntry> newAudit
    ) {
        return new AppState(
                schemaVersion, revision, clock, operator, newNextSuffix,
                newPatients, newVisits, newQueues, newFinalOrder, newAudit);
    }
}
