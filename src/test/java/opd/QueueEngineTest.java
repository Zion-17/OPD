package opd;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import opd.domain.model.AllowedAction;
import opd.domain.model.AppState;
import opd.domain.model.QueueCategory;
import opd.domain.model.Visit;
import opd.domain.model.VisitStatus;
import opd.domain.model.VirtualClock;
import opd.domain.rules.DemoFixture;
import opd.domain.rules.InvariantChecker;
import opd.domain.rules.Numbering;
import opd.domain.rules.QueueEngine;

final class QueueEngineTest {
    private final TestKit t = new TestKit();

    public static void main(String[] args) {
        new QueueEngineTest().run();
    }

    private void run() {
        fixedExampleUsesTwoLevelAlternationOverSuffixSortedBaseQueues();
        callingAdvancesThroughExistingOrderWithoutRestartingCycle();
        interleavedOrderMatchesWorkbookWhenSubQueuesDrain();
        interleavedOrderHandlesEmptyAndUnbalancedQueues();
        baseQueuesSortByNumericSuffixNotInputOrder();
        holdThenRecallReturnsToCategoryBySuffix();
        calledOrAbsentReturnRecomputesInterleaving();
        priorityChangesMoveBetweenBaseQueuesAndRecomputeOrder();
        onlyFirstOfFinalOrderCanBeCalledWhenSlotIsFree();
        screenPrefixGuardFrozenPriorityAndRefill();
        invariantCheckerRejectsAnyOrderOtherThanTwoLevelResult();
        legacyOrderIdentifiersRemainAvailableForMigration();
        System.out.println("PASS QueueEngineTest: " + t.checks() + " checks");
    }

    private void fixedExampleUsesTwoLevelAlternationOverSuffixSortedBaseQueues() {
        AppState initial = DemoFixture.example();
        t.equal(ex(13, 5, 9, 1, 14, 6, 10, 2, 15, 7, 11, 3, 16, 8, 12, 4),
                initial.finalOrder(),
                "固定示例按 Excel 两级交替：优先患者先手、普通患者先手、优先队先手");
        t.equal(ex(1, 2, 3, 4), initial.queues().get(QueueCategory.STANDARD_RETURN),
                "普通回诊基础队列按后缀升序 1..4");
        t.equal(ex(5, 6, 7, 8), initial.queues().get(QueueCategory.STANDARD_FIRST),
                "普通患者基础队列按后缀升序 5..8");
        t.equal(ex(9, 10, 11, 12), initial.queues().get(QueueCategory.PRIORITY_RETURN),
                "优先回诊基础队列按后缀升序 9..12");
        t.equal(ex(13, 14, 15, 16), initial.queues().get(QueueCategory.PRIORITY_FIRST),
                "优先患者基础队列按后缀升序 13..16");
        Visit first = visit(initial, initial.finalOrder().get(0));
        t.equal("1013", Numbering.displayNumber(first.suffix(), first.category()),
                "固定示例的最终队列首位是优先患者 1013，而非全局最小后缀 4001");
        t.check(!initial.finalOrder().equals(
                        QueueEngine.legacyWholePanelSuffixOrder(initial.visits())),
                "最终面板不是全部 WAITING 的全局 suffix 升序");

        List<Visit> reversed = new ArrayList<>(initial.visits());
        Collections.reverse(reversed);
        t.equal(initial.finalOrder(), QueueEngine.waitingOrder(reversed),
                "最终顺序不依赖 visits 的存储顺序");
        t.equal(initial.queues(), QueueEngine.queuesByCategory(reversed),
                "四类基础队列只依赖 WAITING 类别与 suffix 数值");
    }

    private void interleavedOrderMatchesWorkbookWhenSubQueuesDrain() {
        Map<QueueCategory, List<String>> queues = customQueues(
                List.of("A1", "A2", "A3"),
                List.of("C1"),
                List.of("B1", "B2"),
                List.of("D1", "D2", "D3", "D4"));
        t.equal(List.of("A1", "B1", "C1", "D1", "A2", "B2", "A3", "D2", "D3", "D4"),
                QueueEngine.interleavedOrder(queues),
                "优先患者 3、优先回诊 1、普通患者 2、普通回诊 4：先组内交替再组间交替，取空后余下顺延");
        t.equal(List.of("A1", "B1", "C1", "D1", "A2", "B2", "D2", "A3", "D3", "D4"),
                QueueEngine.legacyFourBeatOrder(queues),
                "同一不均衡队形下旧四类平铺四拍结果不同，仅用于识别旧快照");
    }

