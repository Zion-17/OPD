package opd.domain.rules;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import opd.domain.model.AppState;
import opd.domain.model.AuditEntry;
import opd.domain.model.Patient;
import opd.domain.model.QueueCategory;
import opd.domain.model.Visit;
import opd.domain.model.VisitStatus;

/**
 * 状态不变量。
 *
 * <p>核心约束：四类队列只含 WAITING 且每名 WAITING 恰好在一个类别队中；
 * 每条类别队列内部按 suffix 数值升序；finalOrder 恰好包含全部 WAITING 且顺序
 * 由固定循环与屏幕前两位保护的历史操作形成；CALLED/IN_CONSULTATION 合计至多一人；
 * actualStartAt 只在第一次开始接诊时写入，之后挂起/召回/再次接诊都不清除。</p>
 */
public final class InvariantChecker {
    private InvariantChecker() {
    }

    public static List<String> problems(AppState state) {
        List<String> problems = new ArrayList<>();
        if (state == null) {
            return List.of("state 不能为空");
        }
        if (state.schemaVersion() != AppState.SCHEMA_VERSION) {
            problems.add("schemaVersion 必须为 " + AppState.SCHEMA_VERSION);
        }
        if (state.operator().isBlank()) {
            problems.add("operator 不能为空");
        }

        Set<String> patientIds = new HashSet<>();
        for (Patient patient : state.patients()) {
            if (!patientIds.add(patient.id())) {
                problems.add("患者 ID 重复: " + patient.id());
            }
        }

        Map<String, Visit> visits = new LinkedHashMap<>();
        Set<Long> suffixes = new HashSet<>();
        Map<String, Integer> activeByPatient = new HashMap<>();
        int slotOccupants = 0;
        for (Visit visit : state.visits()) {
            if (visits.put(visit.id(), visit) != null) {
                problems.add("就诊 ID 重复: " + visit.id());
            }
            if (!suffixes.add(visit.suffix())) {
                problems.add("后缀重复: " + visit.suffix());
            }
            if (visit.suffix() >= state.nextSuffix()) {
                problems.add("后缀未小于 nextSuffix: " + visit.id());
            }
            if (!patientIds.contains(visit.patientId())) {
                problems.add("就诊引用了未知患者: " + visit.id());
            }
            if (!visit.status().isTerminal()) {
                activeByPatient.merge(visit.patientId(), 1, Integer::sum);
            }
            if (visit.status().inConsultationSlot()) {
                slotOccupants++;
            }
            checkVisitFacts(visit, problems);
        }
        for (Map.Entry<String, Integer> entry : activeByPatient.entrySet()) {
            if (entry.getValue() > 1) {
                problems.add("同一患者存在多条未完成挂号: " + entry.getKey());
            }
        }
        if (slotOccupants > 1) {
            problems.add("同一时刻只能有一人处于已叫号或就诊中");
        }

        Set<String> waitingIds = new HashSet<>();
        for (Visit visit : state.visits()) {
            if (visit.status() == VisitStatus.WAITING) {
                waitingIds.add(visit.id());
            }
        }

        Map<String, QueueCategory> queued = new HashMap<>();
        for (QueueCategory category : QueueCategory.values()) {
            List<String> ids = state.queues().get(category);
            for (String visitId : ids) {
                QueueCategory previous = queued.put(visitId, category);
                if (previous != null) {
                    problems.add("就诊在类别队列中重复出现: " + visitId);
                }
                Visit visit = visits.get(visitId);
                if (visit == null) {
                    problems.add("类别队列引用了未知就诊: " + visitId);
                    continue;
                }
                if (visit.status() != VisitStatus.WAITING) {
                    problems.add("非候诊就诊仍在类别队列: " + visitId);
                }
                if (visit.category() != category) {
                    problems.add("就诊类别与所在队列不一致: " + visitId);
                }
            }
        }
        for (String visitId : waitingIds) {
            if (!queued.containsKey(visitId)) {
                problems.add("候诊就诊不在类别队列: " + visitId);
            }
        }

        Map<QueueCategory, List<String>> expectedQueues =
                QueueEngine.queuesByCategory(state.visits());
        for (QueueCategory category : QueueCategory.values()) {
            if (!state.queues().get(category).equals(expectedQueues.get(category))) {
                problems.add("类别队列必须恰为其 WAITING 成员按 suffix 数值升序: "
                        + category);
            }
        }

        if (!QueueEngine.isFinalOrderMembershipValid(state.visits(), state.finalOrder())) {
            problems.add("最终队列必须恰好包含全部候诊成员且不能重复");
        }
        for (String visitId : state.finalOrder()) {
            if (!queued.containsKey(visitId)) {
                problems.add("最终队列包含非候诊就诊: " + visitId);
            }
        }

        for (int index = 0; index < state.audit().size(); index++) {
            AuditEntry entry = state.audit().get(index);
            if (entry.seq() != index + 1L) {
                problems.add("审计序号不连续: " + entry.seq());
            }
            if (!visits.containsKey(entry.visitId())) {
                problems.add("审计引用了未知就诊: " + entry.visitId());
            }
        }
        return List.copyOf(problems);
    }

