package az.library.management.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.ZoneId;

/**
 * Business settings under {@code library.*}.
 *
 * @param businessZone   time zone that defines "today" for loan dates (default Asia/Baku)
 * @param maxActiveLoans how many ACTIVE loans one member may hold (default 3)
 */
@Validated
@ConfigurationProperties(prefix = "library")
public record LibraryProperties(
        @NotNull ZoneId businessZone,
        @DefaultValue("3") @Min(1) int maxActiveLoans) {
}
