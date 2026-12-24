package opd;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import opd.application.IdGenerator;
import opd.application.OpdService;
import opd.application.StateRepository;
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
import opd.domain.rules.DemoFixture;
import opd.domain.rules.InvariantChecker;
import opd.domain.rules.Numbering;
import opd.domain.rules.OpdError;
import opd.domain.rules.OpdException;
import opd.domain.rules.QueueEngine;
import opd.infrastructure.persistence.StateStoreException;

/**
 * 服务层规则测试（schemaVersion 2：显式接诊状态机）。
 * 1.0.0 的“位次即状态、完成自动进位”规则已废止，这里覆盖新状态机与回归保留的规则。
 */
final class OpdServiceTest {
    private final TestKit t = new TestKit();

    public static void main(String[] args) {
        run();
    }

    static void run() {
        OpdServiceTest suite = new OpdServiceTest();
        suite.exampleFixtureMatchesAcceptanceA();
        suite.systemClockTicksWithOffsetAndRestore();
        suite.registrationAtAgeBoundaryIsFrozenAtEntry();
        suite.newPatientIdsAreSequentialAndFutureBirthDatesAreRejected();
        suite.smallerSuffixCanEnterWaitingLater();
        suite.explicitConsultationFlow();
        suite.holdFromConsultationAndResumeKeepsFirstActualStart();
        suite.consultationIsStickyAgainstWaitingChanges();
        suite.noShowAndRequeueFlow();
        suite.cancelRulesAndSuffixNeverReused();
        suite.holdRecallKeepsCategoryAndReturnsBySuffix();
        suite.lateEntriesAndRecalledPatientsSortBySuffixInsideBaseQueues();
        suite.priorityChangesMoveBetweenBaseQueuesAndRecomputeFinalOrder();
        suite.actualStartOnlyAtStartDrivesReturnEligibility();
        suite.exampleAndResetOverwriteBusinessButRevisionAdvances();
        suite.unicodeWhitespaceReasonsAreStrippedAndBlankReasonsRejected();
        suite.invalidOperationsLeaveStateStoredStateAndAuditUntouched();
        suite.failedSaveLeavesMemoryAndStoredStateUntouched();
        suite.concurrentWritersSerializeOnRevision();
        System.out.println("PASS OpdServiceTest: " + suite.t.checks() + " checks");
    }

    private void exampleFixtureMatchesAcceptanceA() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        setOperator(service, "临时操作员");
        advanceClock(service, 60);
        int beforeRevision = service.state().revision();
        AppState example = service.loadExample(beforeRevision);

