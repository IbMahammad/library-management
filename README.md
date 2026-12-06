# Library Management API

REST API for a lending library: books and their authors, members, borrowing and returning with stock and per-member
limits that hold under concurrency, the librarian's catalogue administration, and JWT login with two roles.

**Stack:** Java 21 · Spring Boot 4.1.2 (Spring 7, Spring Security 7, Hibernate 7, Jackson 3) · PostgreSQL 18 ·
Liquibase · springdoc-openapi · Lombok · Gradle wrapper · Docker Compose.

## Run with Docker

```powershell
Copy-Item .env.example .env
# Put a real secret into .env (the placeholder is rejected), e.g. with PowerShell 7:
#   [Convert]::ToBase64String([System.Security.Cryptography.RandomNumberGenerator]::GetBytes(48))
docker compose up --build -d      # start (first build downloads Gradle and dependencies, a few minutes)
docker compose logs -f app        # logs; wait for "Started Application", then Ctrl+C
docker compose stop               # stop, keep the data
docker compose down -v            # reset: remove containers AND the database volume
```

Compose runs the app with the **dev profile**, which loads the seed data. Both ports are published on `127.0.0.1`
only. If port 5432 is taken, change `DB_HOST_PORT` in `.env`. If port 8080 is taken, stop the other program or change
the app port mapping in `compose.yaml` (and `baseUrl` in the Postman environment).

- Swagger UI: <http://localhost:8080/swagger-ui.html>. Call `POST /api/auth/login`, copy `accessToken`, click
  **Authorize**, paste it.
- OpenAPI JSON: <http://localhost:8080/v3/api-docs>
- Health: <http://localhost:8080/actuator/health>

### Dev logins (seed data, `dev` profile only)

| Username | Password | Role | Acts for |
|---|---|---|---|
| `librarian` | `Librarian123!` | LIBRARIAN | – |
| `aysel` | `Member123!` | MEMBER | member 1, Aysel (no active loan) |
| `rashad` | `Member123!` | MEMBER | member 2, Rəşad (3 active loans, one overdue) |
| `elvin` | `Member123!` | MEMBER | member 4, Elvin |

Seed books: 1 "Əli və Nino" (2 of 3 on the shelf; two authors), 2 "Dəli Kür" (0 of 1), 3 "Ölüm hökmü" (4 of 5),
4 "Köhnə kataloq" (archived). Member 3, Leyla, is inactive. These passwords are local test values only.

## Security model

Log in with `POST /api/auth/login {username, password}` → `{accessToken, tokenType: "Bearer", expiresIn: 3600}`.
Send `Authorization: Bearer <accessToken>` with every other request. Tokens are HS256 JWTs signed with `JWT_SECRET`
(required, at least 32 bytes; the app does not start without it), valid for 1 hour, with claims `sub`, `role` and
`memberId`.