    private void callingAdvancesThroughExistingOrderWithoutRestartingCycle() {
        AppState state = DemoFixture.example();
        List<String> calledNumbers = new ArrayList<>();
        for (int count = 0; count < 5; count++) {
            String head = state.finalOrder().get(0);
            Visit visit = visit(state, head);
            calledNumbers.add(Numbering.displayNumber(visit.suffix(), visit.category()));
            state = QueueEngine.call(state, head);
            state = QueueEngine.startConsultation(state, head);
            state = QueueEngine.complete(state, head);
        }
        t.equal(List.of("1013", "3005", "2009", "4001", "1014"), calledNumbers,
                "连续叫号沿既有最终队列依次推进：优患→普患→优回→普回→优患，不反复从优先类重抽");
        t.equal(ex(6, 10, 2, 15, 7, 11, 3, 16, 8, 12, 4), state.finalOrder(),
                "每次叫号只移除本人，其余候诊者顺序保持不变");
        InvariantChecker.requireValid(state);
    }

    private void interleavedOrderHandlesEmptyAndUnbalancedQueues() {
        t.equal(List.of("A1", "B1", "C1", "B2", "C2"),
                QueueEngine.interleavedOrder(customQueues(
                        List.of("A1"), List.of("C1", "C2"),
                        List.of("B1", "B2"), List.of())),
                "优先队先耗尽后，普通队余下者按自身顺序接在最终面板末尾");
        t.equal(List.of("B1", "D1", "B2", "B3"),
                QueueEngine.interleavedOrder(customQueues(
                        List.of(), List.of(),
                        List.of("B1", "B2", "B3"), List.of("D1"))),
                "优先队为空时最终面板就是普通队；普通回诊取空后普通患者余下顺延");
        t.equal(List.of("C1", "B1", "C2", "D1", "D2"),
                QueueEngine.interleavedOrder(customQueues(
                        List.of(), List.of("C1", "C2"),
                        List.of("B1"), List.of("D1", "D2"))),
                "优先患者为空时由优先回诊顶上优先队，仍与普通队交替");
        t.equal(List.of("D1", "D2"),
                QueueEngine.interleavedOrder(customQueues(
                        List.of(), List.of(), List.of(), List.of("D1", "D2"))),
                "只剩普通回诊时按其基础队列 suffix 顺序输出");
    }

    private void baseQueuesSortByNumericSuffixNotInputOrder() {
        Visit large = waitingVisit("large", 1000, false, false);
        Visit nineNineNine = waitingVisit("nine-nine-nine", 999, false, false);
        Visit small = waitingVisit("small", 5, true, false);
        Visit ten = waitingVisit("ten", 10, true, false);
        List<Visit> shuffled = List.of(large, ten, nineNineNine, small);
        t.equal(List.of("small", "nine-nine-nine", "ten", "large"),
                QueueEngine.waitingOrder(shuffled),
                "基础队列按整数 suffix 升序（999 在 1000 前），再两级交替");
        t.equal(List.of("nine-nine-nine", "large"),
                QueueEngine.queuesByCategory(shuffled).get(QueueCategory.STANDARD_FIRST),
                "普通患者基础队内 999 排在 1000 前，不做字符串比较");
        t.equal(List.of("small", "ten"),
                QueueEngine.queuesByCategory(shuffled).get(QueueCategory.PRIORITY_FIRST),
                "优先患者基础队内按 suffix 5、10 升序");
    }

