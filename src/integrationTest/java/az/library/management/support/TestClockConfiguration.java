package az.library.management.support;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.time.ZoneId;

/**
 * Replaces the application's {@code Clock} with a {@link MutableClock} (Asia/Baku). Deliberately NOT annotated with
 * {@code @Configuration}/{@code @TestConfiguration}: it lives under the application's component-scan root, and must
 * only be active where it is explicitly imported ({@link AbstractAcceptanceIT} via {@code @Import}).
 */
public class TestClockConfiguration {

    public static final ZoneId BAKU = ZoneId.of("Asia/Baku");

    @Bean
    @Primary
    public MutableClock testClock() {
        return new MutableClock(BAKU);
    }
}
