package az.library.management.support;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * The PostgreSQL 18 server used by the acceptance suite, selected by the system property
 * {@code library.test.database} (set by the Gradle task):
 * <ul>
 *   <li>{@code embedded} (task {@code integrationTest}, also the default): one native zonky PostgreSQL process per JVM.
 *       No Docker.</li>
 *   <li>{@code testcontainers} (task {@code dockerIntegrationTest}): a {@code postgres:18-alpine} container. The
 *       Testcontainers classes are referenced only by {@code TestcontainersPostgresDatabase}, which is loaded
 *       reflectively on that branch, so an embedded run never starts a container and never contacts Docker.</li>
 * </ul>
 * Fixture, blocker and poller connections come from {@link #newConnection()}: plain {@link DriverManager}
 * connections outside the application's Hikari pool and outside any application transaction.
 */
public abstract class TestDatabase {

    public static final String PROPERTY = "library.test.database";

    private static volatile TestDatabase instance;

    /** Lazily started, shared by every test class (and every extra application context) in this JVM. */
    public static TestDatabase get() {
        TestDatabase local = instance;
        if (local == null) {
            synchronized (TestDatabase.class) {
                local = instance;
                if (local == null) {
                    local = create(System.getProperty(PROPERTY, "embedded"));
                    instance = local;
                }
            }
        }
        return local;
    }

    private static TestDatabase create(String kind) {
        System.setProperty("liquibase.analytics.enabled", "false");
        return switch (kind) {
            case "embedded" -> EmbeddedPostgresDatabase.start();
            case "testcontainers" -> startReflectively("az.library.management.support.TestcontainersPostgresDatabase");
            default -> throw new IllegalStateException("Unknown " + PROPERTY + "='" + kind
                    + "'; expected 'embedded' or 'testcontainers'");
        };
    }

    private static TestDatabase startReflectively(String className) {
        try {
            return (TestDatabase) Class.forName(className).getMethod("start").invoke(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not start " + className, e);
        }
    }

    public abstract String jdbcUrl();

    public abstract String username();

    public abstract String password();

    public abstract String description();

    /**
     * A new physical connection (autocommit on). Its own {@code lock_timeout} keeps a leaked lock from hanging the
     * suite forever: a fixture statement fails after 20 s instead.
     */
    public Connection newConnection() {
        try {
            Connection connection = DriverManager.getConnection(jdbcUrl(), username(), password());
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET lock_timeout = '20s'");
                statement.execute("SET statement_timeout = '120s'");
            }
            return connection;
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot connect to " + description(), e);
        }
    }

    /** Command-line style Spring properties pointing an application context at this database. */
    public String[] springDatasourceArgs() {
        return new String[]{
                "--spring.datasource.url=" + jdbcUrl(),
                "--spring.datasource.username=" + username(),
                "--spring.datasource.password=" + password()};
    }
}
