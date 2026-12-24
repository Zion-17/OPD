package opd.infrastructure.json;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import opd.domain.model.AllowedAction;
import opd.domain.model.AppState;
import opd.domain.model.AuditAction;
import opd.domain.model.AuditEntry;
import opd.domain.model.Patient;
import opd.domain.model.QueueCategory;
import opd.domain.model.Sex;
import opd.domain.model.VirtualClock;
import opd.domain.model.Visit;
import opd.domain.model.VisitStatus;
import opd.domain.rules.Numbering;
import opd.domain.rules.PatientAge;
import opd.domain.rules.PatientNumbering;
import opd.domain.rules.QueueEngine;

public final class StateCodec {
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssXXXXX", Locale.ROOT);

    /** 解码结果；旧版候诊顺序与旧患者ID只在读取旧快照时内存归一。 */
    public record Decoded(
            AppState state,
            boolean legacyOrderNormalized,
            boolean patientIdsRenumbered
    ) {
    }

    private StateCodec() {
    }

    public static String encode(AppState state) {
        return Json.stringify(toMap(state));
    }

    public static AppState decode(String json) {
        return decodeDetailed(json).state();
    }

    public static Decoded decodeDetailed(String json) {
        Map<String, Object> root = object(Json.parse(json), "$");
        int schemaVersion = integer(require(root, "schemaVersion"), "schemaVersion");
        if (schemaVersion != AppState.SCHEMA_VERSION) {
            throw new UnsupportedSchemaVersionException(schemaVersion);
        }
        int revision = integer(require(root, "revision"), "revision");

        Map<String, Object> clockMap = object(require(root, "clock"), "clock");
        String zone = string(require(clockMap, "zone"), "clock.zone");
        if (!VirtualClock.ZONE.getId().equals(zone)) {
            throw invalid("clock.zone", "必须为 " + VirtualClock.ZONE.getId());
        }
        long offsetSeconds = clockMap.containsKey("offsetSeconds")
                ? longValue(clockMap.get("offsetSeconds"), "clock.offsetSeconds")
                : 0L;
        VirtualClock clock = new VirtualClock(time(
                string(require(clockMap, "now"), "clock.now"), "clock.now"),
                offsetSeconds);

        String operator = string(require(root, "operator"), "operator");
        long nextSuffix = longValue(require(root, "nextSuffix"), "nextSuffix");

        List<Patient> patients = new ArrayList<>();
        List<?> patientValues = array(require(root, "patients"), "patients");
        for (int index = 0; index < patientValues.size(); index++) {
            patients.add(patient(
                    object(patientValues.get(index), "patients[" + index + "]"),
                    "patients[" + index + "]"));
        }

        List<Visit> visits = new ArrayList<>();
        Map<String, List<AllowedAction>> declaredActions = new HashMap<>();
        List<?> visitValues = array(require(root, "visits"), "visits");
        for (int index = 0; index < visitValues.size(); index++) {
            visits.add(visit(
                    object(visitValues.get(index), "visits[" + index + "]"),
                    "visits[" + index + "]",
                    declaredActions));
        }

        Map<String, Object> queueMap = object(require(root, "queues"), "queues");
        EnumMap<QueueCategory, List<String>> queues = new EnumMap<>(QueueCategory.class);
        for (QueueCategory category : QueueCategory.values()) {
            String path = "queues." + category.name();
            queues.put(category, stringList(require(queueMap, category.name()), path));
        }

        List<String> finalOrder = stringList(require(root, "finalOrder"), "finalOrder");
        List<AuditEntry> audit = new ArrayList<>();
        List<?> auditValues = array(require(root, "audit"), "audit");
        for (int index = 0; index < auditValues.size(); index++) {
            audit.add(auditEntry(
                    object(auditValues.get(index), "audit[" + index + "]"),
                    "audit[" + index + "]"));
        }

        boolean patientIdsRenumbered = false;
        if (!PatientNumbering.allCurrentFormat(patients)) {
            // 旧版自动ID（p-UUID、p-example-XX 或其它非 P 编号）统一按患者列表顺序
            // 重编为 P0001…；只改患者主键与就诊引用，其它事实与 revision 不变。
            Map<String, String> renumbered = new HashMap<>();
            for (int index = 0; index < patients.size(); index++) {
                Patient patient = patients.get(index);
                String newId = PatientNumbering.format(index + 1L);
                renumbered.put(patient.id(), newId);
                patients.set(index, new Patient(
                        newId, patient.name(), patient.sex(), patient.birthDate()));
            }
            for (int index = 0; index < visits.size(); index++) {
                Visit visit = visits.get(index);
                String newPatientId = renumbered.get(visit.patientId());
                if (newPatientId != null) {
                    visits.set(index, visit.withPatientId(newPatientId));
                }
            }
            patientIdsRenumbered = true;
        }
        AppState persisted = new AppState(
                schemaVersion,
                revision,
                clock,
                operator,
                nextSuffix,
                patients,
                visits,
                queues,
                finalOrder,
                audit);
        Map<QueueCategory, List<String>> currentQueues =
                QueueEngine.queuesByCategory(persisted.visits());
        if (!sameQueueMembers(persisted.queues(), currentQueues)) {
            throw invalid("queues", "类别队列成员与 WAITING 的类别归属不一致");
        }
        if (!QueueEngine.isFinalOrderMembershipValid(
                persisted.visits(), persisted.finalOrder())) {
            throw invalid("finalOrder", "最终队列必须恰好包含全部候诊成员且不能重复");
        }
        boolean currentQueueOrder = persisted.queues().equals(currentQueues);
        AppState state = persisted;
        boolean legacyOrderNormalized = false;
        if (!currentQueueOrder) {
            // finalOrder 允许由历史操作形成，不能仅凭当前 visits 重算；
            // 但四条基础类别队仍必须恢复为各类 WAITING 按 suffix 数值升序。
            state = persisted.withData(
                    persisted.nextSuffix(),
                    persisted.patients(),
                    persisted.visits(),
                    currentQueues,
                    persisted.finalOrder(),
                    persisted.audit());
            legacyOrderNormalized = true;
        }
        // allowedActions 是随规则版本变化的只读派生投影，不属于业务事实。
        // 旧快照里仍可能是旧规则下的动作集合（例如 ADR-007 的准备位可改优先、
        // 就诊中没有 HOLD）；加载时保留业务状态，当前快照由 toSnapshot 按新规则重新派生。
        return new Decoded(state, legacyOrderNormalized, patientIdsRenumbered);
    }

