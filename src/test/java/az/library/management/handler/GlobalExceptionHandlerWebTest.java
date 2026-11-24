package az.library.management.handler;

import az.library.management.exceptions.ApiException;
import az.library.management.exceptions.CommitFailedException;
import az.library.management.exceptions.ErrorCode;
import az.library.management.config.LocaleConfig;
import az.library.management.controller.WebSliceTestBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.web.servlet.LocaleResolver;

import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.mockito.ArgumentMatchers.eq;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Web-slice test: every kind of exception becomes the right status, code and localised message, without leaks. */
class GlobalExceptionHandlerWebTest extends WebSliceTestBase {

    // Sentinel text that must never reach a client.
    private static final String SQL = "insert into loan (book_id, member_id) values (?, ?)";
    private static final String CONSTRAINT = "duplicate key value violates unique constraint \"uq_some_index\"";
    private static final String CREDENTIALS = "jdbc:postgresql://db:5432/library user=library password=secret";

    @Autowired
    private LocaleResolver localeResolver;

    @Autowired
    private MessageSource messageSource;

    @Test
    void applicationLocaleResolverIsActiveInTheSlice() {
        assertThat(localeResolver).isInstanceOf(LocaleConfig.AcceptLanguageLocaleResolver.class);
    }

    // ------------------------------------------------------------------------------------------ infrastructure

    static Stream<Arguments> infrastructureFailures() {
        return Stream.of(
                // 503 CONCURRENCY_TIMEOUT: rolled back, safe to retry
                infra("lock_timeout 55P03", () -> new CannotAcquireLockException(
                        "could not execute statement; SQL [" + SQL + "]", sql("canceling statement due to lock timeout", "55P03")),
                        503, "CONCURRENCY_TIMEOUT"),
                infra("statement_timeout 57014", () -> new IllegalStateException(
                        "x", sql("canceling statement due to statement timeout", "57014")), 503, "CONCURRENCY_TIMEOUT"),
                infra("deadlock 40P01 deep in the chain", () -> new JpaSystemException(
                        new RuntimeException("wrapped", sql("deadlock detected " + SQL, "40P01"))), 503, "CONCURRENCY_TIMEOUT"),
                infra("serialization failure 40001", () -> new TransactionSystemException(
                        "Could not commit", sql("could not serialize access", "40001")), 503, "CONCURRENCY_TIMEOUT"),
                // 503 DATABASE_UNAVAILABLE
                infra("connection refused 08001", () -> new CannotGetJdbcConnectionException(
                        "Failed to obtain JDBC Connection " + CREDENTIALS, sql("Connection refused", "08001")),
                        503, "DATABASE_UNAVAILABLE"),
                infra("pool exhausted", () -> new CannotCreateTransactionException("Could not open JPA EntityManager",
                        new SQLTransientConnectionException("HikariPool-1 - Connection is not available")),
                        503, "DATABASE_UNAVAILABLE"),
                // 500 INTERNAL_ERROR
                infra("commit failure with a connection SQLState", () -> new CommitFailedException(
                        sql("An I/O error occurred while sending to the backend", "08006")), 500, "INTERNAL_ERROR"),
                infra("commit failure with a lock SQLState", () -> new CommitFailedException(
                        new JpaSystemException(new RuntimeException(sql("lock", "55P03")))), 500, "INTERNAL_ERROR"),
                infra("unique violation of an unknown constraint", () -> new DataIntegrityViolationException(
                        "could not execute statement [" + CONSTRAINT + "] [" + SQL + "]", sql(CONSTRAINT, "23505")),
                        500, "INTERNAL_ERROR"),
                infra("check violation 23514", () -> new DataIntegrityViolationException("x",
                        sql("violates check constraint \"ck_book_available_copies_le_total\"", "23514")), 500, "INTERNAL_ERROR"),
                infra("JpaSystemException without SQLState", () -> new JpaSystemException(new RuntimeException(
                        "org.postgresql.util.PSQLException: " + SQL)), 500, "INTERNAL_ERROR"),
                infra("invariant breach", () -> new IllegalStateException(
                        "Invariant violated: 'decrement stock of book 1' changed 0 rows, expected 1"), 500, "INTERNAL_ERROR"),
                infra("NullPointerException", () -> new NullPointerException("secret"), 500, "INTERNAL_ERROR"));
    }

    private static Arguments infra(String name, Supplier<RuntimeException> failure, int status, String code) {
        return Arguments.of(name, failure, status, code);
    }

    private static SQLException sql(String message, String state) {
        return new SQLException(message + " " + CREDENTIALS, state);
    }

