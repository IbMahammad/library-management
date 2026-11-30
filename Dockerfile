# Stage 1: build the jar with the Gradle wrapper (tests run on the host: gradlew.bat test integrationTest).
FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace
COPY gradlew settings.gradle build.gradle gradle.properties ./
COPY gradle/ gradle/
RUN chmod +x gradlew && ./gradlew --no-daemon dependencies > /dev/null
COPY src/main/ src/main/
RUN ./gradlew --no-daemon bootJar

# Stage 2: only a Java runtime and the jar, run as a normal (non-root) user.
FROM eclipse-temurin:21-jre
RUN useradd --uid 10001 --no-create-home library
WORKDIR /app
COPY --from=build /workspace/build/libs/library-management.jar app.jar
USER library
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
