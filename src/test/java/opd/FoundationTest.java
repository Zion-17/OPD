package opd;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.List;
import opd.application.OpdService;
import opd.application.StateRepository;
import opd.domain.model.AppState;
import opd.domain.model.Patient;
import opd.domain.model.QueueCategory;
import opd.domain.model.Sex;
import opd.domain.model.VirtualClock;
import opd.domain.model.Visit;
import opd.domain.model.VisitStatus;
import opd.domain.rules.AgePriorityPolicy;
import opd.domain.rules.Numbering;
import opd.domain.rules.PatientAge;
import opd.domain.rules.PatientNumbering;
import opd.domain.rules.ReturnVisitPolicy;
import opd.http.HttpApp;

public final class FoundationTest {
    private static int checks;

    private FoundationTest() {
    }

    public static void main(String[] args) throws Exception {
        agePriorityUsesRegistrationDayAndFrozenThreshold();
        patientAgeDisplayUsesVirtualDate();
        returnVisitUsesHalfOpenTwentyFourHourWindow();
        numberingUsesOneSuffixAndFourPrefixes();
        patientNumberingIsSequentialAndReadable();
        registrationFreezesEligibilityAndRejectsWithoutConsumingSuffix();
        clockDefaultsToShanghaiAndIsImmutable();
        healthEndpointStartsOnLoopback();
        System.out.println("PASS FoundationTest: " + checks + " checks");
    }

    private static void patientAgeDisplayUsesVirtualDate() {
        LocalDate today = LocalDate.of(2026, 12, 21);
        check(Integer.valueOf(36).equals(
                        PatientAge.completedYears(LocalDate.of(1990, 1, 1), today)),
                "展示年龄按虚拟日期计算周岁");
        check(Integer.valueOf(79).equals(
                        PatientAge.completedYears(LocalDate.of(1946, 12, 22), today)),
                "展示年龄在生日前一天仍少一岁");
        check(Integer.valueOf(80).equals(
                        PatientAge.completedYears(LocalDate.of(1946, 12, 21), today)),
                "展示年龄在生日当天加一岁");
        check(PatientAge.completedYears(LocalDate.of(2020, 2, 29), LocalDate.of(2100, 2, 28)) == null,
                "2 月 29 日出生者的展示年龄在歧义日不猜测");
        check(Integer.valueOf(80).equals(
                        PatientAge.completedYears(LocalDate.of(2020, 2, 29), LocalDate.of(2100, 3, 1))),
                "2 月 29 日出生者在歧义日后周岁确定");
        check(PatientAge.completedYears(LocalDate.of(1990, 1, 1), LocalDate.of(1989, 12, 31)) == null,
                "虚拟日期早于出生日期时展示年龄为空");
    }

    private static void agePriorityUsesRegistrationDayAndFrozenThreshold() {
        LocalDate registrationDate = LocalDate.of(2026, 12, 21);
        check(!AgePriorityPolicy.isPriority(LocalDate.of(1947, 12, 21), registrationDate),
                "79 岁不自动优先");
        check(!AgePriorityPolicy.isPriority(LocalDate.of(1946, 12, 22), registrationDate),
                "80 岁生日前一天不自动优先");
        check(AgePriorityPolicy.isPriority(LocalDate.of(1946, 12, 21), registrationDate),
                "80 岁生日当天自动优先");
        check(AgePriorityPolicy.isPriority(LocalDate.of(1946, 12, 20), registrationDate),
                "已超过 80 岁自动优先");
        checkThrows(IllegalArgumentException.class,
                () -> AgePriorityPolicy.isPriority(LocalDate.of(1946, 12, 21),
                        LocalDate.of(1946, 12, 20)),
                "挂号日期早于出生日期应拒绝");

        check(!AgePriorityPolicy.isPriority(LocalDate.of(2020, 2, 29), LocalDate.of(2100, 2, 27)),
                "2 月 29 日出生者在歧义日前一天未满 80 岁");
        checkThrows(IllegalArgumentException.class,
                () -> AgePriorityPolicy.isPriority(LocalDate.of(2020, 2, 29),
                        LocalDate.of(2100, 2, 28)),
                "2 月 29 日规则未定，非闰年当天应拒绝猜测");
        check(AgePriorityPolicy.isPriority(LocalDate.of(2020, 2, 29), LocalDate.of(2100, 3, 1)),
                "2 月 29 日出生者在歧义日之后已满 80 岁");
    }

