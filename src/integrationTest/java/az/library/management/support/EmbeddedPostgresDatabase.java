package az.library.management.support;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

import java.io.IOException;

/** Native PostgreSQL 18 process (zonky embedded-postgres). No Docker. Stopped by a JVM shutdown hook. */
final class EmbeddedPostgresDatabase extends TestDatabase {

    private final EmbeddedPostgres postgres;

    private EmbeddedPostgresDatabase(EmbeddedPostgres postgres) {
        this.postgres = postgres;
    }

    static EmbeddedPostgresDatabase start() {
        try {
            // max_connections well above (main context + second instance + lock-timeout context) pools + fixtures.
            EmbeddedPostgres postgres = EmbeddedPostgres.builder()
                    .setServerConfig("max_connections", "200")
                    .start();
            EmbeddedPostgresDatabase database = new EmbeddedPostgresDatabase(postgres);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    postgres.close();
                } catch (IOException ignored) {
                    // JVM is exiting; nothing useful to do.
                }
            }, "embedded-postgres-shutdown"));
            return database;
        } catch (IOException e) {
            throw new IllegalStateException("Could not start embedded PostgreSQL", e);
        }
    }

    @Override
    public String jdbcUrl() {
        return postgres.getJdbcUrl("postgres", "postgres");
    }

    @Override
    public String username() {
        return "postgres";
    }

    @Override
    public String password() {
        return "";
    }

    @Override
    public String description() {
        return "embedded PostgreSQL on port " + postgres.getPort();
    }

    /** Stops the server now (used by the local launcher's graceful shutdown). */
    void stop() throws IOException {
        postgres.close();
    }
}
