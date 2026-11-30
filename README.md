# Library Management API

REST API for a lending library: books and their authors, members, borrowing and returning, with strict stock and
per-member limits that
hold under concurrency (also across several application instances), the librarian's catalogue administration, and
JWT login with two roles.

**Stack:** Java 21 · Spring Boot 4.1.2 (Spring 7, Spring Security 7, Hibernate 7, Jackson 3) · PostgreSQL 18 ·
Liquibase · springdoc-openapi · Lombok · Gradle wrapper · Docker Compose.

## Quick start (Docker)

```powershell
Copy-Item .env.example .env
# Put a real secret into .env (the placeholder is rejected), e.g. with PowerShell 7:
#   [Convert]::ToBase64String([System.Security.Cryptography.RandomNumberGenerator]::GetBytes(48))
docker compose up --build -d
docker compose logs -f app        # wait for "Started Application", then Ctrl+C
```

Compose runs the app with the **dev profile**, which loads the seed data. If you ran an earlier version of this
project, the migration history was rewritten: run `docker compose down -v` once first (it deletes the local data).

- Swagger UI: <http://localhost:8080/swagger-ui.html>. Call `POST /api/auth/login`, copy `accessToken`, click
  **Authorize**, paste it.
- OpenAPI JSON: <http://localhost:8080/v3/api-docs>
- Health: <http://localhost:8080/actuator/health>

Full Docker guide and troubleshooting: [docs/docker.md](docs/docker.md).

### Dev logins (seed data, `dev` profile only)

| Username | Password | Role | Acts for |
|---|---|---|---|
| `librarian` | `Librarian123!` | LIBRARIAN | – |
| `aysel` | `Member123!` | MEMBER | member 1, Aysel (no active loan) |
| `rashad` | `Member123!` | MEMBER | member 2, Rəşad (3 active loans, one overdue) |
| `elvin` | `Member123!` | MEMBER | member 4, Elvin |

Seed books: 1 "Əli və Nino" (2 of 3 on the shelf; two authors: Qurban Səid and Yusif Vəzir Çəmənzəminli),
2 "Dəli Kür" (0 of 1), 3 "Ölüm hökmü" (4 of 5), 4 "Köhnə kataloq" (archived); 5 authors in total. Member 3, Leyla, is
inactive. These passwords are test values for local development
only; the seed never runs without the dev profile.

## Security model

Log in with `POST /api/auth/login {username, password}` → `{accessToken, tokenType: "Bearer", expiresIn: 3600}`.
Send `Authorization: Bearer <accessToken>` with every other request. Tokens are HS256 JWTs signed with `JWT_SECRET`
(required, at least 32 bytes; the app does not start without it), valid for 1 hour, with claims `sub`, `role` and
`memberId`.

| Endpoint | LIBRARIAN | MEMBER |
|---|---|---|
| `POST /api/auth/login`, `/v3/api-docs/**`, `/swagger-ui/**`, `/actuator/health/**` | public | public |
| `GET /api/books`, `GET /api/books/{id}` | all books | only books that are not archived (an archived one is 404) |
| `POST/PUT/DELETE /api/books/**`, archive, reactivate, stock adjustments (incl. `GET .../stock-adjustments`) | yes | 403 |
| `GET /api/authors`, `GET /api/authors/{id}` | yes | yes |
| `POST/PUT/DELETE /api/authors/**` | yes | 403 |
| `GET /api/members/me` | 403 | own member record |
| every other `/api/members/**` (create, edit, list, deactivate, reactivate, delete) | yes | 403 |
| `POST /api/loans` | for any member | only with their own `memberId` (another → 403) |
| `POST /api/loans/{id}/return`, `GET /api/loans/{id}` | any loan | only their own loans (403) |
| `GET /api/loans` (`memberId`, `status`, `overdue` filters) | all loans | only their own (`memberId` of someone else → 403) |
| anything else | authenticated | authenticated |