    private static void returnVisitUsesHalfOpenTwentyFourHourWindow() {
        ZonedDateTime at = ZonedDateTime.of(
                2026, 12, 21, 10, 0, 0, 0, VirtualClock.ZONE);
        check(ReturnVisitPolicy.isReturnVisit(List.of(at.minusHours(24)), at),
                "整 24 小时算回诊");
        check(!ReturnVisitPolicy.isReturnVisit(List.of(at.minusHours(24).minusSeconds(1)), at),
                "早 1 秒不算回诊");
        check(ReturnVisitPolicy.isReturnVisit(List.of(at.minusSeconds(1)), at),
                "挂号前 1 秒仍算回诊");
        check(!ReturnVisitPolicy.isReturnVisit(List.of(at), at),
                "恰好等于挂号时刻不算回诊");
        check(!ReturnVisitPolicy.isReturnVisit(List.of(at.plusSeconds(1)), at),
                "未来时刻不算回诊");
        check(!ReturnVisitPolicy.isReturnVisit(List.of(), at),
                "没有实际接诊记录不算回诊");
        check(ReturnVisitPolicy.isReturnVisit(
                        List.of(at.minusHours(30), at.minusHours(23)), at),
                "多条历史任一条在窗口内即算回诊");
        check(ReturnVisitPolicy.isReturnVisit(
                        List.of(at.minusHours(24).withZoneSameInstant(ZoneOffset.UTC)), at),
                "同一时刻的不同偏移表示应正常比较");
    }

    private static void numberingUsesOneSuffixAndFourPrefixes() {
        check("001".equals(Numbering.formatSuffix(1)), "1 补齐为 001");
        check("099".equals(Numbering.formatSuffix(99)), "99 补齐为 099");
        check("999".equals(Numbering.formatSuffix(999)), "999 不截断");
        check("1000".equals(Numbering.formatSuffix(1000)), "1000 自然增位");
        check("12345678".equals(Numbering.formatSuffix(12345678)), "大后缀不截断");
        checkThrows(IllegalArgumentException.class, () -> Numbering.formatSuffix(0),
                "后缀 0 应拒绝");
        checkThrows(IllegalArgumentException.class, () -> Numbering.formatSuffix(-1),
                "负后缀应拒绝");

        List<QueueCategory> rotationOrder = Arrays.asList(QueueCategory.values());
        check(rotationOrder.equals(List.of(
                        QueueCategory.PRIORITY_FIRST,
                        QueueCategory.STANDARD_FIRST,
                        QueueCategory.PRIORITY_RETURN,
                        QueueCategory.STANDARD_RETURN)),
                "枚举声明顺序保持稳定，仅供迭代；最终顺序由 QueueEngine 显式分组");
        check(QueueCategory.of(true, false) == QueueCategory.PRIORITY_FIRST, "优先初诊前缀 1");
        check(QueueCategory.of(false, false) == QueueCategory.STANDARD_FIRST, "普通初诊前缀 3");
        check(QueueCategory.of(true, true) == QueueCategory.PRIORITY_RETURN, "优先回诊前缀 2");
        check(QueueCategory.of(false, true) == QueueCategory.STANDARD_RETURN, "普通回诊前缀 4");

        long suffix = 7;
        check("1007".equals(Numbering.displayNumber(suffix, QueueCategory.PRIORITY_FIRST)),
                "优先初诊显示号");
        check("3007".equals(Numbering.displayNumber(suffix, QueueCategory.STANDARD_FIRST)),
                "普通初诊显示号");
        check("2007".equals(Numbering.displayNumber(suffix, QueueCategory.PRIORITY_RETURN)),
                "优先回诊显示号");
        check("4007".equals(Numbering.displayNumber(suffix, QueueCategory.STANDARD_RETURN)),
                "普通回诊显示号");
    }

    private static void patientNumberingIsSequentialAndReadable() {
        check("P0001".equals(PatientNumbering.format(1)), "患者编号 1 补零为 P0001");
        check("P0042".equals(PatientNumbering.format(42)), "患者编号 42 补零为 P0042");
        check("P9999".equals(PatientNumbering.format(9999)), "患者编号 9999 保持四位");
        check("P10000".equals(PatientNumbering.format(10000)), "患者编号超过四位自然增位");
        checkThrows(IllegalArgumentException.class, () -> PatientNumbering.format(0),
                "患者编号 0 应拒绝");
        check("P0001".equals(PatientNumbering.next(List.of())), "空患者列表从 P0001 开始");
        check("P0002".equals(PatientNumbering.next(List.of(
                        patient("P0001")))), "已有 P0001 时下一个为 P0002");
        check("P0018".equals(PatientNumbering.next(List.of(
                        patient("P0017")))), "已有 P0017 时下一个为 P0018");
        check("P0001".equals(PatientNumbering.next(List.of(
                        patient("p-example-01")))), "非 P 格式的旧ID不参与顺序编号");
        check(PatientNumbering.allCurrentFormat(List.of(
                        patient("P0001"), patient("P10000"))), "P0001 与 P10000 都是当前格式");
        check(!PatientNumbering.allCurrentFormat(List.of(
                        patient("P0001"), patient("p-example-01"))), "混有旧格式ID需要迁移");
        check(!PatientNumbering.allCurrentFormat(List.of(
                        patient("P1"))), "P1 位数不足不算当前格式");
        check("P0002".equals(PatientNumbering.next(List.of(
                        patient("P0001"),
                        patient("p-0ad7e70f-54a1-414b-bd41-f029e58d3006")))),
                "旧版 p-UUID 不参与顺序编号");
        check("P0004".equals(PatientNumbering.next(List.of(
                        patient("P0001"), patient("P0003")))),
                "下一个编号取现有 P 编号最大值加一，不填补空洞");
    }

