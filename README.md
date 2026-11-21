# Library Management API

REST API for lending library books: books, members, borrowing and returning, with strict stock and per-member limits
that hold under concurrency, including several application instances.

**Stack:** Java 21 · Spring Boot 4.1.2 (Spring 7, Hibernate 7.4, Jackson 3) · PostgreSQL 18 · Liquibase 5 ·
springdoc-openapi 3.2 · Gradle 9.7.1 wrapper · Docker Compose.

## Business rules

| Rule | Behaviour |
|---|---|
| Stock | Borrowing a book with `availableCopies = 0` → **409** `BOOK_UNAVAILABLE` “Kitab hal-hazırda mövcud deyil”. No loan is created, stock is unchanged. |
| Member limit | At most **3 ACTIVE** loans per member (RETURNED loans don't count) → **409** `LOAN_LIMIT_REACHED` “Maksimum götürmə limitinə çatmısınız”. If both rules fail, the stock error is reported. |
| Atomic borrow | One ACTIVE loan + stock −1 in one database transaction; any failure leaves both unchanged. |
| Atomic return | Only an ACTIVE loan: status RETURNED, `returnDate` = today, stock +1 in one transaction. A repeated or simultaneous second return → **409** `LOAN_ALREADY_RETURNED`; the first `returnDate` is kept. |

The server owns `id`, `availableCopies`, `status`, `borrowDate`, `returnDate`, `createdAt`. Sending any of them is a
**400**. **Business time zone: `Asia/Baku`** (UTC+4, no DST), configurable with `LIBRARY_BUSINESS_ZONE`. Dates come from
an injectable `java.time.Clock`.

Errors are RFC 9457 `application/problem+json` with a stable `code`. Messages are Azerbaijani by default; send
`Accept-Language: en` for English. 400 = malformed input, 404 = unknown resource, 409 = the business conflicts above
(plus duplicate ISBN / e-mail), 503 = lock timeout or database unavailable, 500 = anything else (including a failed
commit, whose outcome may be unknown). Bodies never contain SQL, stack traces or credentials.

How concurrency is made safe (row locks in a fixed order, re-checks after waiting, a database-level backstop for the
member limit) is explained in [docs/design/transactions.md](docs/design/transactions.md).

## Project layout

```
Layer-first packages, following the conventions of the team's reference project (`spring2`):

src/main/java/az/library/management
  Application.java      entry point
  controller/           HTTP endpoints: BookControllerV1, MemberControllerV1, LoanControllerV1
  service/              business rules and transactions: BooksService, MembersService, LoansService (borrow/return)
  repository/           Spring Data JPA + explicit locking SQL: BooksRepository, MembersRepository, LoansRepository
  model/entity/         JPA mappings: BooksEntity, MembersEntity, LoansEntity
  model/enums/          LoanStatus
  model/projection/     LoanLockView: values read by the loan row lock
  model/request/        *CreateRequestV1 records + validation
  model/response/       *ResponseV1 records, PageResponse, ErrorResponse (RFC 9457 body)
  exceptions/           ApiException + one subclass per business error, ErrorCode
  handler/              GlobalExceptionHandler, InfrastructureFailureClassifier
  filter/               SecurityHeadersFilter
  config/               clock, locale, OpenAPI, commit-aware transaction manager
src/main/resources
  application.yaml
  messages.properties (Azerbaijani, default), messages_en.properties
  db/changelog/db.changelog-master.yaml + changes/V1__…V4__ (Liquibase, schema authority)
src/test            unit + web-slice tests, same packages as main (no database, no Docker)
src/integrationTest acceptance tests against real PostgreSQL 18
postman/            Postman collection
```

## Where to start reading

1. `controller/LoanControllerV1` → `service/LoansService` (`borrow`, `returnLoan`): every business rule is a numbered
   step there.
2. `repository/LoansRepository`, `BooksRepository`, `MembersRepository`: the few native queries (row locks, guarded
   stock updates) and why each exists.
3. `handler/GlobalExceptionHandler`: how exceptions become the JSON error body.
4. Only if you need the full concurrency proof: [docs/design/transactions.md](docs/design/transactions.md).

## Tests (PowerShell, from the repository root)

```powershell
.\gradlew.bat test                    # unit + web-slice tests: no database, no Docker
.\gradlew.bat integrationTest         # acceptance tests on an EMBEDDED PostgreSQL 18 process: no Docker
.\gradlew.bat dockerIntegrationTest   # the same acceptance tests on a Testcontainers PostgreSQL 18: REQUIRES Docker
```

`.\gradlew.bat build` runs `test` and `integrationTest` but never `dockerIntegrationTest`. Don't use `bootBuildImage`
(it builds an image through the Docker daemon); the `Dockerfile` is the supported image build. The build uses a Java 21
toolchain; Gradle finds an installed JDK 21 (or downloads one).

## First launch with Docker

Docker Desktop must be running. Then:

```powershell
Copy-Item .env.example .env
docker compose up --build -d
docker compose logs -f app        # wait for "Started Application", then Ctrl+C
Invoke-RestMethod http://localhost:8080/actuator/health
```

The first build takes a few minutes (Gradle downloads its dependencies inside the build). Liquibase creates the schema
on startup. The API and the database are published on `127.0.0.1` only. Full guide and troubleshooting:
[docs/docker.md](docs/docker.md).

- **Swagger UI:** <http://localhost:8080/swagger-ui.html>
- **OpenAPI JSON:** <http://localhost:8080/v3/api-docs>

## Postman

Import `postman/library-management.postman_collection.json` (Postman → Import). Its `baseUrl` variable defaults to
`http://localhost:8080`. Run the folders with the Collection Runner:

1. **First run**: creates a one-copy book and members, borrows the book, sees stock 0, gets the stock error, returns
   the book, sees stock 1, gets the duplicate-return conflict.
2. **Member limit**: reaches the 3-loan limit while the requested book still has copies.

Every request creates its own data and stores the generated IDs in collection variables, so you can rerun the
collection without editing IDs. Folder 3, **Errors & i18n**, covers validation, unknown IDs and English messages.

Without Docker you can serve the API on port 8080 backed by an embedded PostgreSQL (test-only data, discarded on exit),
and run the collection from the command line:

```powershell
.\gradlew.bat runLocalEmbeddedApp                      # terminal 1, wait for "LocalEmbeddedApp READY on port 8080"
npx.cmd --yes newman run postman\library-management.postman_collection.json   # terminal 2 (Node.js required)
New-Item build\local-embedded-app.stop                 # terminal 2: clean stop (closes the app and PostgreSQL)
```

Prefer the stop file to Ctrl+C: on Windows, Ctrl+C on a Gradle-launched JVM can skip shutdown hooks and leave the
embedded `postgres.exe` running.

## Shut down

```powershell
docker compose stop      # stop, keep containers and data
docker compose down      # remove containers and network, KEEP the data volume
```

Never add `-v` unless you want to delete all data (`docker compose down -v` deletes the `library-management_pgdata`
volume).

## Caveats

- No authentication: this is a local application. Add authentication before exposing it beyond `127.0.0.1`.
- Base images use version tags, not digests.