    public static void requireValid(AppState state) {
        List<String> problems = problems(state);
        if (!problems.isEmpty()) {
            throw new IllegalStateException("状态不变量失败: " + String.join("; ", problems));
        }
    }

    private static void checkVisitFacts(Visit visit, List<String> problems) {
        VisitStatus status = visit.status();
        boolean checkedIn = visit.checkedInAt() != null;
        boolean cancelled = status == VisitStatus.CANCELLED;

        if (status == VisitStatus.PENDING_CHECK_IN && checkedIn) {
            problems.add("待签到就诊不应有 checkedInAt: " + visit.id());
        }
        if (status != VisitStatus.PENDING_CHECK_IN && !cancelled && !checkedIn) {
            problems.add("已签到状态缺少 checkedInAt: " + visit.id());
        }
        if (cancelled && !checkedIn
                && (visit.heldAt() != null || visit.calledAt() != null)) {
            problems.add("未签到即取消的就诊不应有挂起或叫号时间: " + visit.id());
        }
        if (status == VisitStatus.PENDING_CHECK_IN && visit.heldAt() != null) {
            problems.add("待签到就诊不应有 heldAt: " + visit.id());
        }
        if (status == VisitStatus.PENDING_CHECK_IN && visit.calledAt() != null) {
            problems.add("待签到就诊不应有 calledAt: " + visit.id());
        }

        if (status == VisitStatus.SUSPENDED && visit.heldAt() == null) {
            problems.add("已挂起就诊缺少 heldAt: " + visit.id());
        }

        if (status == VisitStatus.CALLED && visit.calledAt() == null) {
            problems.add("已叫号就诊缺少 calledAt: " + visit.id());
        }
        if ((status == VisitStatus.IN_CONSULTATION || status == VisitStatus.ABSENT
                || status == VisitStatus.COMPLETED) && visit.calledAt() == null) {
            problems.add("已叫号之后的状态缺少 calledAt: " + visit.id());
        }

        boolean requiresActualStart = status == VisitStatus.IN_CONSULTATION
                || status == VisitStatus.COMPLETED;
        if (requiresActualStart && visit.actualStartAt() == null) {
            problems.add("已接诊或已完成就诊缺少 actualStartAt: " + visit.id());
        }
        if (status == VisitStatus.PENDING_CHECK_IN && visit.actualStartAt() != null) {
            problems.add("待签到就诊不应有 actualStartAt: " + visit.id());
        }
        if (visit.actualStartAt() != null && visit.calledAt() == null) {
            problems.add("已有 actualStartAt 的就诊必须保留 calledAt: " + visit.id());
        }

        if (status == VisitStatus.COMPLETED) {
            if (visit.completedAt() == null) {
                problems.add("已完成就诊缺少 completedAt: " + visit.id());
            }
        } else if (visit.completedAt() != null) {
            problems.add("未完成就诊不应有 completedAt: " + visit.id());
        }

        if (status == VisitStatus.CANCELLED) {
            if (visit.cancelledAt() == null) {
                problems.add("已取消就诊缺少 cancelledAt: " + visit.id());
            }
        } else if (visit.cancelledAt() != null) {
            problems.add("未取消就诊不应有 cancelledAt: " + visit.id());
        }
    }
}