    private static Patient patient(String id) {
        return new Patient(id, "编号测试", Sex.UNSPECIFIED, LocalDate.of(1990, 1, 1));
    }

    private static void registrationFreezesEligibilityAndRejectsWithoutConsumingSuffix() {
        ZonedDateTime at = VirtualClock.initial().now();
        Patient senior = new Patient("p-001", "虚构甲", Sex.FEMALE, LocalDate.of(1946, 12, 21));
        List<ZonedDateTime> qualifyingHistory = List.of(at.minusHours(24));

        Numbering.Issued issued = Numbering.register(
                "v-001", senior, 1, at, null, qualifyingHistory);
        Visit visit = issued.visit();
        check(issued.nextSuffix() == 2, "登记成功只把统一后缀推进一位");
        check(visit.suffix() == 1, "就诊保存原始后缀");
        check(visit.autoPriority(), "80 岁标记在挂号时冻结");
        check(visit.autoReturn(), "24 小时整的历史标记在挂号时冻结");
        check(visit.manualPriorityOverride() == null, "新登记没有人工覆盖");
        check(visit.effectivePriority(), "没有人工覆盖时实际优先来自自动标记");
        check(visit.category() == QueueCategory.PRIORITY_RETURN, "两项标记决定优先回诊");
        check("2001".equals(Numbering.displayNumber(visit.suffix(), visit.category())),
                "同一后缀只换前缀");
        check(visit.status() == VisitStatus.PENDING_CHECK_IN, "登记仅进入待签到");
        check(visit.registeredAt().getOffset().equals(ZoneOffset.ofHours(8)),
                "挂号时刻规范为上海偏移");
        check(visit.plannedAt() == null && visit.checkedInAt() == null
                        && visit.heldAt() == null && visit.actualStartAt() == null
                        && visit.completedAt() == null,
                "新登记未发生的时刻保持为空");

        ZonedDateTime later = at.plusHours(25);
        check(!ReturnVisitPolicy.isReturnVisit(qualifyingHistory, later),
                "后来的挂号不再享受该 24 小时历史");
        check(visit.autoPriority() && visit.autoReturn()
                        && visit.category() == QueueCategory.PRIORITY_RETURN
                        && visit.suffix() == 1,
                "时间推移不改已登记就诊的冻结标记、类别与后缀");

        Visit downgraded = withManualOverride(visit, false);
        check(!downgraded.effectivePriority(), "人工覆盖可以降级实际优先");
        check(downgraded.category() == QueueCategory.STANDARD_RETURN, "人工只改优先，不改自动回诊");
        check("4001".equals(Numbering.displayNumber(
                        downgraded.suffix(), downgraded.category())),
                "人工降级只换前缀，后缀仍是 001");
        check(downgraded.autoPriority() && downgraded.autoReturn()
                        && downgraded.suffix() == 1,
                "人工覆盖不改冻结自动标记和原始后缀");
        Visit restored = withManualOverride(downgraded, null);
        check(restored.effectivePriority()
                        && restored.category() == QueueCategory.PRIORITY_RETURN
                        && "2001".equals(Numbering.displayNumber(
                                restored.suffix(), restored.category())),
                "恢复自动回到自动标记派生的类别与前缀");

        Patient ordinary = new Patient("p-002", "虚构乙", Sex.MALE, LocalDate.of(1990, 1, 1));
        long callerCounter = 9;
        checkThrows(IllegalArgumentException.class,
                () -> Numbering.register(" ", ordinary, callerCounter, at, null, List.of()),
                "空就诊 ID 应拒绝");
        check(callerCounter == 9, "失败后调用方后缀计数保持原值");
        checkThrows(IllegalArgumentException.class,
                () -> Numbering.register("v-bad", ordinary, 0, at, null, List.of()),
                "非正数后缀计数器应拒绝");
        check(callerCounter == 9, "非法计数器也不改变调用方后缀计数");

        Numbering.Issued next = Numbering.register(
                "v-002", ordinary, callerCounter, at, at.plusHours(3), List.of());
        check(next.visit().suffix() == 9, "失败后下一次成功仍用原计数器值");
        check(next.nextSuffix() == 10, "成功后计数器只推进一位");
        check(!next.visit().autoPriority() && !next.visit().autoReturn(), "普通患者无自动标记");
        check(next.visit().category() == QueueCategory.STANDARD_FIRST, "普通初诊类别");
        check("3009".equals(Numbering.displayNumber(next.visit().suffix(), next.visit().category())),
                "普通初诊显示号");
        check(next.visit().plannedAt().equals(at.plusHours(3)), "计划时间仅保存展示");
    }

