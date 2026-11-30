package az.library.management.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.LocaleResolver;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/** Unit test: the response language (az or en) is chosen from Accept-Language; missing or unsupported values give az. */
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
            "''                       | az",
            "az                       | az",
            "az-AZ                    | az",
            "en                       | en",
            "en-US                    | en",
            "de, fr;q=0.8             | az",
            "de, en-GB;q=0.8          | en",
            "*                        | az",
            "az;q=0.1, en;q=0.9       | en",
            "en;q=0.1, az;q=0.9       | az",
            "garbage;;;q==            | az",
            "en;q=1.5                 | az"})
    void resolves(String header, String expected) {
        assertThat(resolve(header)).isEqualTo(Locale.forLanguageTag(expected));
    }

    @Test
    void ignoresTheJvmDefaultLocaleForAMalformedHeader() {
        // A servlet container falls back to the JVM default for unparseable headers; the resolver must not.
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.US);
            assertThat(resolve("@@@")).isEqualTo(LocaleConfig.AZERBAIJANI);
        } finally {
            Locale.setDefault(previous);
        }
    }
}