        t.equal(DemoFixture.example().withRevision(beforeRevision + 1), example,
                "示例快照整体替换业务并只推进一次 revision");
        t.equal(AppState.DEFAULT_OPERATOR, example.operator(), "示例恢复默认操作员");
        t.equal(VirtualClock.INITIAL, example.clock().now(), "示例使用固定虚拟初态");
        t.equal(17L, example.nextSuffix(), "示例后缀 001..016 已分配");
        t.equal("P0001", example.patients().get(0).id(), "固定示例患者也使用 P0001 起顺序ID");
        t.equal("P0016", example.patients().get(15).id(), "固定示例第 16 位患者为 P0016");
        t.equal("P0013", visit(example, "v-example-13").patientId(), "示例就诊引用同步为新患者ID");
        t.equal(List.of(
                        "1013", "3005", "2009", "4001", "1014", "3006", "2010", "4002",
                        "1015", "3007", "2011", "4003", "1016", "3008", "2012", "4004"),
                displays(example, example.finalOrder()),
                "固定示例按 Excel 两级交替：四类基础队列内 suffix 升序，"
                        + "优患先手与普患先手、优先队先手交叉排列");
        t.check(example.audit().isEmpty(), "载入示例属于快照替换，不伪造业务流水");
        t.check(displays(example, example.queues().get(QueueCategory.PRIORITY_FIRST))
                        .equals(List.of("1013", "1014", "1015", "1016")),
                "优队分类视图按后缀升序");
        t.check(displays(example, example.queues().get(QueueCategory.STANDARD_FIRST))
                        .equals(List.of("3005", "3006", "3007", "3008")),
                "普队分类视图按后缀升序");
        t.check(displays(example, example.queues().get(QueueCategory.PRIORITY_RETURN))
                        .equals(List.of("2009", "2010", "2011", "2012")),
                "优回队分类视图按后缀升序");
        t.check(displays(example, example.queues().get(QueueCategory.STANDARD_RETURN))
                        .equals(List.of("4001", "4002", "4003", "4004")),
                "回队分类视图按后缀升序");
        for (Visit visit : example.visits()) {
            t.equal(VisitStatus.WAITING, visit.status(), "示例全部在候诊，不再自动产生就诊中");
            t.check(visit.actualStartAt() == null && visit.calledAt() == null,
                    "示例没有预置 actualStartAt 或叫号时间");
            t.equal(List.of(), nonWaitingActions(example, visit),
                    "示例就诊只存在候诊动作");
        }
        Visit head = visit(example, example.finalOrder().get(0));
        t.equal(List.of(AllowedAction.CALL, AllowedAction.HOLD,
                        AllowedAction.CHANGE_PRIORITY, AllowedAction.CANCEL),
                QueueEngine.allowedActions(example, head),
                "候诊首位空闲时可叫号，其他候诊者不可叫号");
        Visit notHead = visit(example, example.finalOrder().get(1));
        t.check(!QueueEngine.allowedActions(example, notHead).contains(AllowedAction.CALL),
                "非候诊首位的 allowedActions 不含 CALL");
        t.equal(example, repo.stored, "示例已保存到仓储");
        InvariantChecker.requireValid(example);
    }

    private void systemClockTicksWithOffsetAndRestore() {
        MemoryRepository repo = new MemoryRepository();
        TestKit.MutableClock system = new TestKit.MutableClock(
                VirtualClock.INITIAL.toInstant(), VirtualClock.ZONE);
        OpdService service = new OpdService(repo, new TestIds(), system);
        t.equal(VirtualClock.INITIAL, service.state().clock().now(),
                "默认跟随即时系统时间");
        t.equal(0L, service.state().clock().offsetSeconds(),
                "默认时间偏移为 0");

        system.advanceSeconds(5);
        AppState ticked = service.state();
        t.equal(VirtualClock.INITIAL.plusSeconds(5), ticked.clock().now(),
                "系统时间前进时业务时间实时跟随");
        t.equal(0, ticked.revision(), "自然走时不推进 revision");

        AppState advanced = service.advanceClock(3600, 0);
        t.equal(3600L, advanced.clock().offsetSeconds(), "快进累加到偏移量");
        t.equal(VirtualClock.INITIAL.plusSeconds(3605), advanced.clock().now(),
                "快进后业务时间为系统时间加偏移量");
        system.advanceSeconds(7);
        AppState stillTicking = service.state();
        t.equal(VirtualClock.INITIAL.plusSeconds(3612), stillTicking.clock().now(),
                "快进后的时间仍随系统时间实时走动");
        t.equal(1, stillTicking.revision(), "快进后的自然走时不推进 revision");

        AppState restored = service.restoreClock(1);
        t.equal(0L, restored.clock().offsetSeconds(), "还原系统时间将偏移清零");
        t.equal(VirtualClock.INITIAL.plusSeconds(12), restored.clock().now(),
                "还原后立即回到系统当前时刻");
        t.equal(2, restored.revision(), "还原系统时间推进版本");

        Visit visit = register(service, "实时回诊");
        checkIn(service, visit);
        service.call(visit.id(), service.state().revision());
        AppState started = service.startConsultation(visit.id(), service.state().revision());
        ZonedDateTime actualStart = visit(started, visit.id()).actualStartAt();
        service.complete(visit.id(), service.state().revision());
        system.advanceSeconds(86399);
        Visit returnVisit = registerExisting(service, visit.patientId());
        AppState returned = service.state();
        t.equal(true, returnVisit.autoReturn(),
                "系统时间过去 23:59:59 时再次挂号自动回诊");
        t.equal(actualStart, visit(returned, visit.id()).actualStartAt(),
                "系统时间流逝不修改历史开始接诊时间");

        AppState cancelled = service.cancel(
                returnVisit.id(), "边界复测取消", returned.revision());
        system.advanceSeconds(2);
        Visit expired = registerExisting(service, visit.patientId());
        t.equal(false, expired.autoReturn(),
                "系统时间超过 24 小时后再次挂号不再自动回诊");
        t.equal(true, visit(cancelled, returnVisit.id()).autoReturn(),
                "已有挂号的回诊资格不因之后时间变化重算");
        t.equal(actualStart, visit(service.state(), visit.id()).actualStartAt(),
                "超过窗口不修改历史开始接诊时间");
    }

    private void registrationAtAgeBoundaryIsFrozenAtEntry() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        Visit age79 = register(service, "七十九", LocalDate.of(1947, 12, 21));
        Visit almost = register(service, "差一天", LocalDate.of(1946, 12, 22));
        Visit exact80 = register(service, "整八十", LocalDate.of(1946, 12, 21));
        Visit over80 = register(service, "过八十", LocalDate.of(1946, 12, 20));
        AppState state = service.state();

        t.equal(1L, age79.suffix(), "年龄边界共享同一条后缀流水 1");
        t.equal(2L, almost.suffix(), "年龄边界共享同一条后缀流水 2");
        t.equal(3L, exact80.suffix(), "年龄边界共享同一条后缀流水 3");
        t.equal(4L, over80.suffix(), "年龄边界共享同一条后缀流水 4");
        t.check(!age79.autoPriority() && !almost.autoPriority(), "79 与差一天不自动优先");
        t.check(exact80.autoPriority() && over80.autoPriority(), "80 岁生日当天与已过自动优先");
        t.check(!age79.autoReturn() && !almost.autoReturn()
                        && !exact80.autoReturn() && !over80.autoReturn(),
                "没有历史 actualStartAt 不自动回诊");
        t.equal("3001", display(age79), "普通人显示前缀 3");
        t.equal("3002", display(almost), "差一天仍显示前缀 3");
        t.equal("1003", display(exact80), "满 80 显示前缀 1");
        t.equal("1004", display(over80), "已过 80 显示前缀 1");
        t.equal(5L, state.nextSuffix(), "四次登记后 nextSuffix=5");
        t.check(state.finalOrder().isEmpty(), "未签到不进入候诊顺序");
        for (QueueCategory category : QueueCategory.values()) {
            t.check(state.queues().get(category).isEmpty(), "未签到不占类别队位: " + category);
        }
        for (Visit visit : state.visits()) {
            t.equal(VisitStatus.PENDING_CHECK_IN, visit.status(), "挂号后仅待签到");
            t.check(visit.checkedInAt() == null && visit.actualStartAt() == null
                            && visit.calledAt() == null,
                    "待签到尚未发生签到、叫号与接诊时间");
            t.equal(List.of(AllowedAction.CHECK_IN, AllowedAction.CANCEL),
                    QueueEngine.allowedActions(state, visit),
                    "待签到投影：签到或退号");
        }
        t.equal(4, state.audit().size(), "每次成功挂号各一条审计");
        AuditEntry ordinaryAudit = state.audit().get(0);
        t.equal(AuditAction.REGISTER, ordinaryAudit.action(), "挂号审计 action");
        t.equal("3001", ordinaryAudit.displayNumberBefore(), "普通人挂号前后同号");
        t.equal("3001", ordinaryAudit.displayNumberAfter(), "普通人挂号后号");
        AuditEntry priorityAudit = state.audit().get(2);
        t.equal("3003", priorityAudit.displayNumberBefore(), "登记先取普通号 3003");
        t.equal("1003", priorityAudit.displayNumberAfter(), "冻结优先后显示 1003");
        t.equal(QueueCategory.STANDARD_FIRST, priorityAudit.categoryBefore(),
                "挂号前类别按统一普通流水");
        t.equal(QueueCategory.PRIORITY_FIRST, priorityAudit.categoryAfter(),
                "挂号后类别按冻结标记");
        t.check(priorityAudit.statusBefore() == null
                        && priorityAudit.statusAfter() == VisitStatus.PENDING_CHECK_IN,
                "挂号审计记录状态前后值");
        for (int index = 0; index < state.audit().size(); index++) {
            t.equal(index + 1L, state.audit().get(index).seq(), "审计序号 1..4 连续");
        }
        InvariantChecker.requireValid(state);
    }

    private void smallerSuffixCanEnterWaitingLater() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        Visit small = register(service, "先取号后签到");
        Visit large = register(service, "后取号先签到");
        t.equal(1L, small.suffix(), "先取号者后缀 1，挂号后仍待签到");
        t.equal(2L, large.suffix(), "后取号者后缀 2，后缀只会递增");

        checkIn(service, large);
        AppState onlyLarge = service.state();
        t.equal(List.of(large.id()), onlyLarge.finalOrder(),
                "小 suffix 尚未签到时不在候诊表");

        AppState both = checkIn(service, small);
        t.equal(List.of(small.id(), large.id()), both.finalOrder(),
                "尚未第一次呼叫时屏幕为空，后来签到的小 suffix 按原四类循环排到前面");
        t.equal(List.of(small.id(), large.id()),
                both.queues().get(QueueCategory.STANDARD_FIRST),
                "同一分类视图也按 suffix 重排，不按签到顺序");
        InvariantChecker.requireValid(both);
    }

    private void newPatientIdsAreSequentialAndFutureBirthDatesAreRejected() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        Visit first = register(service, "编号甲");
        Visit second = register(service, "编号乙");
        t.equal("P0001", first.patientId(), "首位新增患者获得可读顺序ID P0001");
        t.equal("P0002", second.patientId(), "第二位新增患者获得 P0002");
        t.equal("编号甲", patient(service.state(), "P0001").name(), "患者ID与患者记录对应");

        AppState before = service.state();
        OpdException rejected = null;
        try {
            service.register(null,
                    new OpdService.NewPatient("未来出生", Sex.UNSPECIFIED, LocalDate.of(2026, 12, 22)),
                    null, before.revision());
        } catch (OpdException error) {
            rejected = error;
        }
        t.check(rejected != null && rejected.code() == OpdError.VALIDATION_ERROR,
                "出生日期晚于挂号虚拟日期被拒");
        t.equal("birthDate", rejected == null ? null : rejected.field(),
                "未来出生日期错误指向 birthDate 字段");
        t.check(rejected != null && rejected.getMessage().contains("2026-12-21"),
                "未来出生日期提示包含当前挂号虚拟日期");
        t.equal(before, service.state(), "未来出生日期拒绝后患者、后缀、审计与 revision 不变");
        t.equal(before, repo.stored, "未来出生日期拒绝后仓储快照不变");

        Visit third = register(service, "编号丙", LocalDate.of(2026, 12, 21));
        t.equal("P0003", third.patientId(), "被拒挂号不占用患者编号");
        t.equal(3L, third.suffix(), "被拒挂号不消耗统一后缀");
        t.check(!third.autoPriority(), "出生日期等于挂号当天仍可挂号，并按未满 80 周岁判普通");

        OpdService reopened = new OpdService(repo, new TestIds(100), TestKit.FIXED_SYSTEM);
        Visit fourth = register(reopened, "编号丁");
        t.equal("P0004", fourth.patientId(), "重开服务后按已持久化最大编号继续");
        t.equal(4L, fourth.suffix(), "重开后统一后缀继续");

        OpdService exampleService = new OpdService(new MemoryRepository(), new TestIds(), TestKit.FIXED_SYSTEM);
        exampleService.loadExample(0);
        Visit afterExample = register(exampleService, "示例后新增");
        t.equal("P0017", afterExample.patientId(),
                "固定示例占 P0001–P0016，示例后新患者从 P0017 继续");

        exampleService.reset(true, exampleService.state().revision());
        Visit afterReset = register(exampleService, "重置后新增");
        t.equal("P0001", afterReset.patientId(), "显式重置清空患者后重新从 P0001 开始");
        InvariantChecker.requireValid(exampleService.state());
    }

    private void explicitConsultationFlow() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        Visit a = register(service, "甲");
        Visit b = register(service, "乙");
        Visit c = register(service, "丙");
        checkIn(service, a);
        checkIn(service, b);
        AppState state = checkIn(service, c);
        t.equal(List.of(a.id(), b.id(), c.id()), state.finalOrder(),
                "三人签到后都只是候诊，没有任何人自动就诊中");
        for (Visit visit : state.visits()) {
            t.equal(VisitStatus.WAITING, visit.status(), "签到只进入候诊: " + visit.id());
        }

        AppState before = state;
        t.throwsOpd(OpdError.ACTION_NOT_ALLOWED, () -> service.startConsultation(a.id(), before.revision()),
                "未叫号不能直接开始接诊");
        t.throwsOpd(OpdError.ACTION_NOT_ALLOWED, () -> service.noShow(a.id(), before.revision()),
                "未叫号不能过号");
        t.throwsOpd(OpdError.ACTION_NOT_ALLOWED, () -> service.reCall(a.id(), before.revision()),
                "未叫号不能重呼");
        t.throwsOpd(OpdError.ACTION_NOT_ALLOWED, () -> service.complete(a.id(), before.revision()),
                "候诊者不能完成当前");
        t.equal(before, service.state(), "上述拒绝均不改变状态");

        t.throwsOpd(OpdError.ACTION_NOT_ALLOWED,
                () -> service.call(b.id(), service.state().revision()),
                "只能叫候诊顺序第一位");
        t.equal(before, service.state(), "非首位叫号被拒且状态不变");

        advanceClock(service, 60);
        AppState called = service.call(a.id(), service.state().revision());
        Visit calledA = visit(called, a.id());
        t.equal(VisitStatus.CALLED, calledA.status(), "叫号后状态为已叫号");
        t.equal(service.state().clock().now(), calledA.calledAt(), "叫号记录 calledAt");
        t.check(calledA.actualStartAt() == null, "叫号不是实际开始，不写 actualStartAt");
        t.equal(List.of(b.id(), c.id()), called.finalOrder(),
                "叫号把该人移出候诊顺序，其余候诊相对顺序保持");
        t.check(!calledA.status().isTerminal(), "已叫号仍是活动就诊");
        t.equal(List.of(AllowedAction.START_CONSULTATION, AllowedAction.NO_SHOW,
                        AllowedAction.RE_CALL, AllowedAction.REQUEUE, AllowedAction.HOLD,
                        AllowedAction.CANCEL),
                QueueEngine.allowedActions(called, calledA),
                "已叫号投影：开始接诊/过号/重呼/退回候诊/挂起/退号");
        AuditEntry callAudit = lastAudit(called);
        t.equal(AuditAction.CALL, callAudit.action(), "叫号审计动作");
        t.equal(VisitStatus.WAITING, callAudit.statusBefore(), "叫号审计前状态");
        t.equal(VisitStatus.CALLED, callAudit.statusAfter(), "叫号审计后状态");
        t.equal(null, callAudit.queueAfter(), "已叫号不再属于候诊队列");

        t.throwsOpd(OpdError.ACTION_NOT_ALLOWED,
                () -> service.call(b.id(), service.state().revision()),
                "接诊位被占时不能叫下一位");
        t.equal(called, service.state(), "接诊位占用时叫号拒绝无副作用");

        advanceClock(service, 30);
        AppState recalled = service.reCall(a.id(), service.state().revision());
        Visit reCalledA = visit(recalled, a.id());
        t.equal(VisitStatus.CALLED, reCalledA.status(), "重呼不改变状态");
        t.equal(service.state().clock().now(), reCalledA.calledAt(), "重呼更新 calledAt");
        t.check(reCalledA.actualStartAt() == null, "重呼仍不写 actualStartAt");
        t.equal(AuditAction.RE_CALL, lastAudit(recalled).action(), "重呼单独记审计");

        advanceClock(service, 30);
        AppState started = service.startConsultation(a.id(), service.state().revision());
        Visit startedA = visit(started, a.id());
        t.equal(VisitStatus.IN_CONSULTATION, startedA.status(), "开始接诊后为就诊中");
        t.equal(service.state().clock().now(), startedA.actualStartAt(),
                "actualStartAt 在实际开始接诊时写入");
        t.equal(reCalledA.calledAt(), startedA.calledAt(), "开始接诊不覆盖叫号时间");
        t.equal(List.of(AllowedAction.COMPLETE, AllowedAction.HOLD),
                QueueEngine.allowedActions(started, startedA),
                "就诊中可诊结或挂起");
        t.equal(List.of(b.id(), c.id()), started.finalOrder(), "开始接诊不改变候诊顺序");
        t.equal(AuditAction.START_CONSULTATION, lastAudit(started).action(),
                "开始接诊审计动作");

        AppState beforeComplete = started;
        t.throwsOpd(OpdError.ACTION_NOT_ALLOWED, () -> service.cancel(a.id(), "不想看了", beforeComplete.revision()),
                "就诊中不能退号");
        t.throwsOpd(OpdError.ACTION_NOT_ALLOWED, () -> service.changePriority(a.id(), false, "降级", beforeComplete.revision()),
                "就诊中不能改优先");
        t.equal(beforeComplete, service.state(), "就诊中的非法动作不改变状态");

        ZonedDateTime startedAt = startedA.actualStartAt();
        advanceClock(service, 120);
        AppState completed = service.complete(a.id(), service.state().revision());
        Visit completedA = visit(completed, a.id());
        t.equal(VisitStatus.COMPLETED, completedA.status(), "完成当前后为已完成");
        t.equal(startedAt, completedA.actualStartAt(), "完成不覆盖实际开始接诊时间");
        t.equal(service.state().clock().now(), completedA.completedAt(), "完成记录 completedAt");
        t.equal(List.of(b.id(), c.id()), completed.finalOrder(),
                "完成后不会自动把谁变成就诊中，候诊顺序不变");
        for (String id : List.of(b.id(), c.id())) {
            t.equal(VisitStatus.WAITING, visit(completed, id).status(), "完成后其余人仍是候诊");
        }
        t.check(QueueEngine.allowedActions(completed, visit(completed, b.id()))
                        .contains(AllowedAction.CALL), "完成后候诊首位可被叫号");
        t.equal(null, lastAudit(completed).reason(), "完成无需原因");
        t.equal(AuditAction.COMPLETE, lastAudit(completed).action(), "完成审计动作");
        InvariantChecker.requireValid(completed);
    }

    private void consultationIsStickyAgainstWaitingChanges() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        Visit a = register(service, "在诊");
        checkIn(service, a);
        service.call(a.id(), service.state().revision());
        advanceClock(service, 10);
        AppState started = service.startConsultation(a.id(), service.state().revision());
        ZonedDateTime actualStart = visit(started, a.id()).actualStartAt();

        Visit b = register(service, "新来");
        AppState afterB = checkIn(service, b);
        t.equal(VisitStatus.IN_CONSULTATION, visit(afterB, a.id()).status(),
                "在诊者不会因为新签到被降级");
        t.equal(actualStart, visit(afterB, a.id()).actualStartAt(), "在诊开始时间不变");
        t.equal(List.of(b.id()), afterB.finalOrder(), "新签到者进入候诊顺序");
        t.equal(VisitStatus.WAITING, visit(afterB, b.id()).status(),
                "新签到者只是候诊，不会变成就诊中");

        Visit c = register(service, "优先者", LocalDate.of(1946, 1, 1));
        AppState afterC = checkIn(service, c);
        t.equal(VisitStatus.IN_CONSULTATION, visit(afterC, a.id()).status(),
                "优先者签到也只能排队，不能抢走在诊位");
        t.check(!afterC.finalOrder().contains(a.id()), "在诊者不参与候诊顺序重排");

        AppState held = service.hold(c.id(), service.state().revision());
        t.equal(VisitStatus.IN_CONSULTATION, visit(held, a.id()).status(), "挂起他人不影响在诊者");
        AppState recalled = service.recall(c.id(), service.state().revision());
        t.equal(VisitStatus.IN_CONSULTATION, visit(recalled, a.id()).status(), "召回他人不影响在诊者");
        t.equal(actualStart, visit(recalled, a.id()).actualStartAt(), "在诊开始时间始终不变");

        t.throwsOpd(OpdError.ACTION_NOT_ALLOWED,
                () -> service.changePriority(b.id(), true, "已上屏冻结", service.state().revision()),
                "已上屏幕的准备者不能改变优先状态");
        AppState changed = service.changePriority(c.id(), false, "仅屏幕下方可改", service.state().revision());
        t.equal(VisitStatus.IN_CONSULTATION, visit(changed, a.id()).status(), "屏幕下方改优先不影响在诊者");
        t.equal(List.of(b.id(), c.id()), changed.finalOrder(), "屏幕前两位保护不受屏幕下方改优先影响");

        AppState done = service.complete(a.id(), service.state().revision());
        t.check(done.visits().stream().noneMatch(v -> v.status() == VisitStatus.IN_CONSULTATION),
                "在诊者完成后诊室空闲，不自动产生下一个就诊中");
        t.check(QueueEngine.consultationSlotBusy(done) == false, "接诊位已释放");
        Visit next = visit(done, done.finalOrder().get(0));
        t.check(QueueEngine.allowedActions(done, next).contains(AllowedAction.CALL),
                "下一位候诊者此时才可以被叫号");
        InvariantChecker.requireValid(done);
    }

    private void holdFromConsultationAndResumeKeepsFirstActualStart() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        Visit a = register(service, "在诊可挂起");
        checkIn(service, a);
        service.call(a.id(), service.state().revision());
        advanceClock(service, 10);
        AppState started = service.startConsultation(a.id(), service.state().revision());
        ZonedDateTime firstActualStart = visit(started, a.id()).actualStartAt();
        ZonedDateTime firstCalledAt = visit(started, a.id()).calledAt();

        advanceClock(service, 20);
        AppState held = service.hold(a.id(), service.state().revision());
        Visit heldA = visit(held, a.id());
        t.equal(VisitStatus.SUSPENDED, heldA.status(), "就诊中可以挂起为已挂起");
        t.equal(firstActualStart, heldA.actualStartAt(), "挂起保留第一次实际开始接诊时间");
        t.equal(firstCalledAt, heldA.calledAt(), "挂起保留原呼叫时间");
        t.equal(List.of(AllowedAction.RECALL, AllowedAction.CANCEL),
                QueueEngine.allowedActions(held, heldA), "挂起后只可召回或退号");
        InvariantChecker.requireValid(held);

        AppState recalled = service.recall(a.id(), service.state().revision());
        t.equal(VisitStatus.WAITING, visit(recalled, a.id()).status(), "挂起后可召回到等候");
        t.equal(firstActualStart, visit(recalled, a.id()).actualStartAt(),
                "召回不产生第二次开始时间也不清空第一次");
        InvariantChecker.requireValid(recalled);

        AppState calledAgain = service.call(a.id(), service.state().revision());
        t.equal(VisitStatus.CALLED, visit(calledAgain, a.id()).status(), "召回后按正常流程可再次呼叫");
        AppState startedAgain = service.startConsultation(a.id(), service.state().revision());
        t.equal(VisitStatus.IN_CONSULTATION, visit(startedAgain, a.id()).status(),
                "再次开始接诊后回到就诊中");
        t.equal(firstActualStart, visit(startedAgain, a.id()).actualStartAt(),
                "再次开始接诊不覆盖第一次实际开始时间");
        InvariantChecker.requireValid(startedAgain);
        AppState completed = service.complete(a.id(), service.state().revision());
        t.equal(VisitStatus.COMPLETED, visit(completed, a.id()).status(), "再次就诊后可正常诊结");
        t.equal(firstActualStart, visit(completed, a.id()).actualStartAt(),
                "诊结保留第一次实际开始时间");
        InvariantChecker.requireValid(completed);
    }

    private void noShowAndRequeueFlow() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        Visit a = register(service, "过号者");
        Visit b = register(service, "下一位");
        Visit c = register(service, "再下一位");
        checkIn(service, a);
        checkIn(service, b);
        checkIn(service, c);
        AppState called = service.call(a.id(), service.state().revision());
        t.equal(List.of(b.id(), c.id()), called.finalOrder(), "叫号后 a 移出候诊顺序");

        AppState absent = service.noShow(a.id(), service.state().revision());
        Visit absentA = visit(absent, a.id());
        t.equal(VisitStatus.ABSENT, absentA.status(), "已叫号未到转已过号");
        t.check(absentA.actualStartAt() == null, "过号不写实际接诊开始时间");
        t.check(!QueueEngine.consultationSlotBusy(absent), "过号释放接诊位");
        t.equal(List.of(b.id(), c.id()), absent.finalOrder(), "过号不改候诊顺序");
        t.equal(AuditAction.NO_SHOW, lastAudit(absent).action(), "过号审计动作");
        t.throwsOpd(OpdError.ACTION_NOT_ALLOWED, () -> service.startConsultation(a.id(), absent.revision()),
                "过号者不能直接开始接诊");

        AppState calledB = service.call(b.id(), service.state().revision());
        t.equal(VisitStatus.CALLED, visit(calledB, b.id()).status(), "接诊位空出后可叫下一位");
        t.equal(List.of(c.id()), calledB.finalOrder(), "候诊顺序移除 b");

        AppState requeuedA = service.requeue(a.id(), service.state().revision());
        Visit requeued = visit(requeuedA, a.id());
        t.equal(VisitStatus.WAITING, requeued.status(), "过号恢复候诊");
        t.check(requeued.actualStartAt() == null, "恢复候诊仍无实际接诊开始时间");
        t.equal(List.of(a.id(), c.id()), requeuedA.queues().get(QueueCategory.STANDARD_FIRST),
                "过号恢复候诊按 suffix 插回类别视图原位，不接队尾");
        t.equal(List.of(c.id(), a.id()), requeuedA.finalOrder(),
                "过号恢复不能挤掉已锁定在前的候诊者 c，只能排到其后");
        t.equal(AuditAction.REQUEUE, lastAudit(requeuedA).action(), "恢复候诊审计动作");

        AppState returnedB = service.requeue(b.id(), service.state().revision());
        t.equal(VisitStatus.WAITING, visit(returnedB, b.id()).status(), "已叫号可退回候诊");
        t.equal(List.of(a.id(), b.id(), c.id()),
                returnedB.queues().get(QueueCategory.STANDARD_FIRST),
                "已叫号退回候诊也按 suffix 回到类别视图原位");
        t.check(!QueueEngine.consultationSlotBusy(returnedB), "退回候诊释放接诊位");
        t.equal(List.of(c.id(), a.id(), b.id()), returnedB.finalOrder(),
                "已叫号退回候诊同样只能排到锁定前缀之后");
        t.throwsOpd(OpdError.ACTION_NOT_ALLOWED, () -> service.requeue(a.id(), returnedB.revision()),
                "候诊者不能再次恢复候诊");
        t.equal(returnedB, service.state(), "拒绝的恢复候诊不改变状态");

        AppState calledNext = service.call(c.id(), service.state().revision());
        AppState startedNext = service.startConsultation(c.id(), service.state().revision());
        t.check(visit(startedNext, c.id()).actualStartAt() != null, "正常接诊者写开始时间");
        t.equal(VisitStatus.CALLED, visit(calledNext, c.id()).status(),
                "锁定前缀之后仍按当前最终队首 c 叫号");
        InvariantChecker.requireValid(service.state());
    }

    private void cancelRulesAndSuffixNeverReused() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        Visit a = register(service, "退号甲");
        AppState initial = service.state();
        t.throwsOpd(OpdError.REASON_REQUIRED,
                () -> service.cancel(a.id(), "   ", initial.revision()),
                "退号原因不能为空");
        t.equal(initial, service.state(), "空原因退号拒绝且不改变状态");
        advanceClock(service, 20);
        AppState cancelled = service.cancel(a.id(), " 患者临时离开 ", service.state().revision());
        Visit cancelledA = visit(cancelled, a.id());
        t.equal(VisitStatus.CANCELLED, cancelledA.status(), "待签到可退号");
        t.equal(service.state().clock().now(), cancelledA.cancelledAt(), "记录退号时间");
        t.check(cancelledA.checkedInAt() == null && cancelledA.actualStartAt() == null
                        && cancelledA.calledAt() == null,
                "未签到的退号不伪造到院或接诊时间");
        t.equal("患者临时离开", lastAudit(cancelled).reason(), "退号原因去首尾空白后存审计");
        t.equal(AuditAction.CANCEL, lastAudit(cancelled).action(), "退号审计动作");
        t.equal(2L, cancelled.nextSuffix(), "退号不回收后缀计数");
        t.check(cancelled.finalOrder().isEmpty(), "退号者不在候诊顺序");
        t.throwsOpd(OpdError.ACTION_NOT_ALLOWED, () -> service.cancel(a.id(), "再次退号", cancelled.revision()),
                "已取消不能再退号");

        AppState again = service.register(
                a.patientId(), null, null, service.state().revision());
        Visit a2 = again.visits().get(again.visits().size() - 1);
        t.equal(a.id() != null ? 2L : 0L, a2.suffix(), "退号后同一患者可重新挂号并取新后缀");
        t.equal("3002", display(a2), "新挂号后缀 002 不与旧号复用");
        t.check(!a2.autoReturn(), "未开始接诊的退号不产生回诊资格");

        AppState checked = service.checkIn(a2.id(), service.state().revision());
        AppState cancelledWaiting = service.cancel(a2.id(), "候诊时退号", service.state().revision());
        t.equal(VisitStatus.CANCELLED, visit(cancelledWaiting, a2.id()).status(), "候诊可退号");
        t.check(cancelledWaiting.queues().get(QueueCategory.STANDARD_FIRST).isEmpty(),
                "候诊退号从类别队列移除");
        t.check(cancelledWaiting.finalOrder().isEmpty(), "候诊退号后候诊顺序重算");
        t.equal(checked.queues().get(QueueCategory.STANDARD_FIRST),
                List.of(a2.id()), "退号前确实在类别队列");

        Visit b = register(service, "已叫号退号");
        checkIn(service, b);
        service.call(b.id(), service.state().revision());
        AppState cancelCalled = service.cancel(b.id(), "患者放弃", service.state().revision());
        t.equal(VisitStatus.CANCELLED, visit(cancelCalled, b.id()).status(), "已叫号可退号");
        t.check(!QueueEngine.consultationSlotBusy(cancelCalled), "已叫号退号释放接诊位");
        t.check(visit(cancelCalled, b.id()).actualStartAt() == null, "退号不写 actualStartAt");

        Visit c = register(service, "挂起退号");
        checkIn(service, c);
        service.hold(c.id(), service.state().revision());
        AppState cancelHeld = service.cancel(c.id(), "挂起后不来了", service.state().revision());
        t.equal(VisitStatus.CANCELLED, visit(cancelHeld, c.id()).status(), "已挂起可退号");

        Visit d = register(service, "就诊中不可退号");
        checkIn(service, d);
        service.call(d.id(), service.state().revision());
        AppState started = service.startConsultation(d.id(), service.state().revision());
        t.throwsOpd(OpdError.ACTION_NOT_ALLOWED, () -> service.cancel(d.id(), "开始后想退", started.revision()),
                "就诊中不能退号，只能完成当前");
        t.equal(started, service.state(), "就诊中退号被拒且不改变状态");
        InvariantChecker.requireValid(service.state());
    }

    private void holdRecallKeepsCategoryAndReturnsBySuffix() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        Visit a = register(service, "甲");
        Visit b = register(service, "乙");
        Visit c = register(service, "丙");
        checkIn(service, a);
        AppState state = checkIn(service, b);
        state = checkIn(service, c);
        t.equal(List.of(a.id(), b.id(), c.id()), state.finalOrder(),
                "新签到者 suffix 递增时，同类别仍按 suffix 升序");

        AppState held = service.hold(b.id(), state.revision());
        Visit heldB = visit(held, b.id());
        t.equal(VisitStatus.SUSPENDED, heldB.status(), "候诊可挂起");
        t.check(heldB.heldAt() != null, "挂起写 heldAt");
        t.equal(List.of(a.id(), c.id()), held.finalOrder(), "挂起从候诊顺序移除");
        t.equal(List.of(a.id(), c.id()), held.queues().get(QueueCategory.STANDARD_FIRST),
                "挂起只从所属类别队列移除");
        t.equal(List.of(AllowedAction.RECALL, AllowedAction.CANCEL),
                QueueEngine.allowedActions(held, heldB), "已挂起只可召回或退号");
        t.throwsOpd(OpdError.ACTION_NOT_ALLOWED, () -> service.hold(b.id(), held.revision()),
                "已挂起不能再次挂起");
        t.throwsOpd(OpdError.ACTION_NOT_ALLOWED, () -> service.checkIn(b.id(), held.revision()),
                "已候诊/挂起不能重复签到");
        t.throwsOpd(OpdError.ACTION_NOT_ALLOWED, () -> service.recall(a.id(), held.revision()),
                "未挂起不能召回");

        AppState recalled = service.recall(b.id(), held.revision());
        Visit recalledB = visit(recalled, b.id());
        t.equal(VisitStatus.WAITING, recalledB.status(), "召回回到候诊");
        t.equal(heldB.checkedInAt(), recalledB.checkedInAt(), "召回不重算签到时间");
        t.check(recalledB.actualStartAt() == null, "召回不产生接诊开始时间");
        t.equal(List.of(a.id(), b.id(), c.id()),
                recalled.queues().get(QueueCategory.STANDARD_FIRST),
                "召回按 suffix 插回类别视图原位，不接队尾");
        t.equal(List.of(a.id(), b.id(), c.id()), recalled.finalOrder(),
                "尚未第一次呼叫时屏幕为空，召回按原四类循环回到相应位置");
        t.equal(AuditAction.RECALL, lastAudit(recalled).action(), "召回审计动作");
        t.equal(b.suffix(), recalledB.suffix(), "挂起召回不改后缀");
        t.equal(b.category(), recalledB.category(), "挂起召回不改类别与资格");
        InvariantChecker.requireValid(recalled);
    }

    private void lateEntriesAndRecalledPatientsSortBySuffixInsideBaseQueues() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        Visit first = register(service, "先取号普通");
        Visit second = register(service, "后取号普通");
        Visit third = register(service, "再后普通");
        checkIn(service, second);
        checkIn(service, third);
        AppState held = service.hold(second.id(), service.state().revision());
        t.equal(List.of(third.id()), held.finalOrder(), "挂起第二号后只剩第三号候诊");
        AppState late = checkIn(service, first);
        t.equal(List.of(first.id(), third.id()), late.finalOrder(),
                "尚未第一次呼叫时屏幕为空，晚签到的小 suffix 按原四类循环排前");
        AppState recalled = service.recall(second.id(), late.revision());
        t.equal(List.of(first.id(), second.id(), third.id()),
                recalled.queues().get(QueueCategory.STANDARD_FIRST),
                "召回第二号按 suffix 2 插入第一号与第三号之间，不接该类别队尾");
        t.equal(List.of(first.id(), second.id(), third.id()), recalled.finalOrder(),
                "尚未呼叫时召回按原四类循环排序，基础类别队内仍按 suffix 升序");
        InvariantChecker.requireValid(recalled);

        Visit seniorLate = register(service, "高龄晚签到", LocalDate.of(1946, 1, 1));
        AppState withSenior = checkIn(service, seniorLate);
        t.equal(List.of(first.id(), second.id(), third.id()),
                withSenior.queues().get(QueueCategory.STANDARD_FIRST),
                "高龄者进入优先患者基础队，不占用普通患者基础队；普通队仍按 suffix 升序");
        t.equal(List.of(seniorLate.id(), first.id(), second.id(), third.id()),
                withSenior.finalOrder(),
                "尚未呼叫时高龄者晚签到进入优先患者基础队，按原四类循环排到最前");
        InvariantChecker.requireValid(withSenior);
    }

    private void priorityChangesMoveBetweenBaseQueuesAndRecomputeFinalOrder() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        Visit target = register(service, "目标");
        Visit other = register(service, "同队");
        Visit senior = register(service, "高龄", LocalDate.of(1946, 1, 1));
        checkIn(service, target);
        checkIn(service, other);
        AppState state = checkIn(service, senior);
        t.equal(List.of(senior.id(), target.id(), other.id()), state.finalOrder(),
                "尚未第一次呼叫时屏幕为空，高龄者按原四类循环直接排到队首");
        t.equal("3001", display(visit(state, target.id())), "目标初始显示 3001");
        t.equal("1003", display(visit(state, senior.id())), "高龄者显示 1003");

        state = service.changePriority(target.id(), true, " 临床需要 ", state.revision());
        Visit upgraded = visit(state, target.id());
        t.check(Boolean.TRUE.equals(upgraded.manualPriorityOverride()), "升级写人工覆盖 true");
        t.check(!upgraded.autoPriority(), "人工改级不改冻结的自动优先");
        t.equal(1L, upgraded.suffix(), "升级绝不换后缀");
        t.equal("1001", display(upgraded), "升级只把 3001 换前缀为 1001");
        t.equal(List.of(target.id(), senior.id()),
                state.queues().get(QueueCategory.PRIORITY_FIRST),
                "升级进入优先患者基础队，并按 suffix 将 1 排在 3 前");
        t.equal(List.of(other.id()), state.queues().get(QueueCategory.STANDARD_FIRST),
                "原普通初诊队不再含升级者");
        t.check(state.finalOrder().containsAll(List.of(senior.id(), target.id(), other.id())),
                "改级后三人仍在候诊顺序");
        t.equal(List.of(target.id(), other.id(), senior.id()), state.finalOrder(),
                "升级按四类循环重排并保留最终队首位置，显示号改为 1001");
        t.equal(VisitStatus.WAITING, upgraded.status(), "改级不改变候诊状态");
        AuditEntry audit = lastAudit(state);
        t.equal(AuditAction.CHANGE_PRIORITY, audit.action(), "改级审计动作");
        t.equal("3001", audit.displayNumberBefore(), "改级审计前号");
        t.equal("1001", audit.displayNumberAfter(), "改级审计后号");
        t.equal(QueueCategory.STANDARD_FIRST, audit.queueBefore(), "改级前所在队");
        t.equal(QueueCategory.PRIORITY_FIRST, audit.queueAfter(), "改级后所在队");
        t.equal("临床需要", audit.reason(), "人工改级原因去首尾空白保存");

        AppState downgraded = service.changePriority(target.id(), false, "人工降级", state.revision());
        Visit down = visit(downgraded, target.id());
        t.check(Boolean.FALSE.equals(down.manualPriorityOverride()), "降级写人工覆盖 false");
        t.equal("3001", display(down), "降级回普通初诊显示 3001");
        t.check(QueueEngine.allowedActions(downgraded, down).contains(AllowedAction.RESTORE_AUTO),
                "有覆盖时展示恢复自动");
        t.equal(List.of(senior.id(), target.id(), other.id()), downgraded.finalOrder(),
                "降级回普通患者基础队后按 suffix 1 排普通队首位，优先队仍由 senior 先手");
        AppState restored = service.restoreAuto(target.id(), " 恢复自动 ", downgraded.revision());
        Visit restoredTarget = visit(restored, target.id());
        t.check(restoredTarget.manualPriorityOverride() == null, "恢复自动清空人工覆盖");
        t.check(!restoredTarget.effectivePriority(), "恢复自动回到冻结的自动结果 false");
        t.check(!QueueEngine.allowedActions(restored, restoredTarget).contains(AllowedAction.RESTORE_AUTO),
                "无覆盖后不再展示恢复自动");
        t.equal(List.of(senior.id(), target.id(), other.id()), restored.finalOrder(),
                "恢复自动只回到冻结的普通类别，最终四类循环顺序与自动初态一致");

        AppState seniorUpgraded = service.changePriority(senior.id(), false, "高龄人工降级", restored.revision());
        t.equal("3003", display(visit(seniorUpgraded, senior.id())), "高龄人工降级只换前缀到 3003");
        t.equal(List.of(target.id(), other.id(), senior.id()), seniorUpgraded.finalOrder(),
                "高龄者被人工降级后优先患者基础队为空，最终队列按普通队 suffix 升序");
        AppState seniorRestored = service.restoreAuto(senior.id(), "恢复其自动优先", seniorUpgraded.revision());
        t.check(visit(seniorRestored, senior.id()).effectivePriority(), "恢复自动回到 true");
        t.equal("1003", display(visit(seniorRestored, senior.id())), "恢复自动显示回 1003");
        t.equal(List.of(senior.id(), target.id(), other.id()), seniorRestored.finalOrder(),
                "恢复自动让高龄者回到优先患者基础队并恢复为最终队首");
        t.equal(List.of(senior.id()), seniorRestored.queues().get(QueueCategory.PRIORITY_FIRST),
                "恢复自动实际改变后回优先初诊队");
        InvariantChecker.requireValid(seniorRestored);

        t.throwsOpd(OpdError.NO_MANUAL_OVERRIDE,
                () -> service.restoreAuto(senior.id(), "无覆盖恢复", seniorRestored.revision()),
                "无人工覆盖时恢复自动被拒");
        t.equal(seniorRestored, service.state(), "无覆盖恢复被拒后状态不变");
    }

    private void actualStartOnlyAtStartDrivesReturnEligibility() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        ZonedDateTime t0 = service.state().clock().now();
        Visit first = register(service, "回诊资格");
        checkIn(service, first);
        service.call(first.id(), service.state().revision());
        t.check(visit(service.state(), first.id()).actualStartAt() == null,
                "叫号后仍未写 actualStartAt，不产生回诊资格");
        advanceClock(service, 60);
        AppState started = service.startConsultation(first.id(), service.state().revision());
        ZonedDateTime actual = visit(started, first.id()).actualStartAt();
        t.equal(t0.plusSeconds(60), actual, "实际接诊开始时间即开始接诊动作的虚拟时刻");
        advanceClock(service, 120);
        service.complete(first.id(), service.state().revision());

        AppState second = service.register(
                first.patientId(), null, null, service.state().revision());
        Visit again = second.visits().get(second.visits().size() - 1);
        t.check(again.autoReturn(), "24 小时内存在 actualStartAt 的新挂号自动回诊");
        t.equal("4002", display(again), "普通回诊显示前缀 4（后缀 002）");
        t.check(again.autoPriority() == false, "不改变自动优先");

        AppState cancelledAgain = service.cancel(again.id(), "这次没看", second.revision());
        t.equal(VisitStatus.CANCELLED, visit(cancelledAgain, again.id()).status(),
                "回诊资格冻结后本次取消，不影响后续重新判定");
        advanceClock(service, java.time.Duration.between(
                service.state().clock().now(), actual.plusHours(24)).getSeconds());
        AppState boundary = service.register(
                first.patientId(), null, null, service.state().revision());
        Visit atBoundary = boundary.visits().get(boundary.visits().size() - 1);
        t.check(atBoundary.autoReturn(), "整 24 小时整仍算回诊（[T-24h, T)）");
        t.equal("4003", display(atBoundary), "边界回诊后缀 003");
        AppState cancelBoundary = service.cancel(atBoundary.id(), "边界取消", boundary.revision());
        t.equal(VisitStatus.CANCELLED, visit(cancelBoundary, atBoundary.id()).status(), "边界回诊取消");
        advanceClock(service, 1);
        AppState out = service.register(
                first.patientId(), null, null, service.state().revision());
        Visit outside = out.visits().get(out.visits().size() - 1);
        t.check(!outside.autoReturn(), "早 1 秒：超过 24 小时窗口不再自动回诊");
        t.equal("3004", display(outside), "超窗后回到普通初诊前缀 3");

        Visit neverSeen = register(service, "只叫号未接诊");
        checkIn(service, neverSeen);
        service.call(neverSeen.id(), service.state().revision());
        service.noShow(neverSeen.id(), service.state().revision());
        AppState afterNoShow = service.requeue(neverSeen.id(), service.state().revision());
        checkInExists(afterNoShow, neverSeen.id());
        AppState cancelled = service.cancel(neverSeen.id(), "离开", service.state().revision());
        AppState outState = service.register(
                neverSeen.patientId(), null, null, cancelled.revision());
        Visit retry = outState.visits().get(outState.visits().size() - 1);
        t.check(!retry.autoReturn(), "被叫号但从未开始接诊的人不获得回诊资格");

        Visit frozen = register(service, "冻结资格", LocalDate.of(1946, 1, 1));
        t.check(frozen.autoPriority(), "冻结：80 岁自动优先在挂号时成立");
        advanceClock(service, 2L * 365L * 86400L);
        t.check(visit(service.state(), frozen.id()).autoPriority(), "挂号后时间推移不重算冻结优先标记");
        InvariantChecker.requireValid(service.state());
    }

    private void exampleAndResetOverwriteBusinessButRevisionAdvances() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        service.loadExample(service.state().revision());
        int revAfterExample = service.state().revision();
        setOperator(service, "被重置的人");
        advanceClock(service, 99);
        int beforeReset = service.state().revision();
        t.throwsOpd(OpdError.RESET_CONFIRM_REQUIRED, () -> service.reset(false, beforeReset),
                "未确认重置必须拒绝");
        t.equal(beforeReset, service.state().revision(), "拒绝重置不改 revision");
        AppState reset = service.reset(true, beforeReset);
        t.equal(AppState.initial().withRevision(beforeReset + 1), reset,
                "确认重置得到空初态且 revision 不回退");
        t.equal(beforeReset + 1, reset.revision(), "重置只推进一次版本");
        t.equal(revAfterExample, 1, "载入示例从初态只推进一次版本");
        t.equal(AppState.initial().clock(), reset.clock(), "重置恢复默认虚拟时钟");
        t.equal(AppState.DEFAULT_OPERATOR, reset.operator(), "重置恢复默认操作员");
        t.equal(1L, reset.nextSuffix(), "重置恢复统一后缀计数为 1");
        t.check(reset.visits().isEmpty() && reset.audit().isEmpty(), "重置清空业务与审计");
        InvariantChecker.requireValid(reset);
    }

    private void unicodeWhitespaceReasonsAreStrippedAndBlankReasonsRejected() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        Visit a = register(service, "空白原因");
        checkIn(service, a);
        AppState s = service.state();
        t.throwsOpd(OpdError.REASON_REQUIRED,
                () -> service.changePriority(a.id(), true, "\u3000\u2003 \t\n", s.revision()),
                "Unicode 空白原因仍视为空");
        t.throwsOpd(OpdError.REASON_REQUIRED,
                () -> service.cancel(a.id(), "\u3000 \n", s.revision()),
                "退号原因 Unicode 空白仍视为空");
        t.equal(s, service.state(), "空原因被拒后完整状态不变");
        AppState raised = service.changePriority(a.id(), true, "\u3000临床需要\u3000", s.revision());
        t.equal("临床需要", lastAudit(raised).reason(), "原因首尾 Unicode 空白被剥离");
        t.equal("1001", display(visit(raised, a.id())), "改优先后前缀 1");
    }

    private void invalidOperationsLeaveStateStoredStateAndAuditUntouched() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        Visit a = register(service, "甲");
        Visit b = register(service, "乙");
        Visit c = register(service, "丙");
        Visit d = register(service, "丁");
        Visit e = register(service, "戊");
        checkIn(service, a);
        checkIn(service, b);
        checkIn(service, c);
        checkIn(service, e);
        service.call(a.id(), service.state().revision());
        service.startConsultation(a.id(), service.state().revision());
        service.hold(c.id(), service.state().revision());
        int revision = service.state().revision();
        final int beforeRev = revision;

        assertInvalid(service, repo, OpdError.ACTION_NOT_ALLOWED, "在诊时叫下一位",
                () -> service.call(b.id(), beforeRev));
        assertInvalid(service, repo, OpdError.ACTION_NOT_ALLOWED, "挂起者不能叫号",
                () -> service.call(c.id(), beforeRev));
        assertInvalid(service, repo, OpdError.VISIT_NOT_FOUND, "未知就诊不能叫号",
                () -> service.call("missing", beforeRev));
        assertInvalid(service, repo, OpdError.ACTION_NOT_ALLOWED, "候诊者不能重呼",
                () -> service.reCall(b.id(), beforeRev));
        assertInvalid(service, repo, OpdError.ACTION_NOT_ALLOWED, "候诊者不能开始接诊",
                () -> service.startConsultation(b.id(), beforeRev));
        assertInvalid(service, repo, OpdError.ACTION_NOT_ALLOWED, "候诊者不能过号",
                () -> service.noShow(b.id(), beforeRev));
        assertInvalid(service, repo, OpdError.ACTION_NOT_ALLOWED, "候诊者不能恢复候诊",
                () -> service.requeue(b.id(), beforeRev));
        assertInvalid(service, repo, OpdError.ACTION_NOT_ALLOWED, "候诊者不能完成",
                () -> service.complete(b.id(), beforeRev));
        assertInvalid(service, repo, OpdError.ACTION_NOT_ALLOWED, "待签到不能开始接诊",
                () -> service.startConsultation(d.id(), beforeRev));
        assertInvalid(service, repo, OpdError.ACTION_NOT_ALLOWED, "待签到不能挂起",
                () -> service.hold(d.id(), beforeRev));
        assertInvalid(service, repo, OpdError.ACTION_NOT_ALLOWED, "就诊中不能改优先",
                () -> service.changePriority(a.id(), false, "原因", beforeRev));
        assertInvalid(service, repo, OpdError.ACTION_NOT_ALLOWED, "已上屏准备者不能改优先",
                () -> service.changePriority(b.id(), true, "原因", beforeRev));
        assertInvalid(service, repo, OpdError.ACTION_NOT_ALLOWED, "挂起者不能改优先",
                () -> service.changePriority(c.id(), false, "原因", beforeRev));
        assertInvalid(service, repo, OpdError.ACTION_NOT_ALLOWED, "非待签到不能签到",
                () -> service.checkIn(b.id(), beforeRev));
        assertInvalid(service, repo, OpdError.ACTION_NOT_ALLOWED, "候诊者不能召回",
                () -> service.recall(b.id(), beforeRev));
        assertInvalid(service, repo, OpdError.ACTION_NOT_ALLOWED, "就诊中不能退号",
                () -> service.cancel(a.id(), "原因", beforeRev));
        assertInvalid(service, repo, OpdError.REASON_REQUIRED, "退号缺原因",
                () -> service.cancel(b.id(), null, beforeRev));
        assertInvalid(service, repo, OpdError.REASON_REQUIRED, "退号空原因",
                () -> service.cancel(b.id(), "   ", beforeRev));
        assertInvalid(service, repo, OpdError.PRIORITY_UNCHANGED, "改优先无变化",
                () -> service.changePriority(e.id(), false, "无变化", beforeRev));
        assertInvalid(service, repo, OpdError.REASON_REQUIRED, "改优先空原因",
                () -> service.changePriority(e.id(), true, "  \t ", beforeRev));
        assertInvalid(service, repo, OpdError.NO_MANUAL_OVERRIDE, "无覆盖恢复自动",
                () -> service.restoreAuto(e.id(), "恢复", beforeRev));
        assertInvalid(service, repo, OpdError.DUPLICATE_ACTIVE_VISIT, "就诊中重复活动挂号",
                () -> service.register(a.patientId(), null, null, beforeRev));
        assertInvalid(service, repo, OpdError.DUPLICATE_ACTIVE_VISIT, "待签到重复活动挂号",
                () -> service.register(d.patientId(), null, null, beforeRev));
        assertInvalid(service, repo, OpdError.RESET_CONFIRM_REQUIRED, "重置未确认",
                () -> service.reset(false, beforeRev));
        assertInvalid(service, repo, OpdError.VALIDATION_ERROR, "注册字段二选一不能都空",
                () -> service.register(null, null, null, beforeRev));
        assertInvalid(service, repo, OpdError.VALIDATION_ERROR, "注册字段二选一不能同时给",
                () -> service.register(a.patientId(),
                        new OpdService.NewPatient("新", Sex.UNSPECIFIED, LocalDate.of(1990, 1, 1)),
                        null, beforeRev));
        assertInvalid(service, repo, OpdError.VALIDATION_ERROR, "新患者姓名不能为空",
                () -> service.register(null,
                        new OpdService.NewPatient("  ", Sex.UNSPECIFIED, LocalDate.of(1990, 1, 1)),
                        null, beforeRev));
        assertInvalid(service, repo, OpdError.VALIDATION_ERROR, "新患者性别不能为空",
                () -> service.register(null,
                        new OpdService.NewPatient("新", null, LocalDate.of(1990, 1, 1)),
                        null, beforeRev));
        assertInvalid(service, repo, OpdError.VALIDATION_ERROR, "新患者生日不能为空",
                () -> service.register(null,
                        new OpdService.NewPatient("新", Sex.UNSPECIFIED, null),
                        null, beforeRev));
        assertInvalid(service, repo, OpdError.VALIDATION_ERROR, "未知既有患者",
                () -> service.register("missing", null, null, beforeRev));
        assertInvalid(service, repo, OpdError.VALIDATION_ERROR, "快进 0 秒",
                () -> service.advanceClock(0, beforeRev));
        assertInvalid(service, repo, OpdError.VALIDATION_ERROR, "快进负秒",
                () -> service.advanceClock(-1, beforeRev));
        assertInvalid(service, repo, OpdError.VALIDATION_ERROR, "空虚拟时刻",
                () -> service.setClock(null, beforeRev));
        assertInvalid(service, repo, OpdError.VALIDATION_ERROR, "空操作员",
                () -> service.setOperator("  ", beforeRev));
        assertInvalid(service, repo, OpdError.REVISION_CONFLICT, "过期版本",
                () -> service.advanceClock(1, beforeRev - 1));

        OpdService empty = new OpdService(new MemoryRepository(), new TestIds(), TestKit.FIXED_SYSTEM);
        AppState emptyBefore = empty.state();
        t.throwsOpd(OpdError.VISIT_NOT_FOUND, () -> empty.complete("missing", 0),
                "全空状态完成不存在的就诊");
        t.equal(emptyBefore, empty.state(), "全空状态未知就诊拒绝后不变");
    }

    private void failedSaveLeavesMemoryAndStoredStateUntouched() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        register(service, "保存失败测试");
        AppState before = service.state();
        int saves = repo.saves;
        repo.failNextSave = true;
        t.throwsType(StateStoreException.class,
                () -> service.advanceClock(1, before.revision()),
                "仓储保存失败应向上报告");
        t.equal(before, service.state(), "保存失败不发布内存状态");
        t.equal(before.revision(), service.state().revision(), "保存失败不推进 revision");
        t.equal(before, repo.stored, "保存失败时仓储旧快照不变");
        t.equal(saves, repo.saves, "保存失败不计成功保存");
        AppState retried = service.advanceClock(1, before.revision());
        t.equal(before.revision() + 1, retried.revision(), "同版本重试保存成功后推进一次");
        t.equal(before.clock().now().plusSeconds(1), retried.clock().now(),
                "重试使用原命令且只快进一次");
        t.equal(saves + 1, repo.saves, "重试成功只保存一次");
    }

    private void concurrentWritersSerializeOnRevision() {
        MemoryRepository repo = new MemoryRepository();
        OpdService service = new OpdService(repo, new TestIds(), TestKit.FIXED_SYSTEM);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CyclicBarrier gate = new CyclicBarrier(3);
        try {
            Callable<String> command = () -> {
                gate.await(3, TimeUnit.SECONDS);
                try {
                    return "OK:" + service.advanceClock(5, 0).revision();
                } catch (OpdException error) {
                    return error.code().name();
                }
            };
            Future<String> first = pool.submit(command);
            Future<String> second = pool.submit(command);
            gate.await(3, TimeUnit.SECONDS);
            String one = first.get(3, TimeUnit.SECONDS);
            String two = second.get(3, TimeUnit.SECONDS);
            t.check((one.equals("OK:1") && two.equals("REVISION_CONFLICT"))
                            || (two.equals("OK:1") && one.equals("REVISION_CONFLICT")),
                    "同版本并发写恰有一个成功、一个 REVISION_CONFLICT: " + one + "," + two);
            t.equal(1, service.state().revision(), "并发两写只推进一次 revision");
            t.equal(VirtualClock.INITIAL.plusSeconds(5), service.state().clock().now(),
                    "成功命令只快进一次");
            t.equal(1, repo.saves, "并发两写只保存一次");
            t.check(service.state().audit().isEmpty(), "调钟不追加业务审计");
        } catch (Exception error) {
            throw new AssertionError("并发测试执行失败", error);
        } finally {
            pool.shutdownNow();
        }
    }

    private void assertInvalid(
            OpdService service,
            MemoryRepository repo,
            OpdError expected,
            String message,
            TestKit.ThrowingRunnable action
    ) {
        AppState before = service.state();
        int saves = repo.saves;
        t.throwsOpd(expected, action, message);
        t.check(before.equals(service.state()),
                message + "：患者/就诊/队列/审计/revision 均不变");
        t.check(before.equals(repo.stored), message + "：仓储快照不变");
        t.check(repo.saves == saves, message + "：未发生成功保存");
    }

    private void checkInExists(AppState state, String visitId) {
        t.check(state.visits().stream().anyMatch(v -> v.id().equals(visitId)),
                "测试辅助：就诊应存在 " + visitId);
    }

    private static Visit register(OpdService service, String name) {
        return register(service, name, LocalDate.of(1990, 1, 1));
    }

    private static Visit register(OpdService service, String name, LocalDate birthDate) {
        AppState before = service.state();
        AppState after = service.register(
                null,
                new OpdService.NewPatient(name, Sex.UNSPECIFIED, birthDate),
                null,
                before.revision());
        return after.visits().get(after.visits().size() - 1);
    }

    private static Visit registerExisting(OpdService service, String patientId) {
        AppState after = service.register(
                patientId, null, null, service.state().revision());
        return after.visits().get(after.visits().size() - 1);
    }

    private static AppState checkIn(OpdService service, Visit visit) {
        return service.checkIn(visit.id(), service.state().revision());
    }

    private static AppState hold(OpdService service, Visit visit) {
        return service.hold(visit.id(), service.state().revision());
    }

    private static AppState recall(OpdService service, Visit visit) {
        return service.recall(visit.id(), service.state().revision());
    }

    private static AppState complete(OpdService service, Visit visit) {
        return service.complete(visit.id(), service.state().revision());
    }

    private static AppState setClock(OpdService service, ZonedDateTime time) {
        return service.setClock(time, service.state().revision());
    }

    private static AppState advanceClock(OpdService service, long seconds) {
        return service.advanceClock(seconds, service.state().revision());
    }

    private static AppState setOperator(OpdService service, String name) {
        return service.setOperator(name, service.state().revision());
    }

    private static Visit visit(AppState state, String visitId) {
        return state.visits().stream()
                .filter(item -> item.id().equals(visitId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未找到测试就诊: " + visitId));
    }

    private static Patient patient(AppState state, String patientId) {
        return state.patients().stream()
                .filter(item -> item.id().equals(patientId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未找到测试患者: " + patientId));
    }

    private static String display(Visit visit) {
        return Numbering.displayNumber(visit.suffix(), visit.category());
    }

    private static List<String> displays(AppState state, List<String> visitIds) {
        return visitIds.stream().map(id -> display(visit(state, id))).toList();
    }

    private static List<AllowedAction> nonWaitingActions(AppState state, Visit visit) {
        return QueueEngine.allowedActions(state, visit).stream()
                .filter(a -> a != AllowedAction.HOLD
                        && a != AllowedAction.CHANGE_PRIORITY
                        && a != AllowedAction.RESTORE_AUTO
                        && a != AllowedAction.CANCEL
                        && a != AllowedAction.CALL)
                .toList();
    }

    private static AuditEntry lastAudit(AppState state) {
        return state.audit().get(state.audit().size() - 1);
    }

    private static final class MemoryRepository implements StateRepository {
        private AppState stored = AppState.initial();
        private int saves;
        private boolean failNextSave;

        @Override
        public LoadResult load() {
            return new LoadResult(stored, null);
        }

        @Override
        public void save(AppState state) {
            if (failNextSave) {
                failNextSave = false;
                throw new StateStoreException("测试注入的保存失败");
            }
            stored = state;
            saves++;
        }
    }

    private static final class TestIds implements IdGenerator {
        private int next;

        TestIds() {
            this(1);
        }

        TestIds(int start) {
            this.next = start;
        }

        @Override
        public String next(String prefix) {
            return String.format(Locale.ROOT, "%s-test-%03d", prefix, next++);
        }
    }
}
