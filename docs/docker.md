# Running the Library Management API with Docker

This guide starts the API and a PostgreSQL 18 database on a Windows 11 PC using Docker Desktop.
Every command is a **PowerShell** command, run from the repository root (`D:\IdeaProjects\library-management`).
Run them one per line. They work in both Windows PowerShell 5.1 and PowerShell 7.

| File | Purpose |
|------|---------|
| `Dockerfile` | Multi-stage image: Gradle build on `eclipse-temurin:21-jdk`, runtime on `eclipse-temurin:21-jre` as a non-root user |
| `compose.yaml` | `db` (PostgreSQL 18) + `app` (this API) |
| `.dockerignore` | Keeps the build context small (allowlist) |
| `.env.example` | Template for your local `.env` (git-ignored) |

## 1. Prerequisites

- **Docker Desktop** running with the WSL 2 backend (Linux containers). Check:

  ```powershell
  docker version
  docker compose version
  ```

  Both must print a *Server* / version section without errors. Compose v2 (`docker compose`, with a space) is required.
- **Free ports**: `8080` (API) and `5432` (PostgreSQL, loopback only). See [Troubleshooting](#7-troubleshooting) if either is taken.
- **Internet access for the first build**: base images are pulled from Docker Hub and Gradle downloads its distribution and the dependencies.
- You do **not** need Java or Gradle installed to run the stack. The image builds the jar itself.

Optional but recommended: run the tests on the host before building the image. The image build does not run them (see the header of the `Dockerfile` for why).

```powershell
.\gradlew.bat test
.\gradlew.bat integrationTest
```

`integrationTest` uses an embedded PostgreSQL process and does **not** need Docker. No Gradle task uses Docker.

## 2. Configure

```powershell
Copy-Item .env.example .env
```

`.env` is git-ignored. **Set `JWT_SECRET` before the first launch**: the placeholder `change-me` is deliberately too
short, and the app refuses to start without a secret of at least 32 characters. Generate one (PowerShell 7):

```powershell
[Convert]::ToBase64String([System.Security.Cryptography.RandomNumberGenerator]::GetBytes(48))
```

and paste it as `JWT_SECRET=...` into `.env`. The other defaults are fine for local use. Compose stops with
`POSTGRES_PASSWORD is not set` / `JWT_SECRET is not set` if `.env` is missing.

| Variable | Default | Meaning |
|----------|---------|---------|
| `POSTGRES_DB` | `library` | Database name (first initialisation only) |
| `POSTGRES_USER` | `library` | Database user (first initialisation only) |
| `POSTGRES_PASSWORD` | `library-local-only` | Database password (first initialisation only) |
| `DB_HOST_PORT` | `5432` | Host port for PostgreSQL, bound to `127.0.0.1` |
| `LIBRARY_BUSINESS_ZONE` | `Asia/Baku` | Business time zone for borrow and return dates |
| `JWT_SECRET` | `change-me` (invalid) | Key that signs login tokens; at least 32 characters, required |
| `CORS_ALLOWED_ORIGINS` | empty | Browser origins allowed to call the API cross-origin; empty = none |
| `APP_MEMORY_LIMIT` | `1g` | App container memory limit. JVM heap = 70% of it |

The app receives `SPRING_DATASOURCE_URL=jdbc:postgresql://db:5432/<POSTGRES_DB>` and the matching username and password from `compose.yaml`.
Compose runs the app with `SPRING_PROFILES_ACTIVE=dev`, so Liquibase also loads the **dev seed data** (4 books,
4 members, 4 logins, 4 loans, 4 stock adjustments; logins in the README). This is a local development stack only.

> **Upgrading from the version before the security refactor:** the migration history was rewritten. Run
> `docker compose down -v` once to drop the old schema (this deletes the local data), then `docker compose up --build -d`.

## 3. First launch

```powershell
docker compose up --build -d
```

What happens:

1. `postgres:18-alpine` and the Temurin base images are pulled.
2. The image is built. The **first build is slow** (several minutes) because Gradle downloads its distribution and every dependency. Later builds reuse a BuildKit cache and only recompile when `src/main` changes.
3. `db` starts and initialises an empty cluster in the `library-management_pgdata` volume.
4. `app` starts only after `db` is **healthy** (`pg_isready` over TCP).
5. On startup the app runs the **Liquibase migrations** (and, in the dev profile, the seed data), then Hibernate validates the schema (`ddl-auto: validate`).

Watch it come up:

```powershell
docker compose ps
docker compose logs -f app
```

Press `Ctrl+C` to stop following the logs; the containers keep running. Look for a line like
`Started Application in ... seconds`. `docker compose ps` shows `app` as `healthy` about 15-90 seconds later.

## 4. Check that it works

```powershell
Invoke-RestMethod http://localhost:8080/actuator/health
```

Expected output (Windows PowerShell 5.1 prints it as a small table): `status` / `------` / `UP`. Details are hidden on purpose (`show-details: never`).
Probe groups are enabled too:

```powershell
Invoke-RestMethod http://localhost:8080/actuator/health/liveness
Invoke-RestMethod http://localhost:8080/actuator/health/readiness
```

API documentation (open in a browser):

- Swagger UI: <http://localhost:8080/swagger-ui.html>
- OpenAPI JSON: <http://localhost:8080/v3/api-docs>

```powershell
Start-Process http://localhost:8080/swagger-ui.html
```

In Swagger UI, call `POST /api/v1/auth/login` with `{"username":"librarian","password":"Librarian123!"}`, copy the
`accessToken`, click **Authorize** and paste it. Every other endpoint needs that token.

From PowerShell:

```powershell
$login = Invoke-RestMethod -Method Post http://localhost:8080/api/v1/auth/login -ContentType application/json `
  -Body '{"username":"librarian","password":"Librarian123!"}'
Invoke-RestMethod http://localhost:8080/api/v1/books -Headers @{ Authorization = "Bearer $($login.accessToken)" }
```

Inspect the database with a client (DBeaver, IntelliJ Database tool): host `127.0.0.1`, port `5432`
(or your `DB_HOST_PORT`), database, user and password from `.env`. Or use psql inside the container (replace `library` if you changed `POSTGRES_USER` or `POSTGRES_DB`):

```powershell
docker compose exec db psql -U library -d library
```

## 5. Everyday commands

Rebuild and restart after code changes (the data is kept):

```powershell
docker compose up --build -d app
```

Stop the containers and **keep the data**:

```powershell
docker compose stop
```

Start them again later:

```powershell
docker compose start
```

Remove the containers and the network but **keep the data volume**:

```powershell
docker compose down
```

Do **not** add `-v` unless you really want a full reset (next section). The volume `library-management_pgdata`
survives `stop`, `down`, image rebuilds and Docker Desktop restarts.

## 6. Full reset (DESTRUCTIVE)

> **Warning:** this permanently deletes the PostgreSQL volume, including every book, member and loan.
> There is no undo. Export anything you need first.

```powershell
docker compose down -v
docker compose up --build -d
```

`down -v` removes only the volumes declared in this `compose.yaml` (`library-management_pgdata`). Other projects' volumes are untouched.
The next `up` creates an empty database and Liquibase recreates the schema.

## 7. Troubleshooting

### Port 8080 or 5432 is already in use

The error looks like `Bind for 127.0.0.1:8080 failed: port is already allocated` or `ports are not available`. Find the owner:

```powershell
Get-NetTCPConnection -LocalPort 8080 -State Listen | Select-Object LocalAddress, LocalPort, OwningProcess
Get-Process -Id (Get-NetTCPConnection -LocalPort 8080 -State Listen).OwningProcess
```

(Use `5432` for the database port.) Then either stop that program (a local PostgreSQL service, another
`bootRun`, an IDE run configuration) or change the port:

- **Database**: set `DB_HOST_PORT=5433` in `.env`, then `docker compose up -d`. Inside the network the app still uses `db:5432`, so nothing else changes.
- **API**: edit the `app` port mapping in `compose.yaml` to `"127.0.0.1:8081:8080"` and open `http://localhost:8081/...`.

A local Windows PostgreSQL service often holds 5432. Check:

```powershell
Get-Service -Name postgresql*
```

### `gradlew` CRLF line endings / "bad interpreter" / "permission denied"

`.gitattributes` forces LF for `gradlew`, but an old checkout made with `core.autocrlf=true`, or a copy from a ZIP,
can still contain CRLF. The `Dockerfile` already strips CR characters and sets the exec bit inside the build
(`sed -i 's/\r$//' gradlew && chmod +x gradlew`). **That is the actual fix and you do not need to do anything**:
the image build works whatever line endings your copy has.

Optional, only if the folder is a git checkout (`git status` works): renormalise the working copy as well, so that
host tools such as Git Bash or WSL also get an LF `gradlew`:

```powershell
git add --renormalize .
git status
```

### The first build is slow or appears stuck

The first build downloads the Gradle 9.7.1 distribution (well over 100 MB) and all dependencies. This is normal.
Follow the progress with plain output:

```powershell
docker compose --progress plain build app
```

Later builds reuse the BuildKit cache mount (`id=library-management-gradle`). If a corporate proxy blocks
`services.gradle.org` or Maven Central, configure the proxy in Docker Desktop > Settings > Resources > Proxies.

### The build fails at `bootJar`

That is a compile error in the application code. Reproduce it on the host, where the output is easier to read:

```powershell
.\gradlew.bat bootJar
```

### `app` keeps restarting

```powershell
docker compose logs --tail=200 app
```

Common causes:

- **Liquibase / schema validation error**: a migration failed, or an entity does not match the schema (`ddl-auto: validate`). Fix the changelog or entity and rebuild.
- **Credentials changed after the first launch**: see the next section.
- **OutOfMemoryError**: raise `APP_MEMORY_LIMIT` in `.env` (for example `1536m`) and run `docker compose up -d`.

### Credentials changed after the first launch (`password authentication failed`)

`POSTGRES_USER`, `POSTGRES_PASSWORD` and `POSTGRES_DB` take effect **only when the volume is first initialised**.
If you edit them in `.env` afterwards, the app uses the new values, the database still has the old ones,
and `app` restarts in a loop with `FATAL: password authentication failed`. Either:

- put the old values back into `.env` and run `docker compose up -d`, or
- change the password inside the database (keeps the data):

  ```powershell
  docker compose exec db psql -U library -d library -c "ALTER USER library WITH PASSWORD 'new-password';"
  ```

- or do the destructive [full reset](#6-full-reset-destructive).

### `db` fails with an error about `/var/lib/postgresql/data`

PostgreSQL 18 images store data under `/var/lib/postgresql/18/docker` and expect the volume at
`/var/lib/postgresql`. That is how `compose.yaml` mounts it. You see this error only if the mount was changed back to
the pre-18 path `/var/lib/postgresql/data`, or if the `library-management_pgdata` volume holds data from an older
PostgreSQL major version. In the second case, either dump and restore the old data or reset (destructive).

### `app` shows `unhealthy`

The container healthcheck calls `GET /actuator/health` and needs HTTP 200. Health is `DOWN`, and the check fails, when the database is unreachable:

```powershell
docker compose ps
docker inspect --format "{{json .State.Health}}" library-management-app-1
```

## 8. Static review (performed without running Docker; re-verified against the final files)

Reviewed on 2026-11-16 by reading the files only. No image was built and no container was started; the first
build and launch are left to you. Each check names the file and quotes the relevant text (no line numbers, so edits do not make it stale).

| # | Check | Result | Verified against |
|---|-------|--------|------------------|
| 1 | **JAR path**: build output name matches what the runtime stage copies | OK | `build.gradle` `archiveFileName = 'library-management.jar'`, `build.gradle` plain `jar` `enabled = false`; `Dockerfile` `test -f build/libs/library-management.jar`; `Dockerfile` `COPY --from=build /workspace/build/libs/library-management.jar /app/app.jar`; `Dockerfile` `-jar /app/app.jar`. **Verified on the host:** `.\gradlew.bat bootJar` produced exactly one file, `build/libs/library-management.jar`, and `java -jar` on it booted (health UP, Swagger UI and `/v3/api-docs` served). |
| 2 | **Java versions**: build 21 / runtime 21 / toolchain 21 | OK | `Dockerfile` `eclipse-temurin:21-jdk`; `Dockerfile` `eclipse-temurin:21-jre`; `build.gradle` `JavaLanguageVersion.of(21)`; wrapper `gradle-9.7.1-bin.zip`. |
| 3 | **DB hostname**: the app reaches PostgreSQL by service name | OK | `compose.yaml` `SPRING_DATASOURCE_URL: jdbc:postgresql://db:5432/${POSTGRES_DB:-library}`; `application.yaml` reads `SPRING_DATASOURCE_URL`. |
| 4 | **Ports**: app 8080 and DB, both loopback-only | OK | `application.yaml` `port: 8080`; `Dockerfile` `EXPOSE 8080`; `compose.yaml` `"127.0.0.1:8080:8080"` (changed to loopback after the security review); `compose.yaml` `"127.0.0.1:${DB_HOST_PORT:-5432}:5432"`. No context path or separate management port, so `/actuator/health` is on 8080. |
| 5 | **Readiness checks** | OK | `compose.yaml` `pg_isready -h 127.0.0.1` (TCP); `compose.yaml` `condition: service_healthy`; `Dockerfile` `HEALTHCHECK` (bash `/dev/tcp`, `GET /actuator/health`, expects `HTTP/... 200`); `application.yaml` `include: health,info`, `application.yaml` probes enabled. **Verified on the host jar:** `/actuator/health` returned 200 `{"status":"UP"}`. |
| 6 | **Migrations at startup** | OK | `build.gradle` `spring-boot-starter-liquibase`; `application.yaml` `change-log: classpath:db/changelog/db.changelog-master.yaml` (present, with `changes/001-book.yaml` … `006-indexes.yaml` and the dev-only `100-seed-data.yaml`); `application.yaml` Liquibase gets its own DataSource without request timeouts; `application.yaml` `ddl-auto: validate`. **Verified:** every integration test boots the app with Liquibase + validate on PostgreSQL 18.6, and `SchemaIT` runs the dev profile on a fresh database (seed loaded, consistent). Not verified in a container (user check). |
| 7 | **Volume path** (PostgreSQL 18 layout) | OK (static) | `compose.yaml` `postgres:18-alpine`; `compose.yaml` `pgdata:/var/lib/postgresql`; `compose.yaml` named volume. **Not run:** persistence across `down`/`up` is the user's first-launch check (README). |
| 8 | **Non-root user, privileges** | OK (static) | `Dockerfile` `useradd --uid 10001`; `Dockerfile` `USER 10001:10001`; `compose.yaml` app `no-new-privileges`, `compose.yaml` app `cap_drop: [ALL]`; `compose.yaml` db `no-new-privileges`. The two lines added after the security review (`cap_drop`, db `no-new-privileges`) are unexercised: if a service fails to start because of them, remove that line. |
| 9 | Build context includes the Gradle wrapper jar | OK | `.dockerignore`: `*`, then `!gradlew`, `!gradle`, `!src` minus `src/test` and `src/integrationTest`; no `*.jar` exclusion. |
| 10 | CRLF / exec-bit safety for `gradlew` | OK | `Dockerfile` `sed -i 's/\r$//' gradlew && chmod +x gradlew`; `.gitattributes` `* text=auto eol=lf`. |
| 11 | Business zone passed through | OK | `compose.yaml` `LIBRARY_BUSINESS_ZONE`; `application.yaml` `business-zone: ${LIBRARY_BUSINESS_ZONE:Asia/Baku}`. The container JVM runs in UTC; business dates use the configured zone, not the JVM zone (tests rerun with `-Duser.timezone=UTC` and `America/Los_Angeles` pass). |
| 12 | Secrets are not baked into the image or committed | OK | `.gitignore` `.env`; `.env` is outside the `.dockerignore` allowlist; `compose.yaml` requires `POSTGRES_PASSWORD` and `JWT_SECRET` from `.env`; `.env.example` holds only an invalid `JWT_SECRET` placeholder. |
| 13 | No obsolete `version:` key in Compose | OK | `compose.yaml` `name: library-management`. |
