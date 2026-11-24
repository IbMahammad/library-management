package az.library.management.support;

import az.library.management.Application;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * An additional, independent application instance (own Spring context, own Hikari pool, own Tomcat on a random port)
 * against the shared test database. Used to prove there is no JVM-local coordination (multi-instance races) and for
 * settings fixed per connection (lock_timeout via Hikari connection-init-sql).
 *
 * <p>Properties are passed as command-line arguments, which take precedence over application.yaml
 * (SpringApplicationBuilder#properties would not). Each key is passed once: Spring joins repeated command-line
 * values with commas.
 */
public final class AppInstance implements AutoCloseable {

    private final ConfigurableApplicationContext context;
    private final ApiClient api;

    private AppInstance(ConfigurableApplicationContext context) {
        this.context = context;
        String port = context.getEnvironment().getProperty("local.server.port");
        if (port == null) {
            throw new IllegalStateException("Second instance did not report local.server.port");
        }
        this.api = new ApiClient(Integer.parseInt(port));
    }

    /**
     * Starts an instance with the same test timeouts as the main test context; {@code overrides} are
     * {@code --key=value} arguments that replace those defaults.
     */
    public static AppInstance start(String... overrides) {
        Map<String, String> properties = baseProperties();
        properties.put("library.db.lock-timeout", "30s");
        properties.put("library.db.statement-timeout", "60s");
        for (String override : overrides) {
            if (!override.startsWith("--") || !override.contains("=")) {
                throw new IllegalArgumentException("Expected --key=value, got " + override);
            }
            int eq = override.indexOf('=');
            properties.put(override.substring(2, eq), override.substring(eq + 1));
        }
        return run(properties);
    }

    /** Starts an instance with ONLY the database coordinates and port overridden (production defaults otherwise). */
    public static AppInstance startWithProductionDefaults() {
        return run(baseProperties());
    }

    private static Map<String, String> baseProperties() {
        TestDatabase database = TestDatabase.get();
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put("spring.datasource.url", database.jdbcUrl());
        properties.put("spring.datasource.username", database.username());
        properties.put("spring.datasource.password", database.password());
        properties.put("server.port", "0");
        properties.put("spring.main.banner-mode", "off");
        properties.put("library.security.jwt-secret", TestTokens.SECRET);
        return properties;
    }

    private static AppInstance run(Map<String, String> properties) {
        String[] args = properties.entrySet().stream()
                .map(e -> "--" + e.getKey() + "=" + e.getValue())
                .toArray(String[]::new);
        return new AppInstance(new SpringApplicationBuilder(Application.class).run(args));
    }

    public ApiClient api() {
        return api;
    }

    public ConfigurableApplicationContext context() {
        return context;
    }

    @Override
    public void close() {
        context.close();
    }
}
