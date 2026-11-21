package az.library.management.performance;

import az.library.management.Application;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.hibernate.stat.Statistics;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Self-contained helpers for the performance measurements (no dependency on {@code support/**}). Embedded native
 * PostgreSQL (zonky), no Docker. The application is booted with PRODUCTION pool/timeout defaults (pool 10,
 * connection-timeout 5s, lock_timeout 5s, statement_timeout 15s): only the datasource coordinates and the statement
 * inspector / statistics are overridden.
 */
final class PerfSupport {

    static final Path OUT_DIR = Path.of("build", "perf");

    private PerfSupport() {
    }

    // ------------------------------------------------------------------------------------------- database / app

    /** {@code extraConf} lines are appended to postgresql.conf after initdb (avoids pg_ctl -o shell quoting on Windows). */
    static EmbeddedPostgres startPostgres(String extraConf) throws IOException {
        System.setProperty("liquibase.analytics.enabled", "false");
        EmbeddedPostgres.Builder builder = EmbeddedPostgres.builder();
        if (extraConf != null) {
            builder.setDataDirectoryCustomizer(dir -> {
                try {
                    Files.writeString(dir.toPath().resolve("postgresql.conf"), System.lineSeparator() + extraConf
                            + System.lineSeparator(), StandardCharsets.UTF_8, StandardOpenOption.APPEND);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
        return builder.start();
    }

    static ConfigurableApplicationContext startApp(EmbeddedPostgres pg, String... extraArgs) {
        List<String> args = new ArrayList<>(List.of(
                "--spring.datasource.url=" + pg.getJdbcUrl("postgres", "postgres") + "&ApplicationName=app",
                "--spring.datasource.username=postgres",
                "--spring.datasource.password=",
                "--server.port=0",
                "--spring.main.banner-mode=off",
                "--spring.jpa.properties.hibernate.generate_statistics=true",
                "--spring.jpa.properties.hibernate.session_factory.statement_inspector=" + SqlCapture.class.getName(),
                "--logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=WARN",
                "--logging.level.az.library.management=WARN",
                "--logging.level.org.springframework=WARN"));
        args.addAll(Arrays.asList(extraArgs));
        return new SpringApplicationBuilder(Application.class).run(args.toArray(String[]::new));
    }

    static int port(ConfigurableApplicationContext ctx) {
        return Integer.parseInt(ctx.getEnvironment().getRequiredProperty("local.server.port"));
    }

    static Statistics statistics(ConfigurableApplicationContext ctx) {
        return ctx.getBean(EntityManagerFactory.class).unwrap(SessionFactory.class).getStatistics();
    }

    static HikariPoolMXBean pool(ConfigurableApplicationContext ctx) {
        return ctx.getBean(HikariDataSource.class).getHikariPoolMXBean();
    }

    /** Raw connection OUTSIDE the Hikari pool (blockers, samplers, seeding, EXPLAIN). */
    static Connection rawConnection(EmbeddedPostgres pg, String appName) throws SQLException {
        return DriverManager.getConnection(pg.getJdbcUrl("postgres", "postgres") + "&ApplicationName=" + appName);
    }

    static long queryLong(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    static List<String> queryLines(Connection c, String sql) throws SQLException {
        List<String> lines = new ArrayList<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            while (rs.next()) {
                lines.add(rs.getString(1));
            }
        }
        return lines;
    }

    static void exec(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    // --------------------------------------------------------------------------------------------------- HTTP

    record Resp(int status, String body, long nanos) {
    }

    static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    static Resp call(int port, String method, String path, String jsonBody) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(60))
                .header("Accept", "application/json");
        if (jsonBody != null) {
            b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(jsonBody));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        long t0 = System.nanoTime();
        try {
            HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Resp(r.statusCode(), r.body(), System.nanoTime() - t0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    static long idOf(Resp r) {
        Matcher m = Pattern.compile("\"id\"\\s*:\\s*(\\d+)").matcher(r.body());
        if (!m.find()) {
            throw new IllegalStateException("No id in " + r.status() + " " + r.body());
        }
        return Long.parseLong(m.group(1));
    }

    static String borrowJson(long bookId, long memberId) {
        return "{\"bookId\":" + bookId + ",\"memberId\":" + memberId + "}";
    }

    // ------------------------------------------------------------------------------------------------ statistics

    static double percentile(List<Double> sorted, double p) {
        if (sorted.isEmpty()) {
            return Double.NaN;
        }
        int idx = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, idx)));
    }

    static double median(List<Double> values) {
        List<Double> s = new ArrayList<>(values);
        Collections.sort(s);
        return percentile(s, 50);
    }

    // ------------------------------------------------------------------------------------------------ output

    static synchronized void write(String file, String text) {
        try {
            Files.createDirectories(OUT_DIR);
            Files.writeString(OUT_DIR.resolve(file), text + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void reset(String file) {
        try {
            Files.createDirectories(OUT_DIR);
            Files.deleteIfExists(OUT_DIR.resolve(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Hibernate StatementInspector: records every SQL string Hibernate prepares (HQL-generated and native). */
    public static final class SqlCapture implements StatementInspector {

        static final ConcurrentLinkedQueue<String> SQL = new ConcurrentLinkedQueue<>();

        public SqlCapture() {
        }

        @Override
        public String inspect(String sql) {
            SQL.add(sql.replaceAll("\\s+", " ").trim());
            return sql;
        }

        static List<String> drain() {
            List<String> out = new ArrayList<>();
            String s;
            while ((s = SQL.poll()) != null) {
                out.add(s);
            }
            return out;
        }
    }
}
