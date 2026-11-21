package az.library.management.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Response language from {@code Accept-Language}. Supported: {@code az} (default) and {@code en}.
 *
 * <p>Implemented as a {@link WebMvcConfigurer} so web-slice tests pick it up exactly as the application does.
 * The bean is named {@code localeResolver}, which replaces Spring Boot's
 * {@code @ConditionalOnMissingBean(name = "localeResolver")} default.
 */
@Configuration(proxyBeanMethods = false)
public class LocaleConfig implements WebMvcConfigurer {

    public static final Locale AZERBAIJANI = Locale.of("az");
    public static final Locale ENGLISH = Locale.ENGLISH;
    public static final Locale DEFAULT_LOCALE = AZERBAIJANI;
    public static final List<Locale> SUPPORTED_LOCALES = List.of(AZERBAIJANI, ENGLISH);

    @Bean(name = DispatcherServlet.LOCALE_RESOLVER_BEAN_NAME)
    public LocaleResolver localeResolver() {
        return new AcceptLanguageLocaleResolver();
    }

    /**
     * Parses the raw header itself. The servlet container's {@code request.getLocale()} falls back to the JVM default
     * locale for a missing or garbage header, which could silently resolve to English. Rules:
     * <ul>
     *   <li>missing, blank or malformed header gives {@code az};</li>
     *   <li>otherwise the highest-weighted range whose primary language is {@code az} or {@code en} wins
     *       ({@code en-US} gives {@code en}, {@code az-Latn-AZ} gives {@code az});</li>
     *   <li>{@code *}, or only unsupported languages, gives {@code az}. Ranges with {@code q=0} are ignored.</li>
     * </ul>
     */
    public static final class AcceptLanguageLocaleResolver implements LocaleResolver {

        @Override
        public Locale resolveLocale(HttpServletRequest request) {
            return resolve(request.getHeader(HttpHeaders.ACCEPT_LANGUAGE));
        }

        public static Locale resolve(String header) {
            if (header == null || header.isBlank()) {
                return DEFAULT_LOCALE;
            }
            List<Locale.LanguageRange> ranges;
            try {
                ranges = Locale.LanguageRange.parse(header);
            } catch (IllegalArgumentException malformed) {
                return DEFAULT_LOCALE;
            }
            return ranges.stream()
                    .filter(range -> range.getWeight() > 0)
                    .sorted(Comparator.comparingDouble(Locale.LanguageRange::getWeight).reversed())
                    .map(AcceptLanguageLocaleResolver::supported)
                    .filter(locale -> locale != null)
                    .findFirst()
                    .orElse(DEFAULT_LOCALE);
        }

        private static Locale supported(Locale.LanguageRange range) {
            String tag = range.getRange();
            if ("*".equals(tag)) {
                return DEFAULT_LOCALE;
            }
            int dash = tag.indexOf('-');
            String language = dash < 0 ? tag : tag.substring(0, dash);
            for (Locale candidate : SUPPORTED_LOCALES) {
                if (candidate.getLanguage().equalsIgnoreCase(language)) {
                    return candidate;
                }
            }
            return null;
        }

        @Override
        public void setLocale(HttpServletRequest request, HttpServletResponse response, Locale locale) {
            throw new UnsupportedOperationException("The locale is taken from the Accept-Language header");
        }
    }
}