    private static boolean sameQueueMembers(
            Map<QueueCategory, List<String>> actual,
            Map<QueueCategory, List<String>> expected
    ) {
        for (QueueCategory category : QueueCategory.values()) {
            List<String> left = actual.get(category);
            List<String> right = expected.get(category);
            if (left.size() != right.size()
                    || !new java.util.HashSet<>(left).equals(
                            new java.util.HashSet<>(right))) {
                return false;
            }
        }
        return true;
    }

    public static Map<String, Object> toMap(AppState state) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schemaVersion", state.schemaVersion());
        root.put("revision", state.revision());

        Map<String, Object> clock = new LinkedHashMap<>();
        clock.put("now", TIME_FORMAT.format(state.clock().now()));
        clock.put("zone", VirtualClock.ZONE.getId());
        clock.put("offsetSeconds", state.clock().offsetSeconds());
        root.put("clock", clock);

        root.put("operator", state.operator());
        root.put("nextSuffix", state.nextSuffix());

        List<Object> patients = new ArrayList<>();
        for (Patient patient : state.patients()) {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("id", patient.id());
            value.put("name", patient.name());
            value.put("sex", patient.sex().name());
            value.put("birthDate", patient.birthDate().toString());
            patients.add(value);
        }
        root.put("patients", patients);

        List<Object> visits = new ArrayList<>();
        for (Visit visit : state.visits()) {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("id", visit.id());
            value.put("patientId", visit.patientId());
            value.put("suffix", visit.suffix());
            value.put("displayNumber", Numbering.displayNumber(visit.suffix(), visit.category()));
            value.put("category", visit.category().name());
            value.put("status", visit.status().name());
            value.put("autoPriority", visit.autoPriority());
            value.put("manualPriorityOverride", visit.manualPriorityOverride());
            value.put("effectivePriority", visit.effectivePriority());
            value.put("autoReturn", visit.autoReturn());
            value.put("registeredAt", TIME_FORMAT.format(visit.registeredAt()));
            value.put("plannedAt", formatNullable(visit.plannedAt()));
            value.put("checkedInAt", formatNullable(visit.checkedInAt()));
            value.put("heldAt", formatNullable(visit.heldAt()));
            value.put("calledAt", formatNullable(visit.calledAt()));
            value.put("actualStartAt", formatNullable(visit.actualStartAt()));
            value.put("completedAt", formatNullable(visit.completedAt()));
            value.put("cancelledAt", formatNullable(visit.cancelledAt()));
            value.put("allowedActions", QueueEngine.allowedActions(state, visit).stream()
                    .map(AllowedAction::name).toList());
            visits.add(value);
        }
        root.put("visits", visits);

        Map<String, Object> queues = new LinkedHashMap<>();
        for (QueueCategory category : QueueCategory.values()) {
            queues.put(category.name(), state.queues().get(category));
        }
        root.put("queues", queues);
        root.put("finalOrder", state.finalOrder());

