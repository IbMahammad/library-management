package az.library.management.model.request;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** The "not blank when present" rule of the PATCH records rejects exactly the values that @NotBlank rejects in PUT. */
class PatchRequestValidationTest {

    private static final ValidatorFactory FACTORY = Validation.buildDefaultValidatorFactory();
    private static final Validator VALIDATOR = FACTORY.getValidator();

    @AfterAll
    static void close() {
        FACTORY.close();
    }

    private static boolean invalid(Object request, String field) {
        return VALIDATOR.validate(request).stream()
                .anyMatch(violation -> violation.getPropertyPath().toString().equals(field));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   ", "\t\n", " ", "　 \t", "\u0001", " ", "a", " a ", "a\nb"})
    void blankTitleAndNameAreRejectedExactlyLikeInPut(String value) {
        boolean putRejects = invalid(new BookUpdateRequest(value, Set.of(1L), null), "title");
        assertThat(invalid(new BookPatchRequest(value, null, null), "title")).isEqualTo(putRejects);

        boolean putRejectsName = invalid(new MemberUpdateRequest(value, "a@b.az"), "fullName");
        assertThat(invalid(new MemberPatchRequest(value, null), "fullName")).isEqualTo(putRejectsName);
    }

    @Test
    void nullFieldsAreValidBecauseTheyMeanDoNotChange() {
        assertThat(VALIDATOR.validate(new BookPatchRequest(null, null, null))).isEmpty();
        assertThat(VALIDATOR.validate(new MemberPatchRequest(null, null))).isEmpty();
    }

    @Test
    void anEmptyEmailIsRejectedAlthoughEmailAloneWouldAcceptIt() {
        assertThat(invalid(new MemberPatchRequest(null, ""), "email")).isTrue();
        assertThat(invalid(new MemberUpdateRequest("N", ""), "email")).isTrue();
    }
}
