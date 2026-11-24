package az.library.management.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Unit test for RowCounts. */
class RowCountsTest {

    @Test
    void exactlyOneUpdatedRowIsAccepted() {
        assertThatCode(() -> RowCounts.requireExactlyOne(1, "op")).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2, -1})
    void anyOtherRowCountIsAnInvariantBreach(int rows) {
        assertThatThrownBy(() -> RowCounts.requireExactlyOne(rows, "delete book 1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("delete book 1");
    }
}
