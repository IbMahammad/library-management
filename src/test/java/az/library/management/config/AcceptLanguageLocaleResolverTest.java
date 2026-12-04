package az.library.management.config;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.LocaleResolver;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/** Unit test: the response language (az, en or ru) is chosen from Accept-Language; missing or unsupported values give az. */
class AcceptLanguageLocaleResolverTest {

    private final LocaleResolver resolver = new LocaleConfig().localeResolver();

    private Locale resolve(String header) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (header != null) {
            request.addHeader("Accept-Language", header);
        }
        return resolver.resolveLocale(request);
    }

    @ParameterizedTest(name = "[{0}] -> {1}")
    @CsvSource(delimiter = '|', nullValues = "NONE", value = {
            "NONE                     | az",
            "az                       | az",
            "az-AZ                    | az",
            "en                       | en",
            "en-US                    | en",
            "az;q=0.1, en;q=0.9       | en",
            "en;q=0.1, az;q=0.9       | az",
            "ru                       | ru",
            "ru-RU                    | ru",
            "en;q=0.1, ru;q=0.9       | ru"})
    void resolves(String header, String expected) {
        assertThat(resolve(header)).isEqualTo(Locale.forLanguageTag(expected));
    }
}
