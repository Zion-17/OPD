package opd.domain.rules;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import opd.domain.model.AppState;
import opd.domain.model.Patient;
import opd.domain.model.QueueCategory;
import opd.domain.model.Sex;
import opd.domain.model.VirtualClock;
import opd.domain.model.Visit;
import opd.domain.model.VisitStatus;

/**
 * 固定示例：四类各 4 人，全部已签到在候诊队中，诊室空闲。
 * 四条基础队列各自按 suffix 数值升序，再固定四类循环：优先患者→普通患者→优先回诊→普通回诊；
 * 四类人数相等时首轮从 1013 开始。首位只是“下一位候选”，需显式叫号与开始接诊。
 */
public final class DemoFixture {
    private static final ZonedDateTime AT = VirtualClock.INITIAL;
    private static final int NEXT_SUFFIX = 17;

    private DemoFixture() {
    }

    public static AppState example() {
        List<Patient> patients = new ArrayList<>();
        for (int suffix = 1; suffix <= 16; suffix++) {
            QueueCategory category = categoryFor(suffix);
            String patientId = PatientNumbering.format(suffix);
            String visitId = String.format(Locale.ROOT, "v-example-%02d", suffix);
            boolean autoPriority = category == QueueCategory.PRIORITY_FIRST
                    || category == QueueCategory.PRIORITY_RETURN;
            patients.add(new Patient(
                    patientId,
                    String.format(Locale.ROOT, "示例患者%02d", suffix),
                    suffix % 2 == 0 ? Sex.FEMALE : Sex.MALE,
                    autoPriority ? LocalDate.of(1946, 1, 1) : LocalDate.of(1990, 1, 1)));
        }

        List<Visit> visits = new ArrayList<>();
        for (int suffix = 1; suffix <= 16; suffix++) {
            QueueCategory category = categoryFor(suffix);
            String patientId = PatientNumbering.format(suffix);
            String visitId = String.format(Locale.ROOT, "v-example-%02d", suffix);
            visits.add(new Visit(
                    visitId,
                    patientId,
                    suffix,
                    category == QueueCategory.PRIORITY_FIRST
                            || category == QueueCategory.PRIORITY_RETURN,
                    null,
                    category == QueueCategory.PRIORITY_RETURN
                            || category == QueueCategory.STANDARD_RETURN,
                    VisitStatus.WAITING,
                    AT,
                    null,
                    AT,
                    null,
                    null,
                    null,
                    null,
                    null));
        }
        Map<QueueCategory, List<String>> queues = QueueEngine.queuesByCategory(visits);
        List<String> finalOrder = QueueEngine.roundRobinOrder(queues, 0);

        return new AppState(
                AppState.SCHEMA_VERSION,
                0,
                VirtualClock.initial(),
                AppState.DEFAULT_OPERATOR,
                NEXT_SUFFIX,
                patients,
                visits,
                queues,
                finalOrder,
                List.of());
    }

    private static QueueCategory categoryFor(int suffix) {
        if (suffix <= 4) {
            return QueueCategory.STANDARD_RETURN;
        }
        if (suffix <= 8) {
            return QueueCategory.STANDARD_FIRST;
        }
        if (suffix <= 12) {
            return QueueCategory.PRIORITY_RETURN;
        }
        return QueueCategory.PRIORITY_FIRST;
    }
}
