# Library Management API

REST API for lending library books: books, members, borrowing and returning, with strict stock and per-member limits
that hold under concurrency, including several application instances, plus the librarian's catalogue administration
(edit, archive, stock adjustments, deleting records created by mistake).

**Stack:** Java 21 · Spring Boot 4.1.2 (Spring 7, Hibernate 7.4, Jackson 3) · PostgreSQL 18 · Liquibase 5 ·
springdoc-openapi 3.2 · Gradle 9.7.1 wrapper · Docker Compose.

## Business rules

| Rule | Behaviour |
|---|---|
| Stock | Borrowing a book with `availableCopies = 0` → **409** `BOOK_UNAVAILABLE` “Kitab hal-hazırda mövcud deyil”. No loan is created, stock is unchanged. |
| Member limit | At most **3 ACTIVE** loans per member (RETURNED loans don't count) → **409** `LOAN_LIMIT_REACHED` “Maksimum götürmə limitinə çatmısınız”. If both rules fail, the stock error is reported. |
| Atomic borrow | One ACTIVE loan + stock −1 in one database transaction; any failure leaves both unchanged. |
| Atomic return | Only an ACTIVE loan: status RETURNED, `returnDate` = today, stock +1 in one transaction. A repeated or simultaneous second return → **409** `LOAN_ALREADY_RETURNED`; the first `returnDate` is kept. |
| Archived book / inactive member | Cannot start a new loan → **409** `BOOK_ARCHIVED` / `MEMBER_INACTIVE`. Existing loans can always be returned. |

The server owns `id`, `availableCopies`, `totalCopies` (after creation), `archived`, `active`, `status`, `borrowDate`,
`returnDate`, `createdAt`. Sending any of them is a **400**. **Business time zone: `Asia/Baku`** (UTC+4, no DST), configurable with `LIBRARY_BUSINESS_ZONE`. Dates come from
an injectable `java.time.Clock`.

Errors are RFC 9457 `application/problem+json` with a stable `code`. Messages are Azerbaijani by default; send
`Accept-Language: en` for English. 400 = malformed input, 404 = unknown resource, 409 = the business conflicts above
(plus duplicate ISBN / e-mail), 503 = lock timeout or database unavailable, 500 = anything else (including a failed
commit, whose outcome may be unknown). Bodies never contain SQL, stack traces or credentials.

How concurrency is made safe (row locks in a fixed order, re-checks after waiting, a database-level backstop for the
member limit) is explained in [docs/design/transactions.md](docs/design/transactions.md).

## Administration (librarian)

> **Not admin-only.** There is no authentication, so anyone who can reach the API can call these endpoints. The API is
> published on `127.0.0.1` only; add authentication before exposing it further. A browser page you visit could also
> send the body-less `POST …/archive`, `…/deactivate`, `…/reactivate` and `…/return` requests (cross-site form posts);
> `PUT`, `DELETE` and JSON `POST`s are blocked by the browser's CORS preflight.

| Task | Endpoint | Rules |
|---|---|---|
| Fix a book's title, author, ISBN | `PUT /api/v1/books/{id}` | Replaces all three; an omitted or `null` `isbn` removes it. ISBN stays unique (409 `BOOK_ISBN_ALREADY_EXISTS`). Stock and `archived` cannot be sent (400). |
| Fix a member's name, e-mail | `PUT /api/v1/members/{id}` | Replaces both; e-mail stays unique, case-insensitive (409 `MEMBER_EMAIL_ALREADY_EXISTS`). |
| Add copies / withdraw copies | `POST /api/v1/books/{id}/stock-adjustments` `{type: ADD\|WITHDRAW, copies, reason}` | `ADD` raises total and available copies (total ≤ 10000, else 409 `TOTAL_COPIES_LIMIT_EXCEEDED`). `WITHDRAW` takes only copies on the shelf (else 409 `NOT_ENOUGH_AVAILABLE_COPIES`); a book can reach 0 copies (borrowing it then gives `BOOK_UNAVAILABLE`). The reason is required and kept. |
| Read the stock history | `GET /api/v1/books/{id}/stock-adjustments` | Oldest first, with the stock after each change. The copies a book was created with are not an entry. |
| Archive / reactivate a book | `POST /api/v1/books/{id}/archive`, `/reactivate` | Allowed with active loans; repeating it changes nothing. Stock adjustments stay possible for an archived book. |
| Deactivate / reactivate a member | `POST /api/v1/members/{id}/deactivate`, `/reactivate` | Allowed with active loans; the e-mail stays reserved. |
| Delete a record created by mistake | `DELETE /api/v1/books/{id}`, `/members/{id}` | Only without history: no loans (and, for a book, no stock adjustments). Otherwise 409 `BOOK_HAS_HISTORY` / `MEMBER_HAS_HISTORY`: archive or deactivate instead. |
| Find books / members | `GET /api/v1/books?q=&archived=`, `GET /api/v1/members?q=&active=` | `q` (max 100 chars) matches title, author or ISBN (hyphens ignored) / name or e-mail, case-insensitively. Without filters all records are listed, as before. |

Not covered: a copy **lost while borrowed** (the loan stays ACTIVE). Until a `LOST` loan status exists, return the
loan and then `WITHDRAW` one copy with the reason "lost by member". Two simultaneous edits that swap the ISBNs (or
e-mails) of two records can deadlock in PostgreSQL; one of them then gets `503 CONCURRENCY_TIMEOUT` and can be retried.

## Project layout

```
Layer-first packages, following the conventions of the team's reference project (`spring2`):

src/main/java/az/library/management
  Application.java      entry point
  controller/           HTTP endpoints: BookControllerV1, MemberControllerV1, LoanControllerV1
  service/              business rules and transactions: BooksService, MembersService, LoansService (borrow/return),
                        StockAdjustmentsService (add/withdraw copies)
  repository/           Spring Data JPA + explicit locking SQL: BooksRepository, MembersRepository, LoansRepository,
                        StockAdjustmentsRepository
  model/entity/         JPA mappings: BooksEntity, MembersEntity, LoansEntity, StockAdjustmentsEntity
  model/enums/          LoanStatus, StockAdjustmentType
  model/projection/     BookLockView, LoanLockView: values read by the row locks
  model/request/        *CreateRequestV1 / *UpdateRequestV1 / StockAdjustmentRequestV1 records + validation
  model/response/       *ResponseV1 records, PageResponse, ErrorResponse (RFC 9457 body)
  exceptions/           ApiException + one subclass per business error, ErrorCode
  handler/              GlobalExceptionHandler, InfrastructureFailureClassifier
  filter/               SecurityHeadersFilter
  config/               clock, locale, OpenAPI, commit-aware transaction manager
src/main/resources
  application.yaml
  messages.properties (Azerbaijani, default), messages_en.properties
  db/changelog/db.changelog-master.yaml + changes/V1__…V5__ (Liquibase, schema authority)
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
4. **Administration** (self-contained): edit, stock adjustments and their history, archive/deactivate (returns still
   work), search, and deleting only records without history.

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

- No authentication: this is a local application, and the administration endpoints are open to every caller. Add
  authentication before exposing it beyond `127.0.0.1`. Stock adjustments record a reason but not who made them.
- Base images use version tags, not digests.
