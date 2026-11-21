package az.library.management.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Test clock: the system clock until {@link #setInstant} fixes it; {@link #reset()} returns to the system clock.
 * Thread-safe, so it can be moved between requests served by other threads.
 */
public final class MutableClock extends Clock {

    private final ZoneId zone;
    private final AtomicReference<Instant> fixed;

    public MutableClock(ZoneId zone) {
        this(zone, new AtomicReference<>());
    }

    private MutableClock(ZoneId zone, AtomicReference<Instant> fixed) {
        this.zone = zone;
        this.fixed = fixed;
    }

    public void setInstant(Instant instant) {
        fixed.set(instant);
    }

    public void advance(Duration duration) {
        fixed.updateAndGet(current -> (current == null ? Instant.now() : current).plus(duration));
    }

    public void reset() {
        fixed.set(null);
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public Clock withZone(ZoneId newZone) {
        return new MutableClock(newZone, fixed);
    }

    @Override
    public Instant instant() {
        Instant current = fixed.get();
        return current != null ? current : Instant.now();
    }
}