    @ParameterizedTest(name = "{0} -> {2} {3}")
    @MethodSource("infrastructureFailures")
    void infrastructureFailuresMapToGeneric5xxWithoutLeaking(String name, Supplier<RuntimeException> failure,
                                                            int expectedStatus, String expectedCode) throws Exception {
        given(loanService.borrow(any(), any())).willThrow(failure.get());

        MvcResult result = mvc.perform(post("/api/v1/loans").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bookId\":1,\"memberId\":2}"))
                .andExpect(status().is(expectedStatus))
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value(expectedCode))
                .andExpect(jsonPath("$.type").value("urn:library:error:" + expectedCode))
                .andExpect(jsonPath("$.status").value(expectedStatus))
                .andExpect(jsonPath("$.instance").value("/api/v1/loans"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(jsonPath("$.errors").doesNotExist())
                .andReturn();

        assertThat(result.getResponse().getStatus()).isNotEqualTo(409).isGreaterThanOrEqualTo(500);
        if ("CONCURRENCY_TIMEOUT".equals(expectedCode)) {
            assertThat(result.getResponse().getHeader("Retry-After")).isEqualTo("1");
        } else {
            assertThat(result.getResponse().getHeader("Retry-After")).isNull();
        }
        assertNoLeak(result);
    }

    @Test
    void genericErrorMessagesAreLocalised() throws Exception {
        given(bookService.get(eq(1L), any())).willThrow(new IllegalStateException("boom"));
        mvc.perform(get("/api/v1/books/1"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("Gözlənilməz server xətası baş verdi"));
        mvc.perform(get("/api/v1/books/1").header("Accept-Language", "en"))
                .andExpect(jsonPath("$.detail").value("An unexpected server error occurred"));

        given(bookService.get(eq(2L), any())).willThrow(new CannotAcquireLockException("lock", sql("lock timeout", "55P03")));
        mvc.perform(get("/api/v1/books/2"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("Resurs hazırda başqa əməliyyatla məşğuldur. Bir az sonra yenidən cəhd edin"));
    }

    // ------------------------------------------------------------------------------------------ business codes

    @ParameterizedTest
    @EnumSource(ErrorCode.class)
    void everyLibraryExceptionCodeMapsToItsStatusAndLocalisedDetail(ErrorCode code) throws Exception {
        given(bookService.get(eq(5L), any())).willThrow(new ApiException(code));

        mvc.perform(get("/api/v1/books/5"))
                .andExpect(status().is(code.status().value()))
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value(code.name()))
                .andExpect(jsonPath("$.title").value(code.status().getReasonPhrase()))
                .andExpect(jsonPath("$.detail").value(messageSource.getMessage(code.messageKey(), null, Locale.of("az"))))
                .andExpect(header().string("Content-Language", "az"));

        mvc.perform(get("/api/v1/books/5").header("Accept-Language", "en"))
                .andExpect(jsonPath("$.detail").value(messageSource.getMessage(code.messageKey(), null, Locale.ENGLISH)))
                .andExpect(header().string("Content-Language", "en"));
    }

    // ------------------------------------------------------------------------------------------ i18n

    @ParameterizedTest(name = "Accept-Language [{0}] -> {1}")
    @CsvSource(delimiter = '|', nullValues = "NONE", value = {
            "NONE                 | az",
            "az                   | az",
            "az-AZ                | az",
            "az-Latn-AZ           | az",
            "en                   | en",
            "en-US,en;q=0.9       | en",
            "EN-gb                | en",
            "fr                   | az",
            "fr-FR, en;q=0.5      | en",
            "ru;q=0.9, az;q=0.8   | az",
            "*                    | az",
            "en;q=0, az           | az",
            "en;q=0.3, az;q=0.7   | az",
            "@@@;q=x              | az",
            "en;q=2               | az",
            "' '                  | az"})
    void bookUnavailableIsLocalisedByAcceptLanguage(String header, String expected) throws Exception {
        given(loanService.borrow(any(), any())).willThrow(new ApiException(ErrorCode.BOOK_UNAVAILABLE));
        var request = post("/api/v1/loans").contentType(MediaType.APPLICATION_JSON).content("{\"bookId\":1,\"memberId\":2}");
        if (header != null) {
            request.header("Accept-Language", header);
        }
        String detail = "az".equals(expected) ? "Kitab hal-hazırda mövcud deyil" : "The book is currently not available";

        mvc.perform(request)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOOK_UNAVAILABLE"))
                .andExpect(jsonPath("$.type").value("urn:library:error:BOOK_UNAVAILABLE"))
                .andExpect(jsonPath("$.detail").value(detail))
                .andExpect(header().string("Content-Language", expected));
    }

    @Test
    void exactRequiredLendingMessagesInBothLanguages() throws Exception {
        given(loanService.borrow(any(), any())).willThrow(new ApiException(ErrorCode.LOAN_LIMIT_REACHED));
        var borrow = post("/api/v1/loans").contentType(MediaType.APPLICATION_JSON).content("{\"bookId\":1,\"memberId\":2}");

        MvcResult az = mvc.perform(borrow).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOAN_LIMIT_REACHED"))
                .andExpect(jsonPath("$.detail").value("Maksimum götürmə limitinə çatmısınız"))
                .andReturn();
        // Raw UTF-8 bytes on the wire, not only after jsonPath decoding.
        assertThat(body(az)).contains("Maksimum götürmə limitinə çatmısınız");

        mvc.perform(post("/api/v1/loans").contentType(MediaType.APPLICATION_JSON).content("{\"bookId\":1,\"memberId\":2}")
                        .header("Accept-Language", "en"))
                .andExpect(jsonPath("$.detail").value("You have reached the maximum borrowing limit"));

        given(loanService.returnLoan(eq(10L), any())).willThrow(new ApiException(ErrorCode.LOAN_ALREADY_RETURNED));
        mvc.perform(post("/api/v1/loans/10/return"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOAN_ALREADY_RETURNED"))
                .andExpect(jsonPath("$.detail").value("Bu kitab artıq qaytarılıb"))
                .andExpect(jsonPath("$.instance").value("/api/v1/loans/10/return"));
    }

    @Test
    void validationMessagesAreLocalisedInBothLanguages() throws Exception {
        String invalid = "{\"title\":\" \",\"author\":\"A\",\"totalCopies\":0}";

        mvc.perform(post("/api/v1/books").contentType(MediaType.APPLICATION_JSON).content(invalid))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Sorğunun məlumatları yoxlamadan keçmədi"))
                .andExpect(jsonPath("$.errors[0].field").value("title"))
                .andExpect(jsonPath("$.errors[0].message").value("Boş ola bilməz"))
                .andExpect(jsonPath("$.errors[1].field").value("totalCopies"))
                .andExpect(jsonPath("$.errors[1].message").value("Ən azı 1 olmalıdır"));

        mvc.perform(post("/api/v1/books").contentType(MediaType.APPLICATION_JSON).content(invalid)
                        .header("Accept-Language", "en-US"))
                .andExpect(jsonPath("$.detail").value("The request contains invalid fields"))
                .andExpect(jsonPath("$.errors[0].message").value("Must not be blank"))
                .andExpect(jsonPath("$.errors[1].message").value("Must be at least 1"));

        mvc.perform(get("/api/v1/books/0").header("Accept-Language", "en"))
                .andExpect(jsonPath("$.detail").value("A path or query parameter is invalid"))
                .andExpect(jsonPath("$.errors[0].message").value("Must be a positive integer"));
    }

    // ------------------------------------------------------------------------------------------ protocol

    @Test
    void unknownPathIs404ResourceNotFound() throws Exception {
        MvcResult result = mvc.perform(get("/api/v1/nothing-here"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value("Sorğulanan resurs tapılmadı"))
                .andReturn();
        assertNoLeak(result);
    }

    @Test
    void unsupportedMethodIs405WithAllowHeader() throws Exception {
        // PATCH is not supported on a book (DELETE and PUT are, since the administrator endpoints were added).
        mvc.perform(patch("/api/v1/books/1"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().exists("Allow"))
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
    }

    @Test
    void unacceptableResponseTypeIs406WithProblemBody() throws Exception {
        mvc.perform(get("/api/v1/books/1").accept(MediaType.TEXT_HTML))
                .andExpect(status().isNotAcceptable())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("NOT_ACCEPTABLE"));
    }

    @Test
    void errorsAreProblemJsonEvenWhenClientAcceptsOnlyApplicationJson() throws Exception {
        given(bookService.get(eq(9L), any())).willThrow(new ApiException(ErrorCode.BOOK_NOT_FOUND));
        mvc.perform(get("/api/v1/books/9").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("BOOK_NOT_FOUND"))
                .andExpect(jsonPath("$.detail").value("Kitab tapılmadı"));
    }

    @Test
    void conflictNeverComesFromAnUnexpectedException() throws Exception {
        // A unique violation on a NON-business constraint must stay 500, never 409.
        given(memberService.create(any())).willThrow(new DataIntegrityViolationException(CONSTRAINT, sql(CONSTRAINT, "23505")));
        mvc.perform(post("/api/v1/members").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"A\",\"email\":\"a@b.az\"}"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
    }

    @Test
    void anEchoedUnknownPropertyNameIsCappedAt100Characters() throws Exception {
        String name = "x".repeat(300);
        mvc.perform(post("/api/v1/books").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"T\",\"author\":\"A\",\"totalCopies\":1,\"" + name + "\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andExpect(jsonPath("$.errors[0].field").value("x".repeat(100) + "..."));
    }
}