    private void holdThenRecallReturnsToCategoryBySuffix() {
        AppState initial = DemoFixture.example();
        AppState held = QueueEngine.hold(initial, "v-example-01");

        t.equal(DemoFixture.example(), initial, "hold 不改原 AppState");
        t.equal(VisitStatus.SUSPENDED, visit(held, "v-example-01").status(),
                "hold 目标状态转为已挂起");
        t.equal(ex(2, 3, 4), held.queues().get(QueueCategory.STANDARD_RETURN),
                "挂起只从所属基础队列移除目标，其余仍按 suffix 升序");
        t.equal(ex(13, 5, 9, 2, 14, 6, 10, 3, 15, 7, 11, 4, 16, 8, 12),
                held.finalOrder(),
                "挂起 4001 后整条候诊队列按固定四类循环重新派生，4002 进入普通回诊轮转");
        t.equal(initial.revision(), held.revision(), "领域引擎不自行改 revision");
        t.equal(initial.nextSuffix(), held.nextSuffix(), "挂起不改统一后缀计数器");
        t.equal(initial.patients(), held.patients(), "挂起不改患者集合");
        t.equal(initial.audit().size() + 1, held.audit().size(),
                "挂起只追加一条审计");
        InvariantChecker.requireValid(held);

        AppState recalled = QueueEngine.recall(held, "v-example-01");
        t.equal(ex(1, 2, 3, 4), recalled.queues().get(QueueCategory.STANDARD_RETURN),
                "召回按 suffix 1 插入普通回诊基础队首位，不接队尾");
        t.equal(initial.finalOrder(), recalled.finalOrder(),
                "召回后重新交替恢复挂起前的最终顺序");
        t.equal(VisitStatus.WAITING, visit(recalled, "v-example-01").status(),
                "召回后恢复为候诊而非直接叫号或就诊中");
        InvariantChecker.requireValid(recalled);

        AppState heldMiddle = QueueEngine.hold(initial, "v-example-09");
        t.equal(ex(10, 11, 12),
                heldMiddle.queues().get(QueueCategory.PRIORITY_RETURN),
                "挂起优先回诊队首 2009 只影响该基础队列");
        t.equal(ex(13, 5, 10, 1, 14, 6, 11, 2, 15, 7, 12, 3, 16, 8, 4),
                heldMiddle.finalOrder(),
                "挂起 2009 后整条候诊队列按固定四类循环重新派生，2010 进入优先回诊轮转");
        AppState recalledMiddle = QueueEngine.recall(heldMiddle, "v-example-09");
        t.equal(initial.finalOrder(), recalledMiddle.finalOrder(),
                "优先回诊 2009 召回后按 suffix 9 回到基础队首位，最终顺序恢复");
        InvariantChecker.requireValid(recalledMiddle);

        AppState heldHead = QueueEngine.hold(initial, "v-example-13");
        t.equal(ex(14, 5, 9, 1, 15, 6, 10, 2, 16, 7, 11, 3, 8, 12, 4),
                heldHead.finalOrder(),
                "挂起最终队首 1013 后，整条候诊队列按四类循环从优先患者 1014 重新派生");
        AppState recalledHead = QueueEngine.recall(heldHead, "v-example-13");
        t.equal(initial.finalOrder(),
                recalledHead.finalOrder(),
                "尚未第一次呼叫时屏幕为空，1013 召回按原四类循环回到队首");
        InvariantChecker.requireValid(recalledHead);
    }

    private void calledOrAbsentReturnRecomputesInterleaving() {
        AppState initial = DemoFixture.example();
        AppState called = QueueEngine.call(initial, "v-example-13");
        t.equal(VisitStatus.CALLED, visit(called, "v-example-13").status(),
                "最终队列首位 1013 叫号后为已叫号并离开候诊面板");
        t.equal(ex(5, 9, 1, 14, 6, 10, 2, 15, 7, 11, 3, 16, 8, 12, 4),
                called.finalOrder(),
                "叫号 1013 后原第二位 3005 成为队首，不重新从优先类抽人");

        AppState fromCalled = QueueEngine.requeue(called, "v-example-13");
        t.equal(ex(5, 9, 1, 13, 6, 10, 2, 14, 7, 11, 3, 15, 8, 12, 4, 16),
                fromCalled.finalOrder(),
                "已叫号退回候诊不得挤掉锁定前两位，排到其后并延续循环");
        t.equal(ex(13, 14, 15, 16),
                fromCalled.queues().get(QueueCategory.PRIORITY_FIRST),
                "退回候诊进入所属基础队列并按 suffix 升序，不接队尾");
        InvariantChecker.requireValid(fromCalled);

        AppState absent = QueueEngine.noShow(called, "v-example-13");
        t.equal(VisitStatus.ABSENT, visit(absent, "v-example-13").status(),
                "已叫号可过号并释放接诊位");
        AppState fromAbsent = QueueEngine.requeue(absent, "v-example-13");
        t.equal(ex(5, 9, 1, 13, 6, 10, 2, 14, 7, 11, 3, 15, 8, 12, 4, 16),
                fromAbsent.finalOrder(),
                "过号后恢复候诊同样受前两位锁定约束");
        InvariantChecker.requireValid(fromAbsent);
    }

