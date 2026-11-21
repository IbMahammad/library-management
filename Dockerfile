# Tətbiqin Docker image-ini qurur: əvvəl Gradle ilə JAR faylı yığılır, sonra həmin JAR yalnız Java işlədən
# kiçik image-də, root olmayan istifadəçi ilə başladılır.
# Library Management REST API - container image.
#
# Two stages:
#   build   : eclipse-temurin:21-jdk (Ubuntu) runs the Gradle wrapper and produces the Spring Boot fat jar.
#   runtime : eclipse-temurin:21-jre (Ubuntu) runs that jar as a non-root user.
#
# Java versions line up across the board: build JDK 21 = runtime JRE 21 = Gradle toolchain 21
# (build.gradle: JavaLanguageVersion.of(21)). Gradle sees that the JDK it runs on already satisfies the
# toolchain, so the foojay resolver never needs to download another JDK inside the build.
#
# Tests are deliberately NOT run here. `bootJar` depends only on compileJava/processResources/classes:
#   * `test` gives no value inside an image build, because a failure is easier to read and fix on the host
#     (`.\gradlew.bat test`).
#   * `integrationTest` starts an embedded native PostgreSQL 18 process (zonky). PostgreSQL refuses to run as
#     root, and build steps run as root. It also downloads platform-specific binaries and would make every
#     image build slow and flaky.
#   * `dockerIntegrationTest` needs a Docker daemon, which a build step does not have (and must not have).
# Run `.\gradlew.bat check` on the host before building the image. See docs/docker.md.

############################
# Stage 1: build
############################
FROM eclipse-temurin:21-jdk AS build

WORKDIR /workspace

# 1) Gradle wrapper first. It rarely changes, so this layer stays cached.
COPY gradlew ./
COPY gradle/ gradle/
# A Windows checkout with core.autocrlf=true (or a copy made outside git) can give gradlew CRLF line endings,
# which fail with "/bin/sh^M: bad interpreter". Files copied from Windows can also lose their exec bit.
# Normalising both here makes the build independent of how the repository was checked out.
RUN sed -i 's/\r$//' gradlew && chmod +x gradlew

# 2) Build scripts next. This step downloads the Gradle 9.7.1 distribution and the plugins
#    (Spring Boot, foojay) and resolves the runtime dependency graph. It only re-runs when a build script changes.
#    Every gradlew RUN uses the SAME cache mount, so downloads are shared between steps and kept across builds
#    (BuildKit, the default builder in Docker Desktop). The cache is never baked into an image layer.
COPY settings.gradle build.gradle gradle.properties ./
RUN --mount=type=cache,id=library-management-gradle,target=/root/.gradle \
    ./gradlew --no-daemon --quiet dependencies --configuration runtimeClasspath > /dev/null

# 3) Application sources (main source set only; test sources are excluded by .dockerignore).
COPY src/main/ src/main/
RUN --mount=type=cache,id=library-management-gradle,target=/root/.gradle \
    ./gradlew --no-daemon bootJar \
 && ls -l build/libs/ \
 && test -f build/libs/library-management.jar

############################
# Stage 2: runtime
############################
FROM eclipse-temurin:21-jre AS runtime

# Dedicated unprivileged account. 10001 avoids the `ubuntu` user (UID 1000) shipped in recent Ubuntu bases.
RUN groupadd --gid 10001 library \
 && useradd --uid 10001 --gid 10001 --no-create-home --home-dir /app --shell /usr/sbin/nologin library

WORKDIR /app

# Exact artifact path: build.gradle sets bootJar archiveFileName = "library-management.jar" and disables
# the plain jar, so build/libs contains exactly this one file. It stays owned by root (read-only for the app user).
COPY --from=build /workspace/build/libs/library-management.jar /app/app.jar

USER 10001:10001

EXPOSE 8080

# Healthcheck without curl/wget. Whether those ship in the Temurin image is an implementation detail that can
# change, so we rely only on what every Ubuntu base guarantees: bash (its /dev/tcp redirection), coreutils
# (timeout, head) and grep, which are all "Essential" packages. The check sends one HTTP request to
# /actuator/health (spring-boot-starter-actuator exposes it by default) and passes only on an HTTP 200 status
# line, which Spring returns when the aggregate status is UP (database included).
# start-period covers JVM start plus Liquibase migrations on a fresh database.
HEALTHCHECK --interval=15s --timeout=5s --start-period=90s --retries=5 \
  CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'GET /actuator/health HTTP/1.1\\r\\nHost: localhost\\r\\nConnection: close\\r\\n\\r\\n' >&3 && timeout 4 head -n 1 <&3 | grep -q '^HTTP/[0-9.]* 200'"]

# JVM flags:
#   MaxRAMPercentage=70     heap is sized from the container memory limit (container support is on by default
#                           in JDK 21), leaving about 30% for metaspace, code cache, thread stacks and buffers.
#   ExitOnOutOfMemoryError  exit on OOM so the restart policy brings up a clean JVM instead of leaving a
#                           half-broken one running.
# Exec form keeps java as PID 1, so it receives SIGTERM directly from `docker compose stop` and shuts down cleanly.
# Extra flags can be added without rebuilding by setting JAVA_TOOL_OPTIONS (the JVM reads it natively).
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70.0", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/app.jar"]
