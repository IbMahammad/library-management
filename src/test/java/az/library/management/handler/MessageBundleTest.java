package az.library.management.handler;

import az.library.management.exceptions.ErrorCode;
import az.library.management.controller.WebSliceTestBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/** Uses the application's real MessageSource (Boot auto-configuration and application.yaml) from the web slice. */
class MessageBundleTest extends WebSliceTestBase {

    private static final Locale AZ = Locale.of("az");

    @Autowired
    private MessageSource messageSource;

    @Test
    void requiredMessagesAreExactAndReadAsUtf8() {
        assertThat(messageSource.getMessage("error.BOOK_UNAVAILABLE", null, AZ)).isEqualTo("Kitab hal-hazırda mövcud deyil");
        assertThat(messageSource.getMessage("error.BOOK_UNAVAILABLE", null, Locale.ENGLISH))
                .isEqualTo("The book is currently not available");
        assertThat(messageSource.getMessage("error.LOAN_LIMIT_REACHED", null, AZ))
                .isEqualTo("Maksimum götürmə limitinə çatmısınız");
        assertThat(messageSource.getMessage("error.LOAN_LIMIT_REACHED", null, Locale.ENGLISH))
                .isEqualTo("You have reached the maximum borrowing limit");
        // ə (U+0259) and ı (U+0131) survive loading.
        assertThat(messageSource.getMessage("error.LOAN_LIMIT_REACHED", null, AZ)).contains("ə", "ı");
    }

    @Test
    void azerbaijaniIsTheDefaultForUnsupportedLocales() {
        assertThat(messageSource.getMessage("error.BOOK_UNAVAILABLE", null, Locale.FRENCH))
                .isEqualTo("Kitab hal-hazırda mövcud deyil");
        assertThat(messageSource.getMessage("error.BOOK_UNAVAILABLE", null, Locale.ROOT))
                .isEqualTo("Kitab hal-hazırda mövcud deyil");
    }

    @Test
    void everyErrorCodeHasDistinctMessagesInBothLanguagesWithoutFormatHazards() {
        for (ErrorCode code : ErrorCode.values()) {
            String az = messageSource.getMessage(code.messageKey(), null, null, AZ);
            String en = messageSource.getMessage(code.messageKey(), null, null, Locale.ENGLISH);
            assertThat(az).as("az %s", code).isNotBlank();
            assertThat(en).as("en %s", code).isNotBlank();
            assertThat(en).as("en text must differ from az for %s", code).isNotEqualTo(az);
            // MessageFormat applies only when a service passes args; apostrophes and braces would render differently.
            assertThat(az + en).as("format hazards in %s", code).doesNotContain("'", "{", "}");
            // Same text whether or not a service passes arguments.
            assertThat(messageSource.getMessage(code.messageKey(), new Object[]{42L}, AZ)).isEqualTo(az);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"messages.properties", "messages_en.properties"})
    void bundlesAreValidUtf8WithIdenticalKeys(String file) throws Exception {
        byte[] bytes;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(file)) {
            assertThat(in).as(file).isNotNull();
            bytes = in.readAllBytes();
        }
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes));
        } catch (CharacterCodingException e) {
            throw new AssertionError(file + " is not valid UTF-8", e);
        }
        assertThat(load(file).stringPropertyNames()).isEqualTo(load("messages.properties").stringPropertyNames());
    }

    private Properties load(String file) throws Exception {
        Properties properties = new Properties();
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(file)) {
            properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return properties;
    }
}
