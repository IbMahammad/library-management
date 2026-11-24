package az.library.management.support;

import az.library.management.Application;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Test-only launcher for manual / Postman (newman) runs WITHOUT Docker: starts the embedded native PostgreSQL 18
 * (zonky) and the real application on port 8080 (override with {@code --server.port=...}).
 *
 * <p>Graceful stop: create the file given by {@code -Dlibrary.stop-file=<path>} (default
 * {@code build/local-embedded-app.stop}); the application context is closed and the PostgreSQL process stopped,
 * so no orphaned {@code postgres} process is left behind. Ctrl+C works as well (shutdown hook).
 *
 * <p>Not a Spring component and not on the production classpath (lives in src/integrationTest).
 */
public final class LocalEmbeddedApp {

    private LocalEmbeddedApp() {
    }

    public static void main(String[] args) throws Exception {
        Path stopFile = Path.of(System.getProperty("library.stop-file", "build/local-embedded-app.stop"));
        Files.deleteIfExists(stopFile);

        TestDatabase database = TestDatabase.get();
        List<String> appArgs = new ArrayList<>(List.of(database.springDatasourceArgs()));
        boolean portGiven = false;
        for (String arg : args) {
            portGiven |= arg.startsWith("--server.port=");
            appArgs.add(arg);
        }
        if (!portGiven) {
            appArgs.add("--server.port=8080");
        }
        // Dev profile: Liquibase loads the seed data (logins documented in README.md).
        appArgs.add("--spring.profiles.active=dev");
        // Without JWT_SECRET the app refuses to start; this throwaway launcher then signs with a random per-run key.
        if (System.getenv("JWT_SECRET") == null) {
            byte[] random = new byte[48];
            new java.security.SecureRandom().nextBytes(random);
            appArgs.add("--library.security.jwt-secret=" + java.util.Base64.getEncoder().encodeToString(random));
        }

        ConfigurableApplicationContext context = new SpringApplicationBuilder(Application.class)
                .run(appArgs.toArray(String[]::new));
        System.out.println("LocalEmbeddedApp READY on port " + context.getEnvironment().getProperty("local.server.port")
                + "; create " + stopFile.toAbsolutePath() + " to stop");

        while (!Files.exists(stopFile) && context.isActive()) {
            Thread.sleep(500); // polling a stop file in a dev launcher, not test synchronisation
        }
        context.close();
        database.stop();
        Files.deleteIfExists(stopFile);
        System.out.println("LocalEmbeddedApp STOPPED");
        System.exit(0);
    }
}
