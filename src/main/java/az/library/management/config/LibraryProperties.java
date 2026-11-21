package az.library.management.config;

import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.ZoneId;

/**
 * @param businessZone time zone that defines "today" for borrow and return dates (default Asia/Baku).
 *                     The member limit (3) is deliberately NOT configurable: it is enforced by a database constraint.
 */
@Validated
@ConfigurationProperties(prefix = "library")
public record LibraryProperties(
        @NotNull ZoneId businessZone) {
}
