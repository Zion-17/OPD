package opd.domain.rules;

import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import opd.domain.model.AllowedAction;
import opd.domain.model.AppState;
import opd.domain.model.AuditAction;
import opd.domain.model.AuditEntry;
import opd.domain.model.QueueCategory;
import opd.domain.model.Visit;
import opd.domain.model.VisitStatus;

/**
 * 排队与接诊状态机。
 *
 * <p>候诊顺序采用固定四类循环：优先患者 → 普通患者 → 优先回诊 → 普通回诊，
 * 循环取各类队首，某一类为空跳过。已经出现在屏幕上的前两位是受保护的前缀：
 * 接诊位有人时屏幕第一位是 CALLED/IN_CONSULTATION、第二位是候诊队首（准备）；
 * 接诊位暂时无人时，候诊队首两位依次占据屏幕两个位置。新签到、召回、退回候诊
 * 以及屏幕下方的人工改级都不得挤掉已在屏幕上的患者。</p>
 *
 * <p>系统只有一个接诊位：同一时刻最多一人处于 CALLED 或 IN_CONSULTATION。
 * 接诊位被占用时，其他签到、召回、改级只改变候诊顺序，碰不到接诊位上的人。</p>
 */
public final class QueueEngine {
    private static final QueueCategory[] CYCLE = {
            QueueCategory.PRIORITY_FIRST,
            QueueCategory.STANDARD_FIRST,
            QueueCategory.PRIORITY_RETURN,
            QueueCategory.STANDARD_RETURN,
    };
    private enum OrderMode {
        PRESERVE,
        ENTRANT,
        RECOMPUTE
    }

    private QueueEngine() {
    }

    /**
     * 全部 WAITING 的规范候诊顺序：先把每类 WAITING 按 suffix 数值升序排成四条基础队，
     * 再从优先患者开始按固定四类循环取人。
     */
    public static List<String> waitingOrder(Collection<Visit> visits) {
        Objects.requireNonNull(visits, "visits");
        return roundRobinOrder(queuesByCategory(visits), 0);
    }

    /**
     * 固定四类循环：按 优患→普患→优回→普回 顺序每轮各类取一人；空类别跳过、不占位。
     * startIndex 表示从固定循环中的哪一个类别开始（新成员入队时延续锁定前缀的下一拍）。
     */
    public static List<String> roundRobinOrder(
            Map<QueueCategory, List<String>> queues,
            int startIndex
    ) {
        Objects.requireNonNull(queues, "queues");
        EnumMap<QueueCategory, Deque<String>> remaining =
                new EnumMap<>(QueueCategory.class);
        int total = 0;
        for (QueueCategory category : QueueCategory.values()) {
            List<String> source = Objects.requireNonNull(
                    queues.get(category), "缺少类别队列: " + category);
            Deque<String> copy = new ArrayDeque<>();
            for (String visitId : source) {
                Objects.requireNonNull(visitId, "队列不能包含 null");
                copy.addLast(visitId);
                total++;
            }
            remaining.put(category, copy);
        }
        int pointer = Math.floorMod(startIndex, CYCLE.length);
        List<String> result = new ArrayList<>(total);
        while (result.size() < total) {
            Deque<String> queue = remaining.get(CYCLE[pointer]);
            if (!queue.isEmpty()) {
                result.add(queue.removeFirst());
            }
            pointer = (pointer + 1) % CYCLE.length;
        }
        return List.copyOf(result);
    }