    private static void clockDefaultsToShanghaiAndIsImmutable() {
        VirtualClock clock = VirtualClock.initial();
        check(clock.now().getZone().equals(VirtualClock.ZONE), "虚拟时钟固定上海时区");
        check(clock.now().getOffset().equals(ZoneOffset.ofHours(8)), "虚拟时钟偏移为 +08:00");
        check(clock.now().toLocalDateTime().equals(LocalDateTime.of(2026, 12, 21, 8, 30)),
                "初态虚拟时刻");

        VirtualClock earlier = clock.set(clock.now().minusDays(1));
        check(earlier.now().isBefore(clock.now()), "显式设置允许回拨");
        check(clock.now().toLocalDateTime().equals(LocalDateTime.of(2026, 12, 21, 8, 30)),
                "设置返回新钟，不修改旧值");
        VirtualClock later = clock.advance(90);
        check(later.now().equals(clock.now().plusSeconds(90)), "正整数秒快进");
        check(later.offsetSeconds() == 90, "快进累加时钟偏移量");
        check(clock.offsetSeconds() == 0, "快进不修改旧时钟偏移");
        VirtualClock synced = later.sync(clock.now().plusSeconds(10));
        check(synced.now().equals(clock.now().plusSeconds(100)),
                "按系统时间同步后业务时间等于系统时间加偏移量");
        check(synced.offsetSeconds() == 90, "同步不改变偏移量");
        VirtualClock restored = synced.restore(clock.now().plusSeconds(12));
        check(restored.now().equals(clock.now().plusSeconds(12)),
                "还原系统时间回到系统当前时刻");
        check(restored.offsetSeconds() == 0, "还原系统时间清零偏移量");
        check(restored.followedBySystem(), "偏移为 0 表示跟随系统时间");
        check(clock.now().toLocalDateTime().equals(LocalDateTime.of(2026, 12, 21, 8, 30)),
                "快进返回新钟，不修改旧值");
        checkThrows(IllegalArgumentException.class, () -> clock.advance(0),
                "快进 0 秒应拒绝");
        checkThrows(IllegalArgumentException.class, () -> clock.advance(-1),
                "负秒数应拒绝");

        VirtualClock fromUtc = new VirtualClock(
                clock.now().withZoneSameInstant(ZoneId.of("UTC")));
        check(fromUtc.now().equals(clock.now()), "其他偏移归一为同一上海时刻");
        checkThrows(NullPointerException.class, () -> clock.set(null), "空时刻应拒绝");
    }

    private static Visit withManualOverride(Visit visit, Boolean override) {
        return new Visit(
                visit.id(),
                visit.patientId(),
                visit.suffix(),
                visit.autoPriority(),
                override,
                visit.autoReturn(),
                visit.status(),
                visit.registeredAt(),
                visit.plannedAt(),
                visit.checkedInAt(),
                visit.heldAt(),
                visit.actualStartAt(),
                visit.completedAt()
        );
    }

    private static void healthEndpointStartsOnLoopback() throws Exception {
        StateRepository repository = new StateRepository() {
            @Override
            public LoadResult load() {
                return new LoadResult(AppState.initial(), null);
            }

            @Override
            public void save(AppState state) {
                throw new UnsupportedOperationException("健康探针不写状态");
            }
        };
        OpdService service = new OpdService(repository,
                prefix -> prefix + "-fixed", TestKit.FIXED_SYSTEM);
        try (HttpApp app = new HttpApp(0, service, Path.of("web"))) {
            app.start();
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(2))
                    .build();
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + app.port() + "/api/health"))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(
                    request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

            check(response.statusCode() == 200, "健康探针返回 200");
            check(response.headers().firstValue("Content-Type").orElse("")
                            .startsWith("application/json"),
                    "健康探针响应是 JSON");
            check("{\"ok\":true,\"data\":{\"status\":\"UP\"}}".equals(response.body()),
                    "健康探针响应格式");
        }
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void checkThrows(
            Class<? extends Throwable> expected,
            ThrowingRunnable action,
            String message
    ) {
        checks++;
        try {
            action.run();
        } catch (Throwable thrown) {
            if (expected.isInstance(thrown)) {
                return;
            }
            throw new AssertionError(message + "；期望 " + expected.getSimpleName()
                    + "，实际 " + thrown, thrown);
        }
        throw new AssertionError(message + "；期望 " + expected.getSimpleName() + " 但未抛出");
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
