package az.library.management.support;

import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * PostgreSQL 18 in Docker (Testcontainers 2.x). This is the ONLY class of the suite that references Testcontainers.
 * {@link TestDatabase} loads it reflectively and only when {@code library.test.database=testcontainers}
 * (Gradle task {@code dockerIntegrationTest}), so the embedded run never touches Docker.
 */
final class TestcontainersPostgresDatabase extends TestDatabase {

    private static final String IMAGE = "postgres:18-alpine";

    private final PostgreSQLContainer container;

    private TestcontainersPostgresDatabase(PostgreSQLContainer container) {
        this.container = container;
    }

    /** Invoked reflectively by {@link TestDatabase}. */
    public static TestDatabase start() {
        PostgreSQLContainer container = new PostgreSQLContainer(IMAGE)
                .withDatabaseName("library")
                .withUsername("library")
                .withPassword("library")
                .withCommand("postgres", "-c", "max_connections=200");
        container.start();
        Runtime.getRuntime().addShutdownHook(new Thread(container::stop, "testcontainers-postgres-shutdown"));
        return new TestcontainersPostgresDatabase(container);
    }

    @Override
    public String jdbcUrl() {
        return container.getJdbcUrl();
    }

    @Override
    public String username() {
        return container.getUsername();
    }

    @Override
    public String password() {
        return container.getPassword();
    }

    @Override
    public String description() {
        return "Testcontainers " + IMAGE + " at " + container.getJdbcUrl();
    }
}