    private void priorityChangesMoveBetweenBaseQueuesAndRecomputeOrder() {
        AppState initial = DemoFixture.example();
        AppState downgraded = QueueEngine.changePriority(
                initial, "v-example-10", false, "人工降级");
        Visit down = visit(downgraded, "v-example-10");
        t.equal(QueueCategory.STANDARD_RETURN, down.category(),
                "优先回诊降级且仍为回诊，进入普通回诊类别");
        t.equal("4010", Numbering.displayNumber(down.suffix(), down.category()),
                "降级只换前缀 2→4，后缀保持 10");
        t.equal(ex(1, 2, 3, 4, 10),
                downgraded.queues().get(QueueCategory.STANDARD_RETURN),
                "降级者按 suffix 10 进入普通回诊基础队（此处为队尾）");
        t.equal(ex(9, 11, 12),
                downgraded.queues().get(QueueCategory.PRIORITY_RETURN),
                "原优先回诊基础队移除 10 后仍按 suffix 升序");
        t.equal(ex(13, 5, 9, 1, 14, 6, 11, 2, 15, 7, 12, 3, 16, 8, 4, 10),
                downgraded.finalOrder(),
                "降级改变基础队列成员，最终面板按两级交替重算，4010 到末尾");
        InvariantChecker.requireValid(downgraded);

        AppState upgraded = QueueEngine.changePriority(
                initial, "v-example-06", true, "人工升级");
        Visit up = visit(upgraded, "v-example-06");
        t.equal(QueueCategory.PRIORITY_FIRST, up.category(),
                "普通患者升级且非回诊，进入优先患者类别");
        t.equal("1006", Numbering.displayNumber(up.suffix(), up.category()),
                "升级只换前缀 3→1，后缀保持 6");
        t.equal(ex(6, 13, 14, 15, 16),
                upgraded.queues().get(QueueCategory.PRIORITY_FIRST),
                "升级者按 suffix 6 插到优先患者基础队 13..16 之前，而不是接队尾");
        t.equal(ex(5, 7, 8),
                upgraded.queues().get(QueueCategory.STANDARD_FIRST),
                "升级后原普通患者基础队其余成员仍按 suffix 升序");
        t.equal(ex(6, 5, 9, 1, 13, 7, 10, 2, 14, 8, 11, 3, 15, 12, 4, 16),
                upgraded.finalOrder(),
                "升级按四类循环重排：1006 在优先患者基础队排第一并成为最终队首");
        InvariantChecker.requireValid(upgraded);

        AppState restored = QueueEngine.restoreAuto(
                upgraded, "v-example-06", "恢复自动");
        t.equal(initial.finalOrder(), restored.finalOrder(),
                "恢复自动后离开优先患者基础队，最终两级交替顺序回到初始");
        t.equal(initial.queues(), restored.queues(),
                "恢复自动后四条基础类别队列与初始一致");
        InvariantChecker.requireValid(restored);
    }

