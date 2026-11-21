package az.library.management.config;

import az.library.management.config.LocaleConfig;
import az.library.management.config.LocaleConfig.AcceptLanguageLocaleResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Accept-Language başlığına görə dilin (az və ya en) düzgün seçildiyini yoxlayan unit test. Başlıq olmadıqda və ya
 * dəstəklənməyən dil gəldikdə Azərbaycan dilinin seçildiyini təsdiqləyir.
 */
class AcceptLanguageLocaleResolverTest {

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
            "en;q=0                   | az",
            "az;q=0.1, en;q=0.9       | en",
            "en;q=0.1, az;q=0.9       | az",
            "garbage;;;q==            | az",
            "en;q=1.5                 | az"})
    void resolves(String header, String expected) {
        assertThat(AcceptLanguageLocaleResolver.resolve(header)).isEqualTo(Locale.forLanguageTag(expected));
    }

    @Test
    void ignoresContainerDefaultLocaleForMalformedHeader() {
        // A servlet container falls back to the JVM default for unparseable headers; the resolver must not.
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.US);
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.addHeader("Accept-Language", "@@@");
            assertThat(new AcceptLanguageLocaleResolver().resolveLocale(request)).isEqualTo(LocaleConfig.DEFAULT_LOCALE);
        } finally {
            Locale.setDefault(previous);
        }
    }
}
