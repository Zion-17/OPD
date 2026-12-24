package opd;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;
import opd.domain.model.VirtualClock;
import opd.domain.rules.OpdError;
import opd.domain.rules.OpdException;

final class TestKit {
    static final Clock FIXED_SYSTEM =
            Clock.fixed(VirtualClock.INITIAL.toInstant(), VirtualClock.ZONE);

    static final class MutableClock extends Clock {
        private Instant instant;
        private final ZoneId zone;

        MutableClock(Instant instant, ZoneId zone) {
            this.instant = Objects.requireNonNull(instant, "instant");
            this.zone = Objects.requireNonNull(zone, "zone");
        }

        void advanceSeconds(long seconds) {
            instant = instant.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId nextZone) {
            return new MutableClock(instant, nextZone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    private int checks;

    void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    void equal(Object expected, Object actual, String message) {
        check(Objects.equals(expected, actual),
                message + "；期望=" + expected + "，实际=" + actual);
    }

    void throwsOpd(OpdError expected, ThrowingRunnable action, String message) {
        checks++;
        try {
            action.run();
        } catch (OpdException thrown) {
            if (thrown.code() == expected) {
                return;
            }
            throw new AssertionError(message + "；期望错误码 " + expected
                    + "，实际 " + thrown.code() + "（" + thrown.getMessage() + "）", thrown);
        } catch (Exception thrown) {
            throw new AssertionError(message + "；期望 OpdException(" + expected
                    + ")，实际 " + thrown, thrown);
        }
        throw new AssertionError(message + "；期望错误码 " + expected + " 但未抛出");
    }

    void throwsType(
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

    int checks() {
        return checks;
    }

    @FunctionalInterface
    interface ThrowingRunnable {
        void run() throws Exception;
    }
}