    private void onlyFirstOfFinalOrderCanBeCalledWhenSlotIsFree() {
        AppState initial = DemoFixture.example();
        String head = initial.finalOrder().get(0);
        t.equal("v-example-13", head, "固定示例最终队列首位为 1013");
        for (Visit visit : initial.visits()) {
            t.equal(QueueEngine.allowedActions(initial, visit)
                            .contains(AllowedAction.CALL),
                    visit.id().equals(head),
                    "空闲时只有最终队列首位 1013 具有 CALL: " + visit.id());
        }
        t.throwsOpd(opd.domain.rules.OpdError.ACTION_NOT_ALLOWED,
                () -> QueueEngine.call(initial, "v-example-05"),
                "普通患者 3005 虽为普通队首位，也不是最终队首，直接叫号必须被拒绝");

        AppState called = QueueEngine.call(initial, "v-example-13");
        for (Visit visit : called.visits()) {
            if (visit.status() == VisitStatus.WAITING) {
                t.check(!QueueEngine.allowedActions(called, visit)
                                .contains(AllowedAction.CALL),
                        "接诊位占用时任何候诊者都不具有 CALL: " + visit.id());
            }
        }
        AppState absent = QueueEngine.noShow(called, "v-example-13");
        t.check(QueueEngine.allowedActions(absent, visit(absent, "v-example-05"))
                        .contains(AllowedAction.CALL),
                "释放接诊位后新的最终队首 3005 获得 CALL");
        t.check(!QueueEngine.allowedActions(absent, visit(absent, "v-example-14"))
                        .contains(AllowedAction.CALL),
                "释放接诊位后 1014 仍在后面，不具有 CALL");
    }

    private void invariantCheckerRejectsAnyOrderOtherThanTwoLevelResult() {
        AppState valid = DemoFixture.example();
        t.equal(List.of(), InvariantChecker.problems(valid), "示例通过全部不变量");

        List<String> missing = new ArrayList<>(valid.finalOrder());
        missing.remove(0);
        AppState badFinal = valid.withData(
                valid.nextSuffix(), valid.patients(), valid.visits(),
                valid.queues(), missing, valid.audit());
        t.check(!InvariantChecker.problems(badFinal).isEmpty(),
                "最终队列缺少候诊者时报告不变量问题");

        List<String> duplicatedFinal = new ArrayList<>(valid.finalOrder());
        duplicatedFinal.set(1, duplicatedFinal.get(0));
        AppState duplicatedOrder = valid.withData(
                valid.nextSuffix(), valid.patients(), valid.visits(),
                valid.queues(), duplicatedFinal, valid.audit());
        t.check(!InvariantChecker.problems(duplicatedOrder).isEmpty(),
                "最终队列重复成员会被不变量检查发现");

        EnumMap<QueueCategory, List<String>> swappedQueues =
                new EnumMap<>(QueueCategory.class);
        for (QueueCategory category : QueueCategory.values()) {
            swappedQueues.put(category,
                    new ArrayList<>(valid.queues().get(category)));
        }
        Collections.swap(swappedQueues.get(QueueCategory.STANDARD_RETURN), 0, 1);
        AppState unsortedQueue = valid.withData(
                valid.nextSuffix(), valid.patients(), valid.visits(),
                swappedQueues, valid.finalOrder(), valid.audit());
        t.check(!InvariantChecker.problems(unsortedQueue).isEmpty(),
                "基础类别队列不按 suffix 升序会被不变量检查发现");

        EnumMap<QueueCategory, List<String>> duplicate =
                new EnumMap<>(QueueCategory.class);
        for (QueueCategory category : QueueCategory.values()) {
            duplicate.put(category,
                    new ArrayList<>(valid.queues().get(category)));
        }
        duplicate.get(QueueCategory.PRIORITY_FIRST).add("v-example-14");
        AppState badQueue = valid.withData(
                valid.nextSuffix(), valid.patients(), valid.visits(),
                duplicate, valid.finalOrder(), valid.audit());
        t.check(!InvariantChecker.problems(badQueue).isEmpty(),
                "类别队列重复成员会被不变量检查发现");
    }