        List<Object> audit = new ArrayList<>();
        for (AuditEntry entry : state.audit()) {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("seq", entry.seq());
            value.put("at", TIME_FORMAT.format(entry.at()));
            value.put("operator", entry.operator());
            value.put("action", entry.action().name());
            value.put("visitId", entry.visitId());
            value.put("displayNumberBefore", entry.displayNumberBefore());
            value.put("displayNumberAfter", entry.displayNumberAfter());
            value.put("categoryBefore", entry.categoryBefore().name());
            value.put("categoryAfter", entry.categoryAfter().name());
            value.put("statusBefore", entry.statusBefore() == null
                    ? null : entry.statusBefore().name());
            value.put("statusAfter", entry.statusAfter().name());
            if (entry.reason() != null) {
                value.put("reason", entry.reason());
            }
            value.put("queueBefore", entry.queueBefore() == null
                    ? null : entry.queueBefore().name());
            value.put("queueAfter", entry.queueAfter() == null
                    ? null : entry.queueAfter().name());
            audit.add(value);
        }
        root.put("audit", audit);
        return root;
    }

    /**
     * API 快照 = 持久化数据 + 仅用于展示的派生字段。它们不写回文件，避免把会过期的年龄或
     * 可由时间戳推导的签到标志存成第二份事实。
     */
    public static Map<String, Object> toSnapshot(AppState state) {
        Map<String, Object> root = toMap(state);
        LocalDate today = state.clock().now().toLocalDate();
        for (Object item : (List<?>) root.get("patients")) {
            Map<String, Object> value = mapValue(item);
            Integer age = PatientAge.completedYears(
                    LocalDate.parse((String) value.get("birthDate")), today);
            value.put("age", age);
        }
        for (Object item : (List<?>) root.get("visits")) {
            Map<String, Object> value = mapValue(item);
            value.put("checkedIn", value.get("checkedInAt") != null);
        }
        return root;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapValue(Object item) {
        return (Map<String, Object>) item;
    }

    private static Patient patient(Map<String, Object> value, String path) {
        return new Patient(
                string(require(value, "id"), path + ".id"),
                string(require(value, "name"), path + ".name"),
                enumValue(Sex.class, require(value, "sex"), path + ".sex"),
                date(string(require(value, "birthDate"), path + ".birthDate"),
                        path + ".birthDate"));
    }

    private static Visit visit(
            Map<String, Object> value,
            String path,
            Map<String, List<AllowedAction>> declaredActions
    ) {
        Visit visit = new Visit(
                string(require(value, "id"), path + ".id"),
                string(require(value, "patientId"), path + ".patientId"),
                longValue(require(value, "suffix"), path + ".suffix"),
                bool(require(value, "autoPriority"), path + ".autoPriority"),
                nullableBool(value.get("manualPriorityOverride"),
                        path + ".manualPriorityOverride"),
                bool(require(value, "autoReturn"), path + ".autoReturn"),
                enumValue(VisitStatus.class, require(value, "status"), path + ".status"),
                time(string(require(value, "registeredAt"), path + ".registeredAt"),
                        path + ".registeredAt"),
                nullableTime(value.get("plannedAt"), path + ".plannedAt"),
                nullableTime(value.get("checkedInAt"), path + ".checkedInAt"),
                nullableTime(value.get("heldAt"), path + ".heldAt"),
                nullableTime(value.get("calledAt"), path + ".calledAt"),
                nullableTime(value.get("actualStartAt"), path + ".actualStartAt"),
                nullableTime(value.get("completedAt"), path + ".completedAt"),
                nullableTime(value.get("cancelledAt"), path + ".cancelledAt"));

        String expectedDisplay = Numbering.displayNumber(visit.suffix(), visit.category());
        if (!expectedDisplay.equals(string(
                require(value, "displayNumber"), path + ".displayNumber"))) {
            throw invalid(path + ".displayNumber", "与原始字段推导结果不一致");
        }
        if (visit.category() != enumValue(
                QueueCategory.class, require(value, "category"), path + ".category")) {
            throw invalid(path + ".category", "与原始字段推导结果不一致");
        }
        if (visit.effectivePriority() != bool(
                require(value, "effectivePriority"), path + ".effectivePriority")) {
            throw invalid(path + ".effectivePriority", "与原始字段推导结果不一致");
        }
        List<AllowedAction> actions = new ArrayList<>();
        List<?> actionValues = array(require(value, "allowedActions"), path + ".allowedActions");
        for (int index = 0; index < actionValues.size(); index++) {
            actions.add(enumValue(
                    AllowedAction.class,
                    actionValues.get(index),
                    path + ".allowedActions[" + index + "]"));
        }
        declaredActions.put(visit.id(), List.copyOf(actions));
        return visit;
    }

    private static AuditEntry auditEntry(Map<String, Object> value, String path) {
        String statusBefore = nullableString(value.get("statusBefore"), path + ".statusBefore");
        return new AuditEntry(
                longValue(require(value, "seq"), path + ".seq"),
                time(string(require(value, "at"), path + ".at"), path + ".at"),
                string(require(value, "operator"), path + ".operator"),
                enumValue(AuditAction.class, require(value, "action"), path + ".action"),
                string(require(value, "visitId"), path + ".visitId"),
                string(require(value, "displayNumberBefore"), path + ".displayNumberBefore"),
                string(require(value, "displayNumberAfter"), path + ".displayNumberAfter"),
                enumValue(QueueCategory.class, require(value, "categoryBefore"),
                        path + ".categoryBefore"),
                enumValue(QueueCategory.class, require(value, "categoryAfter"),
                        path + ".categoryAfter"),
                statusBefore == null ? null : enumValue(
                        VisitStatus.class, statusBefore, path + ".statusBefore"),
                enumValue(VisitStatus.class, require(value, "statusAfter"), path + ".statusAfter"),
                nullableString(value.get("reason"), path + ".reason"),
                nullableCategory(value.get("queueBefore"), path + ".queueBefore"),
                nullableCategory(value.get("queueAfter"), path + ".queueAfter"));
    }

    private static QueueCategory nullableCategory(Object value, String path) {
        return value == null ? null : enumValue(QueueCategory.class, value, path);
    }

    private static String formatNullable(ZonedDateTime value) {
        return value == null ? null : TIME_FORMAT.format(value);
    }

    private static ZonedDateTime nullableTime(Object value, String path) {
        return value == null ? null : time(string(value, path), path);
    }

    private static ZonedDateTime time(String value, String path) {
        try {
            return ZonedDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                    .withZoneSameInstant(VirtualClock.ZONE);
        } catch (DateTimeParseException error) {
            throw invalid(path, "不是带偏移的 ISO-8601 时刻");
        }
    }

    private static LocalDate date(String value, String path) {
        if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
            throw invalid(path, "不是 YYYY-MM-DD 日期");
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeException error) {
            throw invalid(path, "不是 YYYY-MM-DD 日期");
        }
    }

    private static Boolean nullableBool(Object value, String path) {
        return value == null ? null : bool(value, path);
    }

    private static boolean bool(Object value, String path) {
        if (value instanceof Boolean result) {
            return result;
        }
        throw invalid(path, "必须是布尔值");
    }

    private static String nullableString(Object value, String path) {
        return value == null ? null : string(value, path);
    }

    private static String string(Object value, String path) {
        if (value instanceof String result) {
            return result;
        }
        throw invalid(path, "必须是字符串");
    }

    private static int integer(Object value, String path) {
        long number = longValue(value, path);
        if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
            throw invalid(path, "超出整数范围");
        }
        return (int) number;
    }

    private static long longValue(Object value, String path) {
        if (value instanceof Long number) {
            return number;
        }
        if (value instanceof Integer number) {
            return number;
        }
        if (value instanceof BigDecimal number) {
            try {
                return number.longValueExact();
            } catch (ArithmeticException error) {
                throw invalid(path, "必须是整数");
            }
        }
        throw invalid(path, "必须是整数");
    }

    private static List<String> stringList(Object value, String path) {
        List<?> source = array(value, path);
        List<String> result = new ArrayList<>();
        for (int index = 0; index < source.size(); index++) {
            result.add(string(source.get(index), path + "[" + index + "]"));
        }
        return result;
    }

    private static List<?> array(Object value, String path) {
        if (value instanceof List<?> result) {
            return result;
        }
        throw invalid(path, "必须是数组");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value, String path) {
        if (value instanceof Map<?, ?> result) {
            return (Map<String, Object>) result;
        }
        throw invalid(path, "必须是对象");
    }

    private static Object require(Map<String, Object> value, String key) {
        if (!value.containsKey(key)) {
            throw invalid("$." + key, "缺少必填字段");
        }
        return value.get(key);
    }

    private static <E extends Enum<E>> E enumValue(
            Class<E> type,
            Object value,
            String path
    ) {
        String text = string(value, path);
        try {
            return Enum.valueOf(type, text);
        } catch (IllegalArgumentException error) {
            throw invalid(path, "不支持的枚举值 " + text);
        }
    }

    private static IllegalArgumentException invalid(String path, String message) {
        return new IllegalArgumentException("状态 JSON 无效: " + path + " " + message);
    }
}
