package az.library.management.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** Unit test for LikePatterns: building the LIKE pattern from the search text. */
class LikePatternsTest {

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "   ", "\t", "\n "})
    void missingOrBlankQueryMeansNoFilter(String query) {
        assertThat(LikePatterns.contains(query)).isNull();
    }

    @Test
    void plainTextIsWrappedInWildcards() {
        assertThat(LikePatterns.contains("nino")).isEqualTo("%nino%");
    }

    @Test
    void textIsLowerCasedAndStripped() {
        assertThat(LikePatterns.contains("  Əli Və NINO \t")).isEqualTo("%əli və nino%");
    }

    @Test
    void lowerCasingDoesNotDependOnTheDefaultLocale() {
        // Locale.ROOT: an upper-case I becomes i, never the Turkish/Azerbaijani dotless ı.
        assertThat(LikePatterns.contains("ISBN")).isEqualTo("%isbn%");
    }

    @Test
    void likeWildcardsAreEscaped() {
        assertThat(LikePatterns.contains("50%")).isEqualTo("%50\\%%");
        assertThat(LikePatterns.contains("a_b")).isEqualTo("%a\\_b%");
        assertThat(LikePatterns.contains("%_%")).isEqualTo("%\\%\\_\\%%");
    }

    @Test
    void theEscapeCharacterItselfIsEscapedFirst() {
        // One backslash becomes two; it must not turn into an escaped wildcard or swallow the next character.
        assertThat(LikePatterns.contains("a\\b")).isEqualTo("%a\\\\b%");
        assertThat(LikePatterns.contains("\\%")).isEqualTo("%\\\\\\%%");
        assertThat(LikePatterns.contains("\\_")).isEqualTo("%\\\\\\_%");
    }

    @Test
    void innerWhitespaceIsKept() {
        assertThat(LikePatterns.contains("Qurban  Səid")).isEqualTo("%qurban  səid%");
    }
}