    private void screenPrefixGuardFrozenPriorityAndRefill() {
        AppState initial = DemoFixture.example();
        t.equal(List.of(), QueueEngine.screenWaitingIds(initial),
                "第一次呼叫前屏幕为空，所有候诊者都只显示等候");
        t.check(!QueueEngine.hasCallingStarted(initial), "初始尚未开始呼叫");

        AppState called = QueueEngine.call(initial, "v-example-13");
        t.equal(List.of("v-example-05"), QueueEngine.screenWaitingIds(called),
                "呼叫 1013 后屏幕第一位是呼叫中，第二位是准备 3005");
        t.check(QueueEngine.isOnScreen(called, visit(called, "v-example-13")),
                "呼叫中的 1013 在屏幕上");
        t.check(QueueEngine.isOnScreen(called, visit(called, "v-example-05")),
                "准备中的 3005 也在屏幕上");
        t.check(!QueueEngine.isOnScreen(called, visit(called, "v-example-09")),
                "等候队列后续人员不在屏幕上");
        t.equal(List.of(AllowedAction.HOLD, AllowedAction.CANCEL),
                QueueEngine.allowedActions(called, visit(called, "v-example-05")),
                "已上屏的准备者不能改优先，只能挂起或退号");
        t.throwsOpd(opd.domain.rules.OpdError.ACTION_NOT_ALLOWED,
                () -> QueueEngine.changePriority(called, "v-example-05", true, "试图插队"),
                "准备中的屏幕患者优先状态冻结");
        AppState upgradedBelow = QueueEngine.changePriority(
                called, "v-example-06", true, "屏幕下方可改级");
        t.equal("v-example-05", upgradedBelow.finalOrder().get(0),
                "屏幕下方改优先不能挤掉已上屏的准备者 3005");
        t.equal(VisitStatus.CALLED, visit(upgradedBelow, "v-example-13").status(),
                "屏幕下方改优先不影响屏幕第一位");
        InvariantChecker.requireValid(upgradedBelow);

        // 第二位（准备者）挂起：第一位的呼叫中不动，整条候诊队列重新派生后由新队首 1014 补到准备位。
        AppState preparedHeld = QueueEngine.hold(called, "v-example-05");
        t.equal(VisitStatus.SUSPENDED, visit(preparedHeld, "v-example-05").status(),
                "准备中的屏幕患者可以挂起");
        t.equal(List.of("v-example-14"), QueueEngine.screenWaitingIds(preparedHeld),
                "准备者挂起后整条候诊队列刷新，由优先患者队首 1014 补到屏幕第二位");
        AppState preparedRecalled = QueueEngine.recall(preparedHeld, "v-example-05");
        t.equal("v-example-14", preparedRecalled.finalOrder().get(0),
                "召回 3005 不能挤掉当前准备者 1014");
        t.check(!QueueEngine.screenWaitingIds(preparedRecalled).contains("v-example-05"),
                "召回的 3005 回到屏幕下方等候队列");
        InvariantChecker.requireValid(preparedRecalled);

        // 第一位变成就诊中后挂起：原准备者在屏幕第一位仍保持准备，需再次呼叫。
        AppState started = QueueEngine.startConsultation(called, "v-example-13");
        ZonedDateTime firstStart = visit(started, "v-example-13").actualStartAt();
        AppState firstHeld = QueueEngine.hold(started, "v-example-13");
        t.equal(VisitStatus.SUSPENDED, visit(firstHeld, "v-example-13").status(),
                "就诊中的屏幕第一位可以挂起");
        t.equal(firstStart, visit(firstHeld, "v-example-13").actualStartAt(),
                "挂起保留已经记录的实际开始接诊时间");
        t.equal(List.of("v-example-05", "v-example-09"), QueueEngine.screenWaitingIds(firstHeld),
                "第一位离场后原第二位升第一位、第三位升第二位，两者均显示准备");
        t.equal(VisitStatus.WAITING, visit(firstHeld, "v-example-05").status(),
                "升到第一位的原准备者仍是等候/准备，不自动变成呼叫中");
        AppState nextCalled = QueueEngine.call(firstHeld, "v-example-05");
        t.equal(VisitStatus.CALLED, visit(nextCalled, "v-example-05").status(),
                "原准备者必须被再次呼叫才进入呼叫中");
        t.equal(List.of("v-example-09"), QueueEngine.screenWaitingIds(nextCalled),
                "原准备者进入呼叫中后由 2009 补到屏幕第二位准备");

        AppState recalledFirst = QueueEngine.recall(firstHeld, "v-example-13");
        t.equal(List.of("v-example-05", "v-example-09"),
                QueueEngine.screenWaitingIds(recalledFirst),
                "第一位召回时不得挤掉已升到屏幕的 3005、2009");
        t.check(!QueueEngine.screenWaitingIds(recalledFirst).contains("v-example-13")
                        && recalledFirst.finalOrder().indexOf("v-example-13") >= 2,
                "被挂起的第一位召回后按原规则落在屏幕下方等候队列");
        InvariantChecker.requireValid(recalledFirst);

        AppState completed = QueueEngine.complete(started, "v-example-13");
        t.equal(List.of("v-example-05", "v-example-09"),
                QueueEngine.screenWaitingIds(completed),
                "第一位诊结后同样由原第二位、第三位依次占据屏幕前两位（均准备）");
        t.equal(VisitStatus.WAITING, visit(completed, "v-example-05").status(),
                "诊结后不会自动产生呼叫中或就诊中");
        InvariantChecker.requireValid(completed);
    }