    /**
     * 四条基础类别队列：各自只含该类的 WAITING，并按 suffix 数值升序。
     * 这是排序的输入，不是最终面板顺序。
     */
    public static Map<QueueCategory, List<String>> queuesByCategory(
            Collection<Visit> visits
    ) {
        Objects.requireNonNull(visits, "visits");
        EnumMap<QueueCategory, List<Visit>> grouped =
                new EnumMap<>(QueueCategory.class);
        for (QueueCategory category : QueueCategory.values()) {
            grouped.put(category, new ArrayList<>());
        }
        for (Visit visit : visits) {
            if (visit.status() == VisitStatus.WAITING) {
                grouped.get(visit.category()).add(visit);
            }
        }
        EnumMap<QueueCategory, List<String>> queues =
                new EnumMap<>(QueueCategory.class);
        for (QueueCategory category : QueueCategory.values()) {
            List<Visit> members = grouped.get(category);
            members.sort(Comparator.comparingLong(Visit::suffix));
            queues.put(category, members.stream().map(Visit::id).toList());
        }
        return queues;
    }

    /**
     * 两级交替（ADR-006 现行排序）：先组内、再组间，所有子队都是“先手各取一人”。
     * 任一子队取空后跳过、不占位，另一子队余下者按其自身顺序接在后面。
     * 入参必须已是按 suffix 数值升序的四条基础类别队列。
     */
    public static List<String> interleavedOrder(
            Map<QueueCategory, List<String>> queues
    ) {
        Objects.requireNonNull(queues, "queues");
        for (QueueCategory category : QueueCategory.values()) {
            Objects.requireNonNull(queues.get(category), "缺少类别队列: " + category);
        }
        List<String> priorityTeam = interleave(
                queues.get(QueueCategory.PRIORITY_FIRST),
                queues.get(QueueCategory.PRIORITY_RETURN));
        List<String> standardTeam = interleave(
                queues.get(QueueCategory.STANDARD_FIRST),
                queues.get(QueueCategory.STANDARD_RETURN));
        return List.copyOf(interleave(priorityTeam, standardTeam));
    }

    /**
     * 读取旧 v2 快照时识别 ADR-002 落盘的顺序：它使用同样的两级交替取法，
     * 但当时的基础类别队列按进入先后 FIFO，因此需要按存盘时的队列顺序重算才能识别。
     * 现行排序一律走 {@link #interleavedOrder(Map)} 且输入来自 {@link #queuesByCategory(Collection)}。
     */
    public static List<String> legacyTwoLevelOrder(
            Map<QueueCategory, List<String>> queues
    ) {
        return interleavedOrder(queues);
    }

    /**
     * 从两队当前队首轮流各取一人；一队取空后，另一队余下者按原顺序接上。
     * 两级交替都复用这一取法：先组内交替，再让两个组的结果整体交替。
     */
    private static List<String> interleave(List<String> first, List<String> second) {
        List<String> result = new ArrayList<>(first.size() + second.size());
        int firstIndex = 0;
        int secondIndex = 0;
        while (firstIndex < first.size() || secondIndex < second.size()) {
            if (firstIndex < first.size()) {
                result.add(first.get(firstIndex++));
            }
            if (secondIndex < second.size()) {
                result.add(second.get(secondIndex++));
            }
        }
        return result;
    }

    /**
     * 读取旧 v2 快照时识别 ADR-005 落盘的顺序：当时把全部 WAITING 直接按 suffix
     * 数值升序作为最终队列。只用于旧快照内存归一，现行排序与不变量不得调用。
     */
    public static List<String> legacyWholePanelSuffixOrder(Collection<Visit> visits) {
        Objects.requireNonNull(visits, "visits");
        return visits.stream()
                .filter(visit -> visit.status() == VisitStatus.WAITING)
                .sorted(Comparator.comparingLong(Visit::suffix))
                .map(Visit::id)
                .toList();
    }

    /**
     * ADR-002 之前落盘的 v2 快照曾按平铺四拍保存派生 {@code finalOrder}。
     * 这里只保留对旧算法结果的识别能力，供读取旧快照时无损归一；当前排序绝不能调用。
     */
    public static List<String> legacyFourBeatOrder(Map<QueueCategory, List<String>> queues) {
        return roundRobinOrder(queues, 0);
    }

