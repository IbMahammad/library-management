package az.library.management.support;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * One real PostgreSQL 18 server per test JVM, started as a native process (zonky embedded-postgres, no Docker) and
 * stopped by a shutdown hook. {@link #newConnection()} gives plain JDBC connections outside the application's pool,
 * for fixtures, lock blockers and assertions.
 */
public final class TestDatabase {

    private static TestDatabase instance;

    private final EmbeddedPostgres postgres;

    private TestDatabase(EmbeddedPostgres postgres) {
        this.postgres = postgres;
    }

    /** Started on first use and shared by every test class (and every extra application context) in this JVM. */
    public static synchronized TestDatabase get() {
        if (instance == null) {
            System.setProperty("liquibase.analytics.enabled", "false");
            try {
                EmbeddedPostgres postgres = EmbeddedPostgres.builder()
                        // Room for several application pools plus fixture connections.
                        .setServerConfig("max_connections", "200")
                        // Without this, initdb takes the operating system locale (on Windows e.g.
                        // "English_United States.1252"), whose lower() leaves letters such as the Azerbaijani "İ"
                        // unchanged. The builtin C.UTF-8 locale lower-cases by Unicode on every OS, like a UTF-8
                        // server locale does, so case-insensitive search and uniqueness behave the same everywhere.
                        .setLocaleConfig("locale-provider", "builtin")
                        .setLocaleConfig("builtin-locale", "C.UTF-8")
                        .start();
                Runtime.getRuntime().addShutdownHook(new Thread(() -> stopQuietly(postgres), "embedded-postgres-shutdown"));
                instance = new TestDatabase(postgres);
            } catch (IOException e) {
                throw new IllegalStateException("Could not start embedded PostgreSQL", e);
            }
        }
        return instance;
    }

    public String jdbcUrl() {
        return postgres.getJdbcUrl("postgres", "postgres");
    }

    public String username() {
        return "postgres";
    }

    public String password() {
        return "";
    }

    /** A new connection (autocommit on). Its own lock_timeout keeps a leaked lock from hanging the suite forever. */
    public Connection newConnection() {
        try {
            Connection connection = DriverManager.getConnection(jdbcUrl(), username(), password());
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET lock_timeout = '20s'");
                statement.execute("SET statement_timeout = '120s'");
            }
            return connection;
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot connect to the embedded PostgreSQL", e);
        }
    }

    /** Spring command-line arguments that point an application at this database. */
    public String[] springDatasourceArgs() {
        return new String[]{
                "--spring.datasource.url=" + jdbcUrl(),
                "--spring.datasource.username=" + username(),
                "--spring.datasource.password=" + password()};
    }

    void stop() {
        stopQuietly(postgres);
    }

    private static void stopQuietly(EmbeddedPostgres postgres) {
        try {
            postgres.close();
        } catch (IOException ignored) {
            // The JVM is exiting; nothing useful to do.
        }
    }
}