| Endpoint | LIBRARIAN | MEMBER |
|---|---|---|
| `POST /api/auth/login`, `/v3/api-docs/**`, `/swagger-ui/**`, `/actuator/health/**` | public | public |
| `GET /api/books`, `GET /api/books/{id}` | all books | only books that are not archived (an archived one is 404) |
| `POST/PUT/PATCH/DELETE /api/books/**`, archive, reactivate, stock adjustments (incl. `GET .../stock-adjustments`) | yes | 403 |
| `GET /api/authors`, `GET /api/authors/{id}` | yes | yes |
| `POST/PUT/DELETE /api/authors/**` | yes | 403 |
| `GET /api/members/me` | 403 | own member record |
| every other `/api/members/**` | yes | 403 |
| `POST /api/loans` | for any member | only with their own `memberId` (another → 403) |
| `POST /api/loans/{id}/return`, `GET /api/loans/{id}` | any loan | only their own loans (another member's loan → 404 `LOAN_NOT_FOUND`, the same answer as for an id that does not exist) |
| `GET /api/loans` (`memberId`, `status`, `overdue` filters) | all loans | only their own (`memberId` of someone else → 403) |

- No or invalid/expired token → **401** `UNAUTHORIZED`; wrong role or acting for another member (borrow, list) →
  **403** `FORBIDDEN`. A member must never learn that another member's data exists, so reading or returning another
  member's loan is **404** `LOAN_NOT_FOUND` (like an archived book, which is 404 for a member).
- Login: wrong username and wrong password give the same 401 and cost one BCrypt check each (a dummy hash is used for
  unknown users). A password longer than 72 bytes (BCrypt's limit) is also a plain 401. After **5 failed logins for
  one IP + username within 15 minutes** → **429** `TOO_MANY_ATTEMPTS` (in memory, per instance). An attempt is
  counted before the password check, so many parallel requests cannot get past the limit. Failed logins are
  logged with the client IP only. Login does not hold a database connection during the BCrypt check. Passwords are
  stored as BCrypt (strength 12).
- CSRF protection is off because the API uses bearer tokens, not cookies.
- Accounts live in `app_user`; there is no API to create them (seed data or SQL).

## Business rules

| Rule | Behaviour |
|---|---|
| Stock | Borrowing a book with `availableCopies = 0` → **409** `BOOK_UNAVAILABLE` "Kitab hal-hazırda mövcud deyil". No loan is created, stock is unchanged. |
| Member limit | At most **3 ACTIVE** loans per member (`library.max-active-loans`; RETURNED loans don't count) → **409** `LOAN_LIMIT_REACHED` "Maksimum götürmə limitinə çatmısınız". If both rules fail, the stock error is reported. |
| Same book twice | A member holds at most one copy of the same book at a time: a second borrow of a book the member has not returned yet → **409** `BOOK_ALREADY_BORROWED`. |
| Overdue loans | A member who keeps an overdue book cannot borrow a new one until it is returned → **409** `MEMBER_HAS_OVERDUE_LOANS`. |
| Check order | Inactive member → archived book → stock → member limit → overdue loans → same book twice; the first rule that fails is reported. |
| Atomic borrow | One ACTIVE loan + stock −1 in one database transaction; any failure leaves both unchanged. |
| Atomic return | Only an ACTIVE loan: status RETURNED, `returnDate` = today, stock +1 in one transaction. A repeated or simultaneous second return → **409** `LOAN_ALREADY_RETURNED`; the first `returnDate` is kept. |
| Archived book / inactive member | Cannot start a new loan → **409** `BOOK_ARCHIVED` / `MEMBER_INACTIVE`. For a MEMBER an archived book does not exist: reading or borrowing it is **404** `BOOK_NOT_FOUND`. Existing loans can always be returned. |
| Due date | `dueDate` = `borrowDate` + 14 days (`library.loan-period-days`). `overdue` is true for an ACTIVE loan when today is after `dueDate`. `GET /api/loans?overdue=true` lists them. |

The server owns `id`, `availableCopies`, `totalCopies` (after creation), `archived`, `active`, `status`, `borrowDate`,
`dueDate`, `returnDate`, `overdue`, `createdAt`; sending any of them is a **400**. Wrong JSON types (`1.9` or `"5"`
for a number) are a 400 too. **Business time zone: `Asia/Baku`** (`LIBRARY_BUSINESS_ZONE`); dates come from an
injected `java.time.Clock`.

How concurrency is made safe (row locks in a fixed order) is explained in
[docs/design/transactions.md](docs/design/transactions.md).

## Administration (librarian)

| Task | Endpoint | Rules |
|---|---|---|
| Fix a book's title, authors, ISBN | `PUT /api/books/{id}` `{title, authorIds, isbn}` | Replaces all three; an omitted or `null` `isbn` removes it. `authorIds`: 1–10 ids of existing authors (duplicates ignored, unknown id → 404 `AUTHOR_NOT_FOUND`). ISBN stays unique (409 `BOOK_ISBN_ALREADY_EXISTS`). |
| Change only some of them | `PATCH /api/books/{id}` `{title?, authorIds?, isbn?}` | Only the fields sent change; a missing or `null` field stays as it is, so PATCH never removes the ISBN (use PUT). A field that is sent follows the PUT rules and gives the same errors. `{}` → 200, nothing changed. Archived books behave as with PUT. |
| Manage authors | `POST /api/authors {fullName}`, `GET /api/authors?q=`, `GET/PUT/DELETE /api/authors/{id}` | The name is stored as entered (stripped) and is unique case-insensitively (409 `AUTHOR_ALREADY_EXISTS`). Delete only an author without books (409 `AUTHOR_HAS_BOOKS`). |
| Fix a member's name, e-mail | `PUT /api/members/{id}` | E-mail is stored lower-case and stays unique (409 `MEMBER_EMAIL_ALREADY_EXISTS`). |
| Change only the name or the e-mail | `PATCH /api/members/{id}` `{fullName?, email?}` | Only the fields sent change; a missing or `null` field stays as it is. Same rules and errors as PUT; `active` cannot be sent. |
| Add / withdraw copies | `POST /api/books/{id}/stock-adjustments` `{type: ADD\|WITHDRAW, copies, reason}` | `ADD`: total ≤ 10000, else 409 `TOTAL_COPIES_LIMIT_EXCEEDED`. `WITHDRAW` takes only copies on the shelf, else 409 `NOT_ENOUGH_AVAILABLE_COPIES`. |
| Stock history | `GET /api/books/{id}/stock-adjustments` | Oldest first, with the stock after each change. |
| Archive / reactivate a book | `POST /api/books/{id}/archive`, `/reactivate` | Allowed with active loans; repeating it changes nothing. |
| Deactivate / reactivate a member | `POST /api/members/{id}/deactivate`, `/reactivate` | Allowed with active loans. |
| Delete a record created by mistake | `DELETE /api/books/{id}`, `/members/{id}` | Only without history; otherwise 409 `BOOK_HAS_HISTORY` / `MEMBER_HAS_HISTORY`. Deleting a member also deletes its login. Two deletes of the same record at once (double click): one 204, the other 404. |
| Search | `GET /api/books?q=&archived=`, `GET /api/members?q=&active=`, `GET /api/authors?q=` | `q` (≤ 100 chars) is a case-insensitive "contains" match on title, ISBN (as stored, with hyphens) or any author's name / name or e-mail / author name. `%` and `_` in `q` act as wildcards. |

**Paging** (every list): `?page=0&size=20` by default; `size` above 100 becomes 100, invalid values fall back to the
defaults, and a page above 100 000 is empty. Results are always ordered by `id` ascending; a `sort` parameter is
ignored. A list response is `{content, page, size, totalElements, totalPages}`.

## Errors

Every error is `application/json` with the same shape:

```json
{
  "status": 409,
  "code": "BOOK_UNAVAILABLE",
  "message": "Kitab hal-hazırda mövcud deyil",
  "path": "/api/loans",
  "timestamp": "2026-11-30T08:30:00.123Z",
  "errors": [{"field": "totalCopies", "message": "Ən azı 1 olmalıdır"}]
}
```

`errors` appears only when single fields or parameters can be named (400). `code` is stable (see `ErrorCode`);
`message` is Azerbaijani by default, send `Accept-Language: en` for English or `Accept-Language: ru` for Russian. 400 = invalid input, 401/403 = see above,
404 = unknown resource, 409 = the business conflicts above, 429 = too many failed logins, 503 = deadlock (retry,
`Retry-After: 1`) or database unavailable, 500 = anything else. Bodies never contain SQL, stack traces or credentials.

## Data model

```
book 1 ──< book_author >── 1 author        member 1 ──< loan >── 1 book        member 1 ── 0..1 app_user
                                            book 1 ──< book_stock_adjustment
```

| Table | Key columns and constraints |
|---|---|
| `book` | `id`, `title`, `isbn` (unique when present), `total_copies`, `available_copies` (0 ≤ available ≤ total), `archived`, `created_at` |
| `author` | `id`, `full_name` (not blank; unique index `uq_author_full_name` on `lower(full_name)`), `created_at` |
| `book_author` | primary key `(book_id, author_id)`; `book_id` → `book` **ON DELETE CASCADE**; `author_id` → `author` **ON DELETE RESTRICT**; index on `author_id` |
| `member` | `id`, `full_name`, `email` (unique, stored lower-case), `active`, `created_at` |
| `loan` | `book_id`, `member_id` (both **RESTRICT**: history blocks deletion), `status`, `borrow_date`, `due_date`, `return_date` |
| `book_stock_adjustment` | append-only stock history of a book (`book_id` RESTRICT) |
| `app_user` | login accounts (`LIBRARIAN`, or `MEMBER` linked to one member; deleted with the member) |

A book has 1–10 authors (checked by the application). The book JSON carries `authors: [{id, fullName}]`, ordered by
id. Lazy author collections are loaded in batches (`hibernate.default_batch_fetch_size: 50`), so a page of books costs
one extra query, not one per book.

## Project layout

```
src/main/java/az/library/management
  Application.java   entry point
  controller/        HTTP endpoints: Auth/Book/Author/Member/LoanController
  service/           business rules and transactions: AuthService, BookService, AuthorService, MemberService,
                     LoanService, StockAdjustmentService
  repository/        Spring Data JPA repositories (findByIdForUpdate = row lock, JPQL search)
  mapper/            entity → response: Book/Author/Member/Loan/StockAdjustmentMapper
  security/          SecurityConfig (URL rules, JWT), CurrentUser + CurrentUserArgumentResolver,
                     LoginAttemptLimiter, SecurityProblemHandler, SecurityProperties
  model/entity/      BookEntity, AuthorEntity, MemberEntity, LoanEntity, StockAdjustmentEntity, AppUserEntity
  model/enums/       LoanStatus, StockAdjustmentType, UserRole
  model/request/     *Request records + validation
  model/response/    *Response records, PageResponse, ErrorResponse
  exceptions/        ApiException(ErrorCode), ErrorCode
  handler/           GlobalExceptionHandler
  config/            clock, locale, OpenAPI, WebConfig, LibraryProperties
src/main/resources
  application.yaml, application-dev.yaml (seed data on)
  messages.properties (Azerbaijani, default), messages_en.properties, messages_ru.properties
  db/changelog/      db.changelog-master.yaml + changes/001-book … 006-indexes, 007-author, 008-performance-indexes,
                     100-seed-data (context dev)
src/test             unit + web-slice tests (no database)
postman/             collection + dev environment
```

Where to start reading: `LoanController` → `LoanService.borrow` / `returnLoan` → `BookEntity` (stock methods) →
`SecurityConfig` → `GlobalExceptionHandler`.

## Configuration

| Variable | Default | Meaning |
|---|---|---|
| `JWT_SECRET` | none (required) | HMAC key for tokens, ≥ 32 bytes |
| `LIBRARY_BUSINESS_ZONE` | `Asia/Baku` | time zone of business dates |
| `SPRING_DATASOURCE_URL/USERNAME/PASSWORD` | local `library` database | database connection |
| `SPRING_PROFILES_ACTIVE` | none (`dev` in compose) | `dev` loads the seed data |

`application.yaml` also holds `library.max-active-loans` (3), `library.loan-period-days` (14),
`library.security.jwt-ttl` (1h), the login limit (5 per 15 min) and the paging limits (20 / 100).

## Tests (PowerShell)

```powershell
.\gradlew.bat test              # unit + web-slice tests, no database
.\gradlew.bat build             # compile, test and build the jar
```

CI (`.github/workflows/ci.yml`) runs `./gradlew build` on JDK 21.

## Postman

See [postman/README.md](postman/README.md). Start the API with Docker Compose first (seed data is loaded by the
dev profile).

## Caveats

- Development setup: the compose stack runs the dev profile with seeded test logins. For any other environment, run
  without the dev profile, create real accounts and use HTTPS.
- No token revocation: a token stays valid until it expires. The login rate limit is in memory per instance.
- Stock adjustments record a reason but not who made them.
- Lock waits have no timeout: a request waits as long as another transaction holds the row it needs.
- Text fields are not filtered for control characters; a NUL character in a text field is rejected by PostgreSQL
  and answered with 500.
- Case-insensitive search and author-name uniqueness use PostgreSQL's `lower()`, so they follow the database locale.
  Compose uses the builtin `C.UTF-8` locale, which lower-cases Azerbaijani letters such
  as "İ" and "Ə".
