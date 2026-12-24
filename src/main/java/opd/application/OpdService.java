package opd.application;

import java.time.DateTimeException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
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
import opd.domain.rules.PatientNumbering;
import opd.domain.rules.QueueEngine;

public final class OpdService {
    private final StateRepository repository;
    private final IdGenerator idGenerator;
    private final Clock systemClock;
    private final String loadNotice;
    private AppState state;

    public OpdService(StateRepository repository) {
        this(repository, prefix -> prefix + "-" + UUID.randomUUID(), Clock.systemUTC());
    }

    public OpdService(StateRepository repository, IdGenerator idGenerator) {
        this(repository, idGenerator, Clock.systemUTC());
    }

    public OpdService(StateRepository repository, IdGenerator idGenerator, Clock systemClock) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.idGenerator = Objects.requireNonNull(idGenerator, "idGenerator");
        this.systemClock = Objects.requireNonNull(systemClock, "systemClock");
        StateRepository.LoadResult loaded = repository.load();
        InvariantChecker.requireValid(loaded.state());
        this.state = syncClock(loaded.state());
        this.loadNotice = loaded.notice();
    }

    public record NewPatient(String name, Sex sex, LocalDate birthDate) {
    }

    public synchronized AppState state() {
        refreshClock();
        return state;
    }

    public synchronized void assertRevision(int expectedRevision) {
        requireRevision(expectedRevision);
    }

    public String loadNotice() {
        return loadNotice;
    }

    public synchronized AppState register(
            String patientId,
            NewPatient newPatient,
            ZonedDateTime plannedAt,
            int expectedRevision
    ) {
        requireRevision(expectedRevision);
        boolean existing = patientId != null;
        boolean creating = newPatient != null;
        if (existing == creating) {
            throw validation("patientId", "patientId 与 newPatient 必须二选一");
        }

        List<Patient> patients = new ArrayList<>(state.patients());
        Patient patient;
        if (existing) {
            if (patientId.isBlank()) {
                throw validation("patientId", "patientId 不能为空");
            }
            patient = patients.stream()
                    .filter(item -> item.id().equals(patientId))
                    .findFirst()
                    .orElseThrow(() -> validation("patientId", "患者不存在"));
        } else {
            if (newPatient.name() == null || newPatient.name().isBlank()) {
                throw validation("name", "姓名不能为空");
            }
            if (newPatient.sex() == null) {
                throw validation("sex", "性别不能为空");
            }
            if (newPatient.birthDate() == null) {
                throw validation("birthDate", "出生日期不能为空");
            }
            // 新患者按患者列表顺序编号（P0001…）；失败不占号，visitId 仍由可注入生成器产生。
            patient = new Patient(
                    PatientNumbering.next(patients),
                    newPatient.name(),
                    newPatient.sex(),
                    newPatient.birthDate());
            patients.add(patient);
        }

        if (state.visits().stream().anyMatch(visit ->
                visit.patientId().equals(patient.id())
                        && !visit.status().isTerminal())) {
            throw new OpdException(
                    OpdError.DUPLICATE_ACTIVE_VISIT,
                    "该患者已有未完成挂号",
                    "patientId");
        }

        ZonedDateTime now = state.clock().now();
        List<ZonedDateTime> history = state.visits().stream()
                .filter(visit -> visit.patientId().equals(patient.id()))
                .map(Visit::actualStartAt)
                .filter(Objects::nonNull)
                .toList();
        String visitId = idGenerator.next("v");
        Numbering.Issued issued;
        try {
            issued = Numbering.register(
                    visitId, patient, state.nextSuffix(), now, plannedAt, history);
        } catch (DateTimeException | IllegalArgumentException error) {
            throw validation("birthDate", error.getMessage());
        }

        Visit visit = issued.visit();
        List<Visit> visits = new ArrayList<>(state.visits());
        visits.add(visit);
        AuditEntry auditEntry = new AuditEntry(
                state.audit().size() + 1L,
                now,
                state.operator(),
                AuditAction.REGISTER,
                visit.id(),
                Numbering.displayNumber(visit.suffix(), QueueCategory.STANDARD_FIRST),
                Numbering.displayNumber(visit.suffix(), visit.category()),
                QueueCategory.STANDARD_FIRST,
                visit.category(),
                null,
                visit.status(),
                null,
                null,
                null);
        List<AuditEntry> audit = new ArrayList<>(state.audit());
        audit.add(auditEntry);

        return commit(state.withData(
                issued.nextSuffix(),
                patients,
                visits,
                state.queues(),
                state.finalOrder(),
                audit));
    }

    public synchronized AppState checkIn(String visitId, int expectedRevision) {
        requireRevision(expectedRevision);
        return commit(QueueEngine.checkIn(state, visitId));
    }

    public synchronized AppState hold(String visitId, int expectedRevision) {
        requireRevision(expectedRevision);
        return commit(QueueEngine.hold(state, visitId));
    }

    public synchronized AppState recall(String visitId, int expectedRevision) {
        requireRevision(expectedRevision);
        return commit(QueueEngine.recall(state, visitId));
    }

    public synchronized AppState call(String visitId, int expectedRevision) {
        requireRevision(expectedRevision);
        return commit(QueueEngine.call(state, visitId));
    }

    public synchronized AppState reCall(String visitId, int expectedRevision) {
        requireRevision(expectedRevision);
        return commit(QueueEngine.reCall(state, visitId));
    }

    public synchronized AppState startConsultation(String visitId, int expectedRevision) {
        requireRevision(expectedRevision);
        return commit(QueueEngine.startConsultation(state, visitId));
    }

    public synchronized AppState noShow(String visitId, int expectedRevision) {
        requireRevision(expectedRevision);
        return commit(QueueEngine.noShow(state, visitId));
    }

    public synchronized AppState requeue(String visitId, int expectedRevision) {
        requireRevision(expectedRevision);
        return commit(QueueEngine.requeue(state, visitId));
    }

    public synchronized AppState cancel(String visitId, String reason, int expectedRevision) {
        requireRevision(expectedRevision);
        return commit(QueueEngine.cancel(state, visitId, reason));
    }

    public synchronized AppState changePriority(
            String visitId,
            boolean priority,
            String reason,
            int expectedRevision
    ) {
        requireRevision(expectedRevision);
        return commit(QueueEngine.changePriority(state, visitId, priority, reason));
    }

    public synchronized AppState restoreAuto(
            String visitId,
            String reason,
            int expectedRevision
    ) {
        requireRevision(expectedRevision);
        return commit(QueueEngine.restoreAuto(state, visitId, reason));
    }

    public synchronized AppState complete(String visitId, int expectedRevision) {
        requireRevision(expectedRevision);
        return commit(QueueEngine.complete(state, visitId));
    }

    public synchronized AppState setClock(ZonedDateTime now, int expectedRevision) {
        requireRevision(expectedRevision);
        if (now == null) {
            throw validation("now", "虚拟时刻不能为空");
        }
        try {
            return commit(state.withClock(state.clock().set(now, systemNow())));
        } catch (DateTimeException | ArithmeticException error) {
            throw validation("now", "虚拟时刻超出可表示范围");
        }
    }

    public synchronized AppState advanceClock(long seconds, int expectedRevision) {
        requireRevision(expectedRevision);
        if (seconds <= 0) {
            throw validation("seconds", "快进秒数必须为正整数");
        }
        try {
            return commit(state.withClock(state.clock().advance(seconds, systemNow())));
        } catch (DateTimeException | ArithmeticException error) {
            throw validation("seconds", "快进秒数超出可表示范围");
        }
    }

    /** 清除时间偏移，立即回到服务端系统时间并继续自然走动。 */
    public synchronized AppState restoreClock(int expectedRevision) {
        requireRevision(expectedRevision);
        return commit(state.withClock(state.clock().restore(systemNow())));
    }

    public synchronized AppState setOperator(String name, int expectedRevision) {
        requireRevision(expectedRevision);
        if (name == null || name.isBlank()) {
            throw validation("name", "操作员不能为空");
        }
        return commit(state.withOperator(name));
    }

    public synchronized AppState loadExample(int expectedRevision) {
        requireRevision(expectedRevision);
        return commit(DemoFixture.example());
    }

    public synchronized AppState reset(boolean confirm, int expectedRevision) {
        requireRevision(expectedRevision);
        if (!confirm) {
            throw new OpdException(
                    OpdError.RESET_CONFIRM_REQUIRED,
                    "重置需要明确确认",
                    "confirm");
        }
        return commit(AppState.initial());
    }

    private AppState commit(AppState candidate) {
        AppState next = syncClock(candidate).withRevision(state.revision() + 1);
        InvariantChecker.requireValid(next);
        repository.save(next);
        state = next;
        return next;
    }

    private void requireRevision(int expectedRevision) {
        refreshClock();
        if (expectedRevision != state.revision()) {
            throw new OpdException(
                    OpdError.REVISION_CONFLICT,
                    "版本已过期，请刷新后重试");
        }
    }

    private ZonedDateTime systemNow() {
        return ZonedDateTime.now(systemClock)
                .withZoneSameInstant(VirtualClock.ZONE)
                .truncatedTo(ChronoUnit.SECONDS);
    }

    private AppState syncClock(AppState value) {
        return value.withClock(value.clock().sync(systemNow()));
    }

    private void refreshClock() {
        state = syncClock(state);
    }

    private static OpdException validation(String field, String message) {
        return new OpdException(OpdError.VALIDATION_ERROR, message, field);
    }
}
