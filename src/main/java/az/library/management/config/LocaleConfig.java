package az.library.management.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;

import java.util.List;
import java.util.Locale;

/**
 * Response language from the {@code Accept-Language} header: {@code az} (default), {@code en} or {@code ru}.
 *
 * <p>The bean must be named {@code localeResolver}: that name replaces Spring Boot's default resolver.
 */
@Configuration(proxyBeanMethods = false)
public class LocaleConfig {

    public static final Locale AZERBAIJANI = Locale.of("az");
    public static final Locale RUSSIAN = Locale.of("ru");

    @Bean(name = DispatcherServlet.LOCALE_RESOLVER_BEAN_NAME)
    public LocaleResolver localeResolver() {
        AcceptHeaderLocaleResolver resolver = new AcceptHeaderLocaleResolver() {
            @Override
            public Locale resolveLocale(HttpServletRequest request) {
                // We read the header ourselves: for a blank, "*" or malformed header the servlet container would fall
                // back to the JVM's locale (often en), but we want the default language az.
                String header = request.getHeader(HttpHeaders.ACCEPT_LANGUAGE);
                if (header == null || header.isBlank()) {
                    return getDefaultLocale();
                }
                List<Locale.LanguageRange> ranges;
                try {
                    ranges = Locale.LanguageRange.parse(header);
                } catch (IllegalArgumentException malformed) {
                    return getDefaultLocale();
                }
                // The best supported language by the header's q-weights, e.g. "en-US" gives en.
                Locale best = Locale.lookup(ranges, getSupportedLocales());
                if (best == null) {
                    return getDefaultLocale();
                }
                return best;
            }
        };
        resolver.setSupportedLocales(List.of(AZERBAIJANI, Locale.ENGLISH, RUSSIAN));
        resolver.setDefaultLocale(AZERBAIJANI);
        return resolver;
    }
}