    /** finalOrder 必须恰好包含全部 WAITING 且不重复；顺序本身允许由历史操作形成。 */
    public static boolean isFinalOrderMembershipValid(
            Collection<Visit> visits,
            List<String> finalOrder
    ) {
        Objects.requireNonNull(visits, "visits");
        Objects.requireNonNull(finalOrder, "finalOrder");
        java.util.Set<String> waiting = new java.util.HashSet<>();
        for (Visit visit : visits) {
            if (visit.status() == VisitStatus.WAITING) {
                waiting.add(visit.id());
            }
        }
        return finalOrder.size() == waiting.size()
                && new java.util.HashSet<>(finalOrder).size() == finalOrder.size()
                && waiting.containsAll(finalOrder);
    }

    /** 接诊位是否已被“已叫号”或“就诊中”占用。 */
    public static boolean consultationSlotBusy(AppState state) {
        Objects.requireNonNull(state, "state");
        for (Visit visit : state.visits()) {
            if (visit.status().inConsultationSlot()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 是否已经开始过第一次呼叫。未呼叫前屏幕为空、全员只显示等候；
     * 第一次呼叫后，屏幕第二位（以及候诊位空档时的屏幕前两位）才显示准备。
     */
    public static boolean hasCallingStarted(AppState state) {
        Objects.requireNonNull(state, "state");
        for (Visit visit : state.visits()) {
            if (visit.calledAt() != null || visit.status().inConsultationSlot()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 当前屏幕上的候诊者（按 finalOrder 顺序）。接诊位有人时只保护候诊队首一人；
     * 接诊位空着时，候诊队首两位都在屏幕上（等叫号的第一位与补位的第二位）。
     */
    public static List<String> screenWaitingIds(AppState state) {
        Objects.requireNonNull(state, "state");
        if (!hasCallingStarted(state) || state.finalOrder().isEmpty()) {
            return List.of();
        }
        int count = consultationSlotBusy(state) ? 1 : 2;
        int end = Math.min(count, state.finalOrder().size());
        return List.copyOf(state.finalOrder().subList(0, end));
    }

    /** 是否已经上屏幕：接诊位上的 CALLED/IN_CONSULTATION，或屏幕上的候诊者（准备）。 */
    public static boolean isOnScreen(AppState state, Visit visit) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(visit, "visit");
        return visit.status().inConsultationSlot()
                || (visit.status() == VisitStatus.WAITING
                && screenWaitingIds(state).contains(visit.id()));
    }

    /**
     * 当前快照下该就诊可执行的动作投影。CALL 还依赖“诊室空闲且是候诊顺序首位”，
     * 因此必须由整份状态推导，不能只由 Visit 自身状态推导。
     */
    public static List<AllowedAction> allowedActions(AppState state, Visit visit) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(visit, "visit");
        return switch (visit.status()) {
            case PENDING_CHECK_IN -> List.of(AllowedAction.CHECK_IN, AllowedAction.CANCEL);
            case WAITING -> waitingActions(state, visit);
            case CALLED -> List.of(
                    AllowedAction.START_CONSULTATION,
                    AllowedAction.NO_SHOW,
                    AllowedAction.RE_CALL,
                    AllowedAction.REQUEUE,
                    AllowedAction.HOLD,
                    AllowedAction.CANCEL);
            case IN_CONSULTATION -> List.of(AllowedAction.COMPLETE, AllowedAction.HOLD);
            case SUSPENDED -> List.of(AllowedAction.RECALL, AllowedAction.CANCEL);
            case ABSENT -> List.of(AllowedAction.REQUEUE, AllowedAction.CANCEL);
            case COMPLETED, CANCELLED -> List.of();
        };
    }

    private static List<AllowedAction> waitingActions(AppState state, Visit visit) {
        List<AllowedAction> actions = new ArrayList<>();
        if (canCall(state, visit)) {
            actions.add(AllowedAction.CALL);
        }
        actions.add(AllowedAction.HOLD);
        if (!isOnScreen(state, visit)) {
            actions.add(AllowedAction.CHANGE_PRIORITY);
            if (visit.manualPriorityOverride() != null) {
                actions.add(AllowedAction.RESTORE_AUTO);
            }
        }
        actions.add(AllowedAction.CANCEL);
        return List.copyOf(actions);
    }

    public static boolean canCall(AppState state, Visit visit) {
        return visit.status() == VisitStatus.WAITING
                && !consultationSlotBusy(state)
                && !state.finalOrder().isEmpty()
                && state.finalOrder().get(0).equals(visit.id());
    }

    public static AppState checkIn(AppState state, String visitId) {
        Objects.requireNonNull(state, "state");
        Visit before = requireVisit(state, visitId);
        requireStatus(before, VisitStatus.PENDING_CHECK_IN, "签到");

        Map<String, Visit> visits = indexVisits(state.visits());
        visits.put(visitId, copyVisit(
                before,
                VisitStatus.WAITING,
                before.manualPriorityOverride(),
                state.clock().now(),
                before.heldAt(),
                before.calledAt(),
                before.actualStartAt(),
                before.completedAt(),
                before.cancelledAt()));
        return finish(state, AuditAction.CHECK_IN, visitId, visits, null, OrderMode.ENTRANT);
    }

    public static AppState hold(AppState state, String visitId) {
        Objects.requireNonNull(state, "state");
        Visit before = requireVisit(state, visitId);
        if (before.status() != VisitStatus.WAITING
                && !before.status().inConsultationSlot()) {
            throw new OpdException(
                    OpdError.ACTION_NOT_ALLOWED,
                    "当前状态不允许挂起: " + before.status());
        }

        Map<String, Visit> visits = indexVisits(state.visits());
        visits.put(visitId, copyVisit(
                before,
                VisitStatus.SUSPENDED,
                before.manualPriorityOverride(),
                before.checkedInAt(),
                state.clock().now(),
                before.calledAt(),
                before.actualStartAt(),
                before.completedAt(),
                before.cancelledAt()));
        // 挂起成功后整条候诊队列要按现行四类循环规则重新派生；已上屏的候诊者仍作为受保护前缀。
        return finish(state, AuditAction.HOLD, visitId, visits, null, OrderMode.ENTRANT);
    }

    public static AppState recall(AppState state, String visitId) {
        Objects.requireNonNull(state, "state");
        Visit before = requireVisit(state, visitId);
        requireStatus(before, VisitStatus.SUSPENDED, "召回");

        Map<String, Visit> visits = indexVisits(state.visits());
        visits.put(visitId, copyVisit(
                before,
                VisitStatus.WAITING,
                before.manualPriorityOverride(),
                before.checkedInAt(),
                before.heldAt(),
                before.calledAt(),
                before.actualStartAt(),
                before.completedAt(),
                before.cancelledAt()));
        return finish(state, AuditAction.RECALL, visitId, visits, null, OrderMode.ENTRANT);
    }

    public static AppState changePriority(
            AppState state,
            String visitId,
            boolean priority,
            String reason
    ) {
        Objects.requireNonNull(state, "state");
        Visit before = requireVisit(state, visitId);
        requireStatus(before, VisitStatus.WAITING, "改优先");
        if (isOnScreen(state, before)) {
            throw new OpdException(
                    OpdError.ACTION_NOT_ALLOWED,
                    "已上屏幕的患者不能改变优先状态");
        }
        String normalizedReason = requireReason(reason);
        if (before.effectivePriority() == priority) {
            throw new OpdException(OpdError.PRIORITY_UNCHANGED, "目标优先状态与当前相同");
        }

        Map<String, Visit> visits = indexVisits(state.visits());
        visits.put(visitId, copyVisit(
                before,
                VisitStatus.WAITING,
                priority,
                before.checkedInAt(),
                before.heldAt(),
                before.calledAt(),
                before.actualStartAt(),
                before.completedAt(),
                before.cancelledAt()));
        return finish(state, AuditAction.CHANGE_PRIORITY, visitId, visits,
                normalizedReason, OrderMode.RECOMPUTE);
    }

    public static AppState restoreAuto(AppState state, String visitId, String reason) {
        Objects.requireNonNull(state, "state");
        Visit before = requireVisit(state, visitId);
        requireStatus(before, VisitStatus.WAITING, "恢复自动");
        if (isOnScreen(state, before)) {
            throw new OpdException(
                    OpdError.ACTION_NOT_ALLOWED,
                    "已上屏幕的患者不能改变优先状态");
        }
        if (before.manualPriorityOverride() == null) {
            throw new OpdException(OpdError.NO_MANUAL_OVERRIDE, "当前没有人工优先覆盖");
        }
        String normalizedReason = requireReason(reason);

        Map<String, Visit> visits = indexVisits(state.visits());
        visits.put(visitId, copyVisit(
                before,
                VisitStatus.WAITING,
                null,
                before.checkedInAt(),
                before.heldAt(),
                before.calledAt(),
                before.actualStartAt(),
                before.completedAt(),
                before.cancelledAt()));
        return finish(state, AuditAction.RESTORE_AUTO, visitId, visits,
                normalizedReason, OrderMode.RECOMPUTE);
    }

    /** 叫号：仅当接诊位空闲且该就诊是候诊顺序第一位；离开候诊队，占用接诊位。 */
    public static AppState call(AppState state, String visitId) {
        Objects.requireNonNull(state, "state");
        Visit before = requireVisit(state, visitId);
        requireStatus(before, VisitStatus.WAITING, "叫号");
        if (consultationSlotBusy(state)) {
            throw new OpdException(
                    OpdError.ACTION_NOT_ALLOWED,
                    "诊室正忙：请先开始接诊、过号或退回当前已叫号患者");
        }
        if (state.finalOrder().isEmpty() || !state.finalOrder().get(0).equals(visitId)) {
            throw new OpdException(OpdError.ACTION_NOT_ALLOWED, "只能叫候诊顺序第一位");
        }

        Map<String, Visit> visits = indexVisits(state.visits());
        visits.put(visitId, copyVisit(
                before,
                VisitStatus.CALLED,
                before.manualPriorityOverride(),
                before.checkedInAt(),
                before.heldAt(),
                state.clock().now(),
                before.actualStartAt(),
                before.completedAt(),
                before.cancelledAt()));
        return finish(state, AuditAction.CALL, visitId, visits, null, OrderMode.PRESERVE);
    }

    /** 重呼：仍处于已叫号的患者再次呼叫，不改变状态与接诊位。 */
    public static AppState reCall(AppState state, String visitId) {
        Objects.requireNonNull(state, "state");
        Visit before = requireVisit(state, visitId);
        requireStatus(before, VisitStatus.CALLED, "重呼");
        Map<String, Visit> visits = indexVisits(state.visits());
        visits.put(visitId, copyVisit(
                before,
                VisitStatus.CALLED,
                before.manualPriorityOverride(),
                before.checkedInAt(),
                before.heldAt(),
                state.clock().now(),
                before.actualStartAt(),
                before.completedAt(),
                before.cancelledAt()));
        return finish(state, AuditAction.RE_CALL, visitId, visits, null, OrderMode.PRESERVE);
    }

    /** 开始接诊：只有已叫号者可开始，同时写入唯一的实际接诊开始时刻。 */
    public static AppState startConsultation(AppState state, String visitId) {
        Objects.requireNonNull(state, "state");
        Visit before = requireVisit(state, visitId);
        requireStatus(before, VisitStatus.CALLED, "开始接诊");
        // 从就诊中挂起并召回、重新呼叫后再次开始接诊时，保留第一次写入的实际开始时刻。
        ZonedDateTime actualStartAt = before.actualStartAt() != null
                ? before.actualStartAt()
                : state.clock().now();
        Map<String, Visit> visits = indexVisits(state.visits());
        visits.put(visitId, copyVisit(
                before,
                VisitStatus.IN_CONSULTATION,
                before.manualPriorityOverride(),
                before.checkedInAt(),
                before.heldAt(),
                before.calledAt(),
                actualStartAt,
                before.completedAt(),
                before.cancelledAt()));
        return finish(state, AuditAction.START_CONSULTATION, visitId, visits, null,
                OrderMode.PRESERVE);
    }

    /** 过号：已叫号者未到，释放接诊位；不写 actualStartAt。 */
    public static AppState noShow(AppState state, String visitId) {
        Objects.requireNonNull(state, "state");
        Visit before = requireVisit(state, visitId);
        requireStatus(before, VisitStatus.CALLED, "过号");
        Map<String, Visit> visits = indexVisits(state.visits());
        visits.put(visitId, copyVisit(
                before,
                VisitStatus.ABSENT,
                before.manualPriorityOverride(),
                before.checkedInAt(),
                before.heldAt(),
                before.calledAt(),
                before.actualStartAt(),
                before.completedAt(),
                before.cancelledAt()));
        return finish(state, AuditAction.NO_SHOW, visitId, visits, null, OrderMode.PRESERVE);
    }

    /** 退回候诊 / 过号后恢复候诊：回到所属类别并按 suffix 数值升序落位，保留号、资格与人工覆盖。 */
    public static AppState requeue(AppState state, String visitId) {
        Objects.requireNonNull(state, "state");
        Visit before = requireVisit(state, visitId);
        if (before.status() != VisitStatus.CALLED && before.status() != VisitStatus.ABSENT) {
            throw new OpdException(
                    OpdError.ACTION_NOT_ALLOWED,
                    "只有已叫号或已过号的就诊可以恢复候诊: " + before.status());
        }
        if (before.actualStartAt() != null) {
            throw new OpdException(OpdError.ACTION_NOT_ALLOWED, "已经开始接诊的就诊不能恢复候诊");
        }
        Map<String, Visit> visits = indexVisits(state.visits());
        visits.put(visitId, copyVisit(
                before,
                VisitStatus.WAITING,
                before.manualPriorityOverride(),
                before.checkedInAt(),
                before.heldAt(),
                before.calledAt(),
                before.actualStartAt(),
                before.completedAt(),
                before.cancelledAt()));
        return finish(state, AuditAction.REQUEUE, visitId, visits, null, OrderMode.ENTRANT);
    }

    /**
     * 退号：未开始接诊的任意状态可退号，原因必填。终态 CANCELLED 释放活动挂号限制；
     * 后缀不回收、不复用，实际接诊开始时间保持为空。
     */
    public static AppState cancel(AppState state, String visitId, String reason) {
        Objects.requireNonNull(state, "state");
        Visit before = requireVisit(state, visitId);
        VisitStatus status = before.status();
        boolean cancellable = status == VisitStatus.PENDING_CHECK_IN
                || status == VisitStatus.WAITING
                || status == VisitStatus.CALLED
                || status == VisitStatus.SUSPENDED
                || status == VisitStatus.ABSENT;
        if (!cancellable) {
            throw new OpdException(
                    OpdError.ACTION_NOT_ALLOWED,
                    "当前状态不允许退号: " + status);
        }
        String normalizedReason = requireReason(reason);
        Map<String, Visit> visits = indexVisits(state.visits());
        visits.put(visitId, copyVisit(
                before,
                VisitStatus.CANCELLED,
                before.manualPriorityOverride(),
                before.checkedInAt(),
                before.heldAt(),
                before.calledAt(),
                before.actualStartAt(),
                before.completedAt(),
                state.clock().now()));
        return finish(state, AuditAction.CANCEL, visitId, visits, normalizedReason,
                OrderMode.PRESERVE);
    }

    public static AppState complete(AppState state, String visitId) {
        Objects.requireNonNull(state, "state");
        Visit before = requireVisit(state, visitId);
        requireStatus(before, VisitStatus.IN_CONSULTATION, "完成当前");

        Map<String, Visit> visits = indexVisits(state.visits());
        visits.put(visitId, copyVisit(
                before,
                VisitStatus.COMPLETED,
                before.manualPriorityOverride(),
                before.checkedInAt(),
                before.heldAt(),
                before.calledAt(),
                before.actualStartAt(),
                state.clock().now(),
                before.cancelledAt()));
        return finish(state, AuditAction.COMPLETE, visitId, visits, null, OrderMode.PRESERVE);
    }

    private static AppState finish(
            AppState original,
            AuditAction action,
            String visitId,
            Map<String, Visit> visits,
            String reason,
            OrderMode orderMode
    ) {
        Map<QueueCategory, List<String>> queues = queuesByCategory(visits.values());
        List<String> finalOrder = nextFinalOrder(original, visits.values(), queues, orderMode);
        Visit before = findVisit(original, visitId);
        Visit after = visits.get(visitId);
        AuditEntry entry = new AuditEntry(
                original.audit().size() + 1L,
                original.clock().now(),
                original.operator(),
                action,
                visitId,
                Numbering.displayNumber(before.suffix(), before.category()),
                Numbering.displayNumber(after.suffix(), after.category()),
                before.category(),
                after.category(),
                before.status(),
                after.status(),
                reason,
                queueOf(original.queues(), visitId),
                queueOf(queues, visitId));
        List<AuditEntry> audit = new ArrayList<>(original.audit());
        audit.add(entry);

        return original.withData(
                original.nextSuffix(),
                original.patients(),
                List.copyOf(visits.values()),
                queues,
                finalOrder,
                audit);
    }

    private static List<String> nextFinalOrder(
            AppState original,
            Collection<Visit> visits,
            Map<QueueCategory, List<String>> queues,
            OrderMode mode
    ) {
        return switch (mode) {
            // 人工改级仍在屏幕下方重排：已上屏幕的前两位不能被挤掉。
            case RECOMPUTE, ENTRANT -> entrantOrder(original, visits, queues);
            case PRESERVE -> preservedOrder(original.finalOrder(), visits);
        };
    }

    /**
     * 保留原状态中仍在屏幕上的候诊者作为前缀（接诊位有人时一人，接诊位空时两人），
     * 其余成员从“锁定前缀最后一类的下一拍”开始按固定四类循环重排。新签到/召回/
     * 退回候诊以及屏幕下方的人工改级都不能改变这个受保护前缀。
     */
    private static List<String> entrantOrder(
            AppState original,
            Collection<Visit> visits,
            Map<QueueCategory, List<String>> queues
    ) {
        Map<String, Visit> byId = indexVisits(List.copyOf(visits));
        List<String> prefix = new ArrayList<>();
        for (String id : screenWaitingIds(original)) {
            Visit visit = byId.get(id);
            if (visit != null && visit.status() == VisitStatus.WAITING) {
                prefix.add(id);
            }
        }
        if (prefix.isEmpty()) {
            return roundRobinOrder(queues, 0);
        }
        Map<QueueCategory, List<String>> remaining =
                new EnumMap<>(QueueCategory.class);
        for (QueueCategory category : QueueCategory.values()) {
            List<String> copy = new ArrayList<>(queues.get(category));
            copy.removeAll(prefix);
            remaining.put(category, copy);
        }
        Visit last = byId.get(prefix.get(prefix.size() - 1));
        int next = categoryIndex(last.category()) + 1;
        List<String> result = new ArrayList<>(byId.size());
        result.addAll(prefix);
        result.addAll(roundRobinOrder(remaining, next));
        return List.copyOf(result);
    }

    /** 只移除离开候诊的人、保留其余人的既有相对顺序；正常状态下不会出现未入列的新成员。 */
    private static List<String> preservedOrder(
            List<String> previousOrder,
            Collection<Visit> visits
    ) {
        Map<String, Visit> byId = indexVisits(List.copyOf(visits));
        List<String> result = new ArrayList<>();
        for (String id : previousOrder) {
            Visit visit = byId.get(id);
            if (visit != null && visit.status() == VisitStatus.WAITING) {
                result.add(id);
            }
        }
        for (Visit visit : visits) {
            if (visit.status() == VisitStatus.WAITING && !result.contains(visit.id())) {
                result.add(visit.id());
            }
        }
        return List.copyOf(result);
    }

    private static int categoryIndex(QueueCategory category) {
        for (int index = 0; index < CYCLE.length; index++) {
            if (CYCLE[index] == category) {
                return index;
            }
        }
        throw new IllegalArgumentException("未知队列类别: " + category);
    }

    private static Visit requireVisit(AppState state, String visitId) {
        return findVisit(state, visitId);
    }

    private static Visit findVisit(AppState state, String visitId) {
        if (visitId != null) {
            for (Visit visit : state.visits()) {
                if (visit.id().equals(visitId)) {
                    return visit;
                }
            }
        }
        throw new OpdException(OpdError.VISIT_NOT_FOUND, "未找到就诊: " + visitId);
    }

    private static void requireStatus(Visit visit, VisitStatus expected, String action) {
        if (visit.status() != expected) {
            throw new OpdException(
                    OpdError.ACTION_NOT_ALLOWED,
                    "当前状态不允许" + action + ": " + visit.status());
        }
    }

    private static String requireReason(String reason) {
        if (reason == null) {
            throw new OpdException(OpdError.REASON_REQUIRED, "必须填写操作原因", "reason");
        }
        String normalized = stripWhitespace(reason);
        if (normalized.isEmpty()) {
            throw new OpdException(OpdError.REASON_REQUIRED, "必须填写操作原因", "reason");
        }
        return normalized;
    }

    private static String stripWhitespace(String value) {
        int start = 0;
        int end = value.length();
        while (start < end) {
            int codePoint = value.codePointAt(start);
            if (!Character.isWhitespace(codePoint) && !Character.isSpaceChar(codePoint)) {
                break;
            }
            start += Character.charCount(codePoint);
        }
        while (end > start) {
            int codePoint = value.codePointBefore(end);
            if (!Character.isWhitespace(codePoint) && !Character.isSpaceChar(codePoint)) {
                break;
            }
            end -= Character.charCount(codePoint);
        }
        return value.substring(start, end);
    }

    private static Map<String, Visit> indexVisits(List<Visit> source) {
        Map<String, Visit> indexed = new LinkedHashMap<>();
        for (Visit visit : source) {
            indexed.put(visit.id(), visit);
        }
        return indexed;
    }

    private static QueueCategory queueOf(
            Map<QueueCategory, List<String>> queues,
            String visitId
    ) {
        for (QueueCategory category : QueueCategory.values()) {
            if (queues.get(category).contains(visitId)) {
                return category;
            }
        }
        return null;
    }

    private static Visit copyVisit(
            Visit source,
            VisitStatus status,
            Boolean manualPriorityOverride,
            ZonedDateTime checkedInAt,
            ZonedDateTime heldAt,
            ZonedDateTime calledAt,
            ZonedDateTime actualStartAt,
            ZonedDateTime completedAt,
            ZonedDateTime cancelledAt
    ) {
        return new Visit(
                source.id(),
                source.patientId(),
                source.suffix(),
                source.autoPriority(),
                manualPriorityOverride,
                source.autoReturn(),
                status,
                source.registeredAt(),
                source.plannedAt(),
                checkedInAt,
                heldAt,
                calledAt,
                actualStartAt,
                completedAt,
                cancelledAt);
    }
}
