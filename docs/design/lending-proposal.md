# Lending design proposal (lead engineer draft, input for review)

Stack: Java 21, Spring Boot 4.1.2 (Spring 7, Hibernate 7.4, Jackson 3), PostgreSQL 18, Liquibase 5, HikariCP.
Isolation: PostgreSQL default READ COMMITTED. Every borrow/return runs in ONE `@Transactional` service method.
Business time zone: `Asia/Baku` (configurable `library.business-zone`), dates derived from an injected `java.time.Clock`.

## Schema (Liquibase is the authority; Hibernate `ddl-auto=validate`)

```
book(
  id               bigint generated always as identity primary key,
  title            varchar(255) not null,
  author           varchar(255) not null,
  isbn             varchar(17)  null unique,
  total_copies     integer not null,
  available_copies integer not null,
  created_at       timestamptz not null default now(),
  check (total_copies >= 0),
  check (available_copies >= 0 and available_copies <= total_copies)
)

member(
  id         bigint generated always as identity primary key,
  full_name  varchar(255) not null,
  email      varchar(254) not null,           -- unique on lower(email)
  created_at timestamptz not null default now()
)

loan(
  id          bigint generated always as identity primary key,
  book_id     bigint not null references book(id)   on delete restrict,
  member_id   bigint not null references member(id) on delete restrict,
  status      varchar(16) not null check (status in ('ACTIVE','RETURNED')),
  borrow_date date not null,
  return_date date null,
  created_at  timestamptz not null default now(),
  check ((status = 'ACTIVE' and return_date is null)
      or (status = 'RETURNED' and return_date is not null and return_date >= borrow_date))
)
index loan(member_id) where status = 'ACTIVE'   -- active-loan count per member
index loan(book_id)                              -- FK + per-book history
```

No DELETE endpoints. FK `ON DELETE RESTRICT` keeps loan history; JPA has no cascades from Book/Member to Loan
(Loan owns two `@ManyToOne(fetch = LAZY, optional = false)`; no inverse collections).

## Borrow `POST /api/v1/loans {bookId, memberId}` — single transaction

1. `SELECT id FROM member WHERE id = :memberId FOR NO KEY UPDATE` -> none: 404 MEMBER_NOT_FOUND.
   (Member row lock serialises every borrow of this member across all app instances.)
2. `SELECT id, available_copies, total_copies FROM book WHERE id = :bookId FOR NO KEY UPDATE` -> none: 404 BOOK_NOT_FOUND.
   After any lock wait, READ COMMITTED returns the latest committed row version (re-check).
3. `available_copies = 0` -> 409 BOOK_UNAVAILABLE "Kitab hal-hazırda mövcud deyil" (stock first).
4. `SELECT count(*) FROM loan WHERE member_id = :memberId AND status = 'ACTIVE'` — new statement => new snapshot taken
   AFTER the member lock is held, so it sees every committed borrow/return by earlier lock holders.
   `>= 3` -> 409 LOAN_LIMIT_REACHED "Maksimum götürmə limitinə çatmısınız".
5. `UPDATE book SET available_copies = available_copies - 1 WHERE id = :bookId AND available_copies > 0`
   -> update count must be exactly 1, otherwise throw (invariant breach -> rollback -> 500).
6. `INSERT INTO loan (book_id, member_id, status, borrow_date) VALUES (..., 'ACTIVE', today(clock))`, flushed inside the method.
7. Commit.

Lock order for borrow: member -> book. Loan insert takes FK `FOR KEY SHARE` on member/book (compatible with NO KEY UPDATE).

## Return `POST /api/v1/loans/{loanId}/return` — single transaction

1. `SELECT id, book_id, member_id, status FROM loan WHERE id = :loanId FOR NO KEY UPDATE` -> none: 404 LOAN_NOT_FOUND.
   After a lock wait the latest committed version is returned (re-check).
2. `status = 'RETURNED'` -> 409 LOAN_ALREADY_RETURNED (original return_date untouched).
3. `UPDATE loan SET status = 'RETURNED', return_date = today(clock) WHERE id = :loanId AND status = 'ACTIVE'` -> count must be 1.
4. `UPDATE book SET available_copies = available_copies + 1 WHERE id = :bookId AND available_copies < total_copies` -> count must be 1.
5. Commit.

Lock order for return: loan -> book. Return does not lock the member (it can only lower the ACTIVE count).

## Error mapping
Business exceptions -> 404/409 with stable codes. Any `DataAccessException`/transaction/commit failure -> 5xx generic
body (never 409). Lock timeout / deadlock (`PessimisticLockingFailureException`) -> 503 retryable, not a lending conflict.
`lock_timeout` set on connections so waits are bounded.