- No or invalid/expired token → **401** `UNAUTHORIZED`; wrong role or someone else's data → **403** `FORBIDDEN`.
  Same RFC 9457 body as every other error, in Azerbaijani or English.
- Login: wrong username and wrong password give the same 401 and cost one BCrypt check each (a dummy hash is used for
  unknown users). After **5 failed logins for one IP + username within 15 minutes** → **429** `TOO_MANY_ATTEMPTS`
  (in memory, per instance). Passwords are stored as BCrypt (strength 12); passwords and tokens are never logged.
- CSRF protection is off because the API uses bearer tokens, not cookies (this also closes the old cross-site
  form-post hole). CORS is denied unless `CORS_ALLOWED_ORIGINS` lists origins.
- Accounts live in `app_user`; there is no API to create them (seed data or SQL). A MEMBER account is linked to one
  member.

## Business rules

| Rule | Behaviour |
|---|---|
| Stock | Borrowing a book with `availableCopies = 0` → **409** `BOOK_UNAVAILABLE` "Kitab hal-hazırda mövcud deyil". No loan is created, stock is unchanged. |
| Member limit | At most **3 ACTIVE** loans per member (`library.max-active-loans`; RETURNED loans don't count) → **409** `LOAN_LIMIT_REACHED` "Maksimum götürmə limitinə çatmısınız". If both rules fail, the stock error is reported. |
| Atomic borrow | One ACTIVE loan + stock −1 in one database transaction; any failure leaves both unchanged. |
| Atomic return | Only an ACTIVE loan: status RETURNED, `returnDate` = today, stock +1 in one transaction. A repeated or simultaneous second return → **409** `LOAN_ALREADY_RETURNED`; the first `returnDate` is kept. |
| Archived book / inactive member | Cannot start a new loan → **409** `BOOK_ARCHIVED` / `MEMBER_INACTIVE`. Existing loans can always be returned. |
| Due date | `dueDate` = `borrowDate` + 14 days (`library.loan-period-days`). `overdue` is true for an ACTIVE loan when today is after `dueDate`. `GET /api/loans?overdue=true` lists them. |

The server owns `id`, `availableCopies`, `totalCopies` (after creation), `archived`, `active`, `status`, `borrowDate`,
`dueDate`, `returnDate`, `overdue`, `createdAt`. Sending any of them is a **400**. **Business time zone: `Asia/Baku`**
(UTC+4, no DST, `LIBRARY_BUSINESS_ZONE`). Dates come from an injected `java.time.Clock`.

Errors are RFC 9457 `application/problem+json` with a stable `code`. Messages are Azerbaijani by default; send
`Accept-Language: en` for English. 400 = malformed input, 401/403 = see above, 404 = unknown resource, 409 = the
business conflicts above (plus duplicate ISBN / e-mail / author name, deleting a record with history and deleting an
author who still has books), 429 = too many failed
logins, 503 = lock timeout or database unavailable, 500 = anything else (including a failed commit, whose outcome may
be unknown). Bodies never contain SQL, stack traces or credentials.

How concurrency is made safe (row locks in a fixed order, a count taken after the member lock, guarded relative
updates) is explained in [docs/design/transactions.md](docs/design/transactions.md).

## Administration (librarian)

| Task | Endpoint | Rules |
|---|---|---|
| Fix a book's title, authors, ISBN | `PUT /api/books/{id}` `{title, authorIds, isbn}` | Replaces all three; an omitted or `null` `isbn` removes it. `authorIds`: 1–10 ids of existing authors (duplicates ignored, unknown id → 404 `AUTHOR_NOT_FOUND`). ISBN stays unique (409 `BOOK_ISBN_ALREADY_EXISTS`). Stock and `archived` cannot be sent (400). |
| Manage authors | `POST /api/authors {fullName}`, `GET /api/authors?q=`, `GET/PUT/DELETE /api/authors/{id}` | The name is stored as entered (stripped) and is unique case-insensitively (409 `AUTHOR_ALREADY_EXISTS`). A rename shows on every book of the author. Delete only an author without books (409 `AUTHOR_HAS_BOOKS`). |
| Fix a member's name, e-mail | `PUT /api/members/{id}` | E-mail stays unique, case-insensitive (409 `MEMBER_EMAIL_ALREADY_EXISTS`). |
| Add / withdraw copies | `POST /api/books/{id}/stock-adjustments` `{type: ADD\|WITHDRAW, copies, reason}` | `ADD`: total ≤ 10000, else 409 `TOTAL_COPIES_LIMIT_EXCEEDED`. `WITHDRAW` takes only copies on the shelf, else 409 `NOT_ENOUGH_AVAILABLE_COPIES`. |
| Stock history | `GET /api/books/{id}/stock-adjustments` | Oldest first, with the stock after each change. |
| Archive / reactivate a book | `POST /api/books/{id}/archive`, `/reactivate` | Allowed with active loans; repeating it changes nothing. |
| Deactivate / reactivate a member | `POST /api/members/{id}/deactivate`, `/reactivate` | Allowed with active loans; the e-mail stays reserved. |
| Delete a record created by mistake | `DELETE /api/books/{id}`, `/members/{id}` | Only without history; otherwise 409 `BOOK_HAS_HISTORY` / `MEMBER_HAS_HISTORY`. Deleting a member also deletes its login. |
| Search | `GET /api/books?q=&archived=`, `GET /api/members?q=&active=`, `GET /api/authors?q=` | `q` (≤ 100 chars) matches title, any author's name or ISBN (hyphens ignored) / name or e-mail / author name, case-insensitively; served by trigram (`pg_trgm`) indexes. |

Not covered: a copy **lost while borrowed**: return the loan, then `WITHDRAW` one copy with reason "lost by member".
Two simultaneous edits that swap the ISBNs (or e-mails) of two records can deadlock; one gets 503
`CONCURRENCY_TIMEOUT` and can be retried.

## Data model

```
book 1 ──< book_author >── 1 author        member 1 ──< loan >── 1 book        member 1 ── 0..1 app_user
                                            book 1 ──< book_stock_adjustment
```

| Table | Key columns and constraints |
|---|---|
| `book` | `id`, `title`, `isbn` (unique when present), `total_copies`, `available_copies` (0 ≤ available ≤ total), `archived`, `created_at` |
| `author` | `id`, `full_name` (not blank; unique index `uq_author_full_name` on `lower(full_name)`), `created_at` |
| `book_author` | primary key `(book_id, author_id)`; `book_id` → `book` **ON DELETE CASCADE** (deleting a book removes its links); `author_id` → `author` **ON DELETE RESTRICT** (an author with books cannot be deleted); index on `author_id` |
| `member` | `id`, `full_name`, `email` (unique, stored lower-case), `active`, `created_at` |
| `loan` | `book_id`, `member_id` (both RESTRICT), `status`, `borrow_date`, `due_date`, `return_date` |
| `book_stock_adjustment` | append-only stock history of a book |
| `app_user` | login accounts (`LIBRARIAN`, or `MEMBER` linked to one member) |

A book has 1–10 authors (checked by the application: the database cannot require "at least one row" in the join
table). The book JSON carries `authors: [{id, fullName}]`, ordered by id. Lazy author collections are loaded in batches
(`hibernate.default_batch_fetch_size: 50`), so a page of books costs one extra query, not one per book.

## Project layout

```
src/main/java/az/library/management
  Application.java   entry point
  controller/        HTTP endpoints: Auth/Book/Author/Member/LoanController, Paging
  service/           business rules and transactions: AuthService, BookService, AuthorService, MemberService,
                     LoanService, StockAdjustmentService (+ RowCounts, LikePatterns helpers)
  repository/        Spring Data JPA + the native locking / guarded-update SQL
  security/          SecurityConfig (URL rules, JWT), CurrentUser, LoginAttemptLimiter, SecurityProblemHandler,
                     SecurityProperties
  model/entity/      BookEntity, AuthorEntity, MemberEntity, LoanEntity, StockAdjustmentEntity, AppUserEntity
  model/enums/       LoanStatus, StockAdjustmentType, UserRole
  model/projection/  BookLockView, LoanLockView: values read by the row locks
  model/request/     *Request records + validation
  model/response/    *Response records, PageResponse, ErrorResponse (RFC 9457 body)
  exceptions/        ApiException(ErrorCode), ErrorCode, CommitFailedException
  handler/           GlobalExceptionHandler
  config/            clock, locale, OpenAPI, commit-aware transaction manager, LibraryProperties
src/main/resources
  application.yaml, application-dev.yaml (seed data on)
  messages.properties (Azerbaijani, default), messages_en.properties
  db/changelog/      db.changelog-master.yaml + changes/001-book … 006-indexes, 007-author, 100-seed-data (context dev)
src/test             unit + web-slice tests (no database)
src/integrationTest  tests against a real PostgreSQL 18 (embedded process, no Docker)
postman/             collection + dev environment
```

Where to start reading: `LoanController` → `LoanService` (`borrow`, `returnLoan`: every rule is a numbered step),
then `LoanRepository` / `BookRepository` / `MemberRepository`, then `SecurityConfig`, then `GlobalExceptionHandler`.

## Configuration

| Variable | Default | Meaning |
|---|---|---|
| `JWT_SECRET` | none (required) | HMAC key for tokens, ≥ 32 bytes |
| `CORS_ALLOWED_ORIGINS` | empty | comma-separated browser origins |
| `LIBRARY_BUSINESS_ZONE` | `Asia/Baku` | time zone of business dates |
| `SPRING_DATASOURCE_URL/USERNAME/PASSWORD` | local `library` database | database connection |
| `SPRING_PROFILES_ACTIVE` | none (`dev` in compose) | `dev` loads the seed data |

`application.yaml` also holds `library.max-active-loans` (3), `library.loan-period-days` (14),
`library.security.jwt-ttl` (1h), the login limit (5 per 15 min), `lock_timeout` 2 s and `statement_timeout` 15 s.

## Tests (PowerShell)

```powershell
.\gradlew.bat test              # unit + web-slice tests, no database
.\gradlew.bat integrationTest   # against an embedded PostgreSQL 18 process, no Docker
.\gradlew.bat build             # both
```

CI (`.github/workflows/ci.yml`) runs `./gradlew build` on JDK 21.

## Postman

See [postman/README.md](postman/README.md). Without Docker you can serve the API with seed data on port 8080:

```powershell
.\gradlew.bat runLocalEmbeddedApp                     # terminal 1, wait for "LocalEmbeddedApp READY on port 8080"
npx.cmd --yes newman run postman\library-management.postman_collection.json `
  -e postman\library-management.postman_environment.json   # terminal 2 (Node.js required)
New-Item build\local-embedded-app.stop                # clean stop (closes the app and PostgreSQL)
```

## Shut down

```powershell
docker compose stop      # stop, keep containers and data
docker compose down      # remove containers and network, KEEP the data volume
docker compose down -v   # also DELETE the data volume (needed once after this refactor)
```

## Caveats

- Development setup: the compose stack runs the dev profile with seeded test logins and is published on `127.0.0.1`
  only. For any other environment, run without the dev profile, create real accounts and use HTTPS.
- No token revocation: a token stays valid until it expires. The login rate limit is in memory per instance.
- Stock adjustments record a reason but not who made them.
- Case-insensitive search and author-name uniqueness use PostgreSQL's `lower()`, so they follow the database locale.
  A UTF-8 locale (the `postgres` image default) lower-cases Azerbaijani letters such as "İ" and "Ə"; the embedded test
  database is created with the builtin `C.UTF-8` locale for the same reason. The search text itself is lower-cased in
  Java (`LikePatterns`), so a query typed with a capital "İ" may not match; type "i".
- Base images use version tags, not digests.
