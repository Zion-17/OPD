package opd.domain.model;

import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * 业务时钟。
 *
 * <p>{@code now} 是最近一次同步/操作时物化的业务时刻；持久化的权威设置是
 * {@code offsetSeconds}。实际业务时间 = 系统时间 + offsetSeconds，
 * 因此时间会随系统时间自然走动，快进/调时只改变偏移量。</p>
 */
public record VirtualClock(ZonedDateTime now, long offsetSeconds) {
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    public static final ZonedDateTime INITIAL =
            ZonedDateTime.of(2026, 12, 21, 8, 30, 0, 0, ZONE);

    public VirtualClock {
        now = Objects.requireNonNull(now, "now")
                .withZoneSameInstant(ZONE)
                .truncatedTo(ChronoUnit.SECONDS);
    }

    public VirtualClock(ZonedDateTime now) {
        this(now, 0L);
    }

    public static VirtualClock initial() {
        return new VirtualClock(INITIAL, 0L);
    }

    public VirtualClock set(ZonedDateTime value) {
        Objects.requireNonNull(value, "value");
        long delta = Duration.between(now.toInstant(), value.toInstant()).getSeconds();
        return new VirtualClock(value, Math.addExact(offsetSeconds, delta));
    }

    /** 按系统当前时刻计算目标业务时间对应的偏移量。 */
    public VirtualClock set(ZonedDateTime value, ZonedDateTime systemNow) {
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(systemNow, "systemNow");
        long offset = Duration.between(systemNow.toInstant(), value.toInstant()).getSeconds();
        return new VirtualClock(value, offset);
    }

    public VirtualClock advance(long seconds) {
        if (seconds <= 0) {
            throw new IllegalArgumentException("快进秒数必须为正整数");
        }
        return new VirtualClock(
                now.plusSeconds(seconds),
                Math.addExact(offsetSeconds, seconds));
    }

    /** 在系统时刻基础上叠加偏移量后快进。 */
    public VirtualClock advance(long seconds, ZonedDateTime systemNow) {
        if (seconds <= 0) {
            throw new IllegalArgumentException("快进秒数必须为正整数");
        }
        Objects.requireNonNull(systemNow, "systemNow");
        long nextOffset = Math.addExact(offsetSeconds, seconds);
        return new VirtualClock(systemNow.plusSeconds(nextOffset), nextOffset);
    }

    /** 用当前系统时刻同步物化时刻，不改变偏移量。 */
    public VirtualClock sync(ZonedDateTime systemNow) {
        Objects.requireNonNull(systemNow, "systemNow");
        return new VirtualClock(systemNow.plusSeconds(offsetSeconds), offsetSeconds);
    }

    /** 还原为系统时间：偏移量清零。 */
    public VirtualClock restore(ZonedDateTime systemNow) {
        return new VirtualClock(Objects.requireNonNull(systemNow, "systemNow"), 0L);
    }

    public boolean followedBySystem() {
        return offsetSeconds == 0L;
    }
}