    private void legacyOrderIdentifiersRemainAvailableForMigration() {
        AppState initial = DemoFixture.example();
        t.equal(ex(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16),
                QueueEngine.legacyWholePanelSuffixOrder(initial.visits()),
                "ADR-005 的全表 suffix 升序只保留用于识别旧快照，不是现行顺序");
        t.check(!QueueEngine.legacyWholePanelSuffixOrder(initial.visits())
                        .equals(initial.finalOrder()),
                "固定示例上新旧两种顺序确实不同，迁移测试有区分力");

        EnumMap<QueueCategory, List<String>> oldQueues =
                new EnumMap<>(QueueCategory.class);
        for (QueueCategory category : QueueCategory.values()) {
            oldQueues.put(category, new ArrayList<>(initial.queues().get(category)));
        }
        List<String> oldPriorityReturn = oldQueues.get(QueueCategory.PRIORITY_RETURN);
        oldPriorityReturn.remove("v-example-09");
        oldPriorityReturn.add("v-example-09");
        t.equal(ex(13, 5, 10, 1, 14, 6, 11, 2, 15, 7, 12, 3, 16, 8, 9, 4),
                QueueEngine.legacyTwoLevelOrder(oldQueues),
                "旧两级交替按当时 FIFO 基础队序仍可被独立识别供旧快照迁移");

        EnumMap<QueueCategory, List<String>> fourBeatQueues =
                new EnumMap<>(QueueCategory.class);
        fourBeatQueues.put(QueueCategory.PRIORITY_FIRST, List.of("A1", "A2"));
        fourBeatQueues.put(QueueCategory.PRIORITY_RETURN, List.of("C1"));
        fourBeatQueues.put(QueueCategory.STANDARD_FIRST, List.of("B1"));
        fourBeatQueues.put(QueueCategory.STANDARD_RETURN, List.of("D1"));
        t.equal(List.of("A1", "B1", "C1", "D1", "A2"),
                QueueEngine.legacyFourBeatOrder(fourBeatQueues),
                "历史四拍顺序仍可被独立识别供更旧快照迁移");
    }

    private static Map<QueueCategory, List<String>> customQueues(
            List<String> priorityFirst,
            List<String> priorityReturn,
            List<String> standardFirst,
            List<String> standardReturn
    ) {
        EnumMap<QueueCategory, List<String>> queues = new EnumMap<>(QueueCategory.class);
        queues.put(QueueCategory.PRIORITY_FIRST, priorityFirst);
        queues.put(QueueCategory.PRIORITY_RETURN, priorityReturn);
        queues.put(QueueCategory.STANDARD_FIRST, standardFirst);
        queues.put(QueueCategory.STANDARD_RETURN, standardReturn);
        return queues;
    }

    private static Visit waitingVisit(
            String id,
            long suffix,
            boolean priority,
            boolean autoReturn
    ) {
        ZonedDateTime at = VirtualClock.INITIAL;
        return new Visit(
                id, "P0001", suffix, priority, null, autoReturn,
                VisitStatus.WAITING, at, null, at, null, null, null, null, null);
    }

    private static List<String> ex(int... suffixes) {
        List<String> ids = new ArrayList<>();
        for (int suffix : suffixes) {
            ids.add(String.format(Locale.ROOT, "v-example-%02d", suffix));
        }
        return List.copyOf(ids);
    }

    private static Visit visit(AppState state, String visitId) {
        return state.visits().stream()
                .filter(item -> item.id().equals(visitId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未找到测试就诊: " + visitId));
    }
}
