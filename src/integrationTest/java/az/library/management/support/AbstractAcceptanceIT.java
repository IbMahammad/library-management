package az.library.management.support;

import az.library.management.support.ApiClient.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Base class for acceptance tests: the full application on a random port, real HTTP, PostgreSQL 18 from
 * {@link TestDatabase}, a {@link MutableClock}, a JDBC helper on separate connections, and the invariant oracle
 * asserted after every test.
 *
 * <p>All subclasses share one cached Spring context (same configuration). Tests needing different per-connection
 * settings or a second instance start an {@link AppInstance} and close it themselves.
 *
 * <p>Timeouts: {@code lock-timeout=30s} so requests parked behind a test blocker never time out while Awaitility is
 * still polling (production default 2 s is asserted separately in {@code LockTimeoutIT}).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestClockConfiguration.class)
public abstract class AbstractAcceptanceIT {

    // Exact messages required by the specification.
    public static final String BOOK_UNAVAILABLE_AZ = "Kitab hal-hazırda mövcud deyil";
    public static final String LOAN_LIMIT_REACHED_AZ = "Maksimum götürmə limitinə çatmısınız";
    public static final String LOAN_ALREADY_RETURNED_AZ = "Bu kitab artıq qaytarılıb";
    public static final String BOOK_UNAVAILABLE_EN = "The book is currently not available";
    public static final String LOAN_LIMIT_REACHED_EN = "You have reached the maximum borrowing limit";
    public static final String PROBLEM_JSON = "application/problem+json";

    protected static final TestDatabase DATABASE = TestDatabase.get();
    protected static final Db db = new Db(DATABASE);

    @Value("${local.server.port}")
    private int port;

    @Autowired
    protected MutableClock clock;

    protected ApiClient api;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DATABASE::jdbcUrl);
        registry.add("spring.datasource.username", DATABASE::username);
        registry.add("spring.datasource.password", DATABASE::password);
        registry.add("library.db.lock-timeout", () -> "30s");
        registry.add("library.db.statement-timeout", () -> "60s");
    }

    @BeforeEach
    void resetState() {
        db.truncateAll();
        clock.reset();
        api = new ApiClient(port);
    }

    /** The invariant oracle runs after EVERY test, including read-only and failure-injection tests. */
    @AfterEach
    void assertInvariantsAfterTest() {
        clock.reset();
        db.assertInvariants();
    }

    // ------------------------------------------------------------------------------------------ assertion helpers

    protected static void assertProblem(Response response, int status, String code, String detail) {
        assertThat(response.status()).as("status of %s", response).isEqualTo(status);
        assertThat(response.contentType()).as("content type of %s", response).startsWith(PROBLEM_JSON);
        assertThat(response.code()).as("code of %s", response).isEqualTo(code);
        assertThat(response.json().path("status").asInt()).as("body status of %s", response).isEqualTo(status);
        if (detail != null) {
            assertThat(response.detail()).as("detail of %s", response).isEqualTo(detail);
        }
    }

    /** A failure the caller must see as a server error: 5xx problem, never 2xx and never a 409 business conflict. */
    protected static void assertServerError(Response response) {
        assertThat(response.status()).as("status of %s", response).isBetween(500, 599);
        assertThat(response.contentType()).as("content type of %s", response).startsWith(PROBLEM_JSON);
        assertThat(response.code()).as("code of %s", response)
                .isIn("INTERNAL_ERROR", "DATABASE_UNAVAILABLE", "CONCURRENCY_TIMEOUT");
    }

    protected static void assertNoServerErrors(List<Response> responses) {
        assertThat(responses).as("no 5xx responses").noneMatch(Response::is5xx);
    }

    protected static long countStatus(List<Response> responses, int status) {
        return responses.stream().filter(r -> r.status() == status).count();
    }

    protected long createMemberOverHttp(String name) {
        Response response = api.createMember(name, name.toLowerCase().replaceAll("[^a-z0-9]", "") + "@example.az");
        assertThat(response.status()).as("%s", response).isEqualTo(201);
        return response.id();
    }

    protected long createBookOverHttp(String title, int copies) {
        Response response = api.createBook(title, copies);
        assertThat(response.status()).as("%s", response).isEqualTo(201);
        return response.id();
    }
}
