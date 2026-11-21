package az.library.management.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Single injectable time source. Business dates are derived from {@code clock.instant()} in the business zone (see
 * {@code LoansService.businessDate}); tests replace this bean with a
 * fixed or mutable clock.
 */
@Configuration
@EnableConfigurationProperties(LibraryProperties.class)
public class TimeConfig {

    @Bean
    public Clock businessClock(LibraryProperties properties) {
        return Clock.system(properties.businessZone());
    }
}
