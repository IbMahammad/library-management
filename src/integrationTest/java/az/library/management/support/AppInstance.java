package az.library.management.support;

import az.library.management.Application;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A second, independent application (own Spring context, own Tomcat on a random port) against the shared test
 * database. Used by tests that need different start-up settings: the dev profile (seed data) and a short JWT secret.
 *
 * <p>Settings are passed as {@code --key=value} command-line arguments. Each key is passed only once, because Spring
 * joins repeated command-line values with commas instead of letting the last one win.
 */
public final class AppInstance implements AutoCloseable {

    private final ConfigurableApplicationContext context;
    private final ApiClient api;

    private AppInstance(ConfigurableApplicationContext context) {
        this.context = context;
        String port = context.getEnvironment().getProperty("local.server.port");
        this.api = new ApiClient(Integer.parseInt(port));
    }

    /** Starts an instance on the test database; {@code overrides} are extra {@code --key=value} arguments. */
    public static AppInstance start(String... overrides) {
        TestDatabase database = TestDatabase.get();
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put("spring.datasource.url", database.jdbcUrl());
        properties.put("spring.datasource.username", database.username());
        properties.put("spring.datasource.password", database.password());
        properties.put("server.port", "0");
        properties.put("spring.main.banner-mode", "off");
        properties.put("library.security.jwt-secret", TestTokens.SECRET);
        for (String override : overrides) {
            int equalsSign = override.indexOf('=');
            properties.put(override.substring(2, equalsSign), override.substring(equalsSign + 1));
        }
        List<String> args = new ArrayList<>();
        for (Map.Entry<String, String> property : properties.entrySet()) {
            args.add("--" + property.getKey() + "=" + property.getValue());
        }
        return new AppInstance(new SpringApplicationBuilder(Application.class).run(args.toArray(String[]::new)));
    }

    public ApiClient api() {
        return api;
    }

    @Override
    public void close() {
        context.close();
    }
}
