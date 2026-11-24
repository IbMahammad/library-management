# Lending transaction design

Scope: `POST /api/v1/loans` (borrow), `POST /api/v1/loans/{id}/return` (return) and the administrative operations that
touch the same rows (section 7). This document explains **why** the code in `LoanService`, `BookService`,
`MemberService`, `StockAdjustmentService` and the repositories is safe when many requests run at the same time, also on
several application instances.

Notation: `M` = member row, `L` = loan row, `B` = book row, NKU = `SELECT ... FOR NO KEY UPDATE`.
`today` = `LocalDate.ofInstant(clock.instant(), businessZone)` (injected `java.time.Clock`, zone `Asia/Baku` by default,
`LIBRARY_BUSINESS_ZONE`). SQL never uses `CURRENT_DATE`/`now()` for business dates.

## 0. Ground rules

| # | Rule | Why |
|---|------|-----|
| R1 | Each service method is one `@Transactional(isolation = READ_COMMITTED)` public method, called from a non-transactional controller. No self-invocation, no `REQUIRES_NEW`. `spring.jpa.open-in-view=false`. | Without the transaction each statement would autocommit: the row lock would be released at once and a stock decrement could commit without its loan. |
| R2 | Locking reads are native SQL, filter by **primary key only**, and return a projection (`BookLockView`, `LoanLockView`), never an entity. The lock and modifying repository methods are `Propagation.MANDATORY`. | A status/stock condition in a locking `SELECT` is re-evaluated after a lock wait and would silently drop the row (409 turns into 404). An entity loaded earlier could be stale. `MANDATORY` makes a call outside a transaction fail fast. |
| R3 | `available_copies`/`total_copies` change **only** through guarded relative `UPDATE`s whose row count is checked (`RowCounts.requireExactlyOne`). `Book.totalCopies`, `Book.availableCopies`, `Book.archived`, `Member.active`, `Loan.status` and `Loan.returnDate` are mapped `@Column(updatable = false)`. | Hibernate writes every mapped column of a dirty entity. A stale entity saved by "edit book title" would otherwise overwrite stock. |
| R4 | Only NKU is used on `member`/`book`; primary keys are never updated. | Keeps the `FOR KEY SHARE` locks taken by the loan `INSERT`'s foreign keys wait-free (section 3). |
| R5 | Business rejections happen before any write. | The rollback they cause only releases locks. |

## 1. Sequences

### Borrow `{bookId, memberId}`

| Step | Statement | Lock | Outcome |
|---|---|---|---|
| 0 | (Java) the caller may act for `memberId` (`CurrentUser.mayActFor`) | none | 403 `FORBIDDEN` for a MEMBER borrowing for someone else |
| 1 | `SELECT active FROM member WHERE id = :m FOR NO KEY UPDATE` | NKU on `M`; may wait | no row: 404 `MEMBER_NOT_FOUND`; inactive: 409 `MEMBER_INACTIVE` |
| 2 | `SELECT available_copies, total_copies, archived FROM book WHERE id = :b FOR NO KEY UPDATE` | NKU on `B`; may wait (holding `M`) | no row: 404 `BOOK_NOT_FOUND`; archived: 409 `BOOK_ARCHIVED` |
| 3 | (Java) `available_copies <= 0` | none | 409 `BOOK_UNAVAILABLE` (checked before the limit) |
| 4 | `SELECT count(*) FROM loan WHERE member_id = :m AND status = 'ACTIVE'` | none (plain read) | `>= library.max-active-loans` (3): 409 `LOAN_LIMIT_REACHED` |
| 5 | `UPDATE book SET available_copies = available_copies - 1 WHERE id = :b AND available_copies > 0` | holds `B` | row count must be 1, else 500 |
| 6 | `INSERT INTO loan (...)` via `saveAndFlush`, `borrow_date = today`, `due_date = today + 14` | FK checks take `KEY SHARE` on `M`/`B`, already held | flushed here, so an error surfaces inside the method |
| 7 | `COMMIT` | releases all | 201 only after the commit |

Validation order: 403, member 404, member inactive 409, book 404, archived 409, stock 409, limit 409.

**Why member before book:** a borrow queued behind the same member holds no book lock while it waits, so one member's
queue never blocks other borrows or returns of a popular book.

### Return `{loanId}`

| Step | Statement | Lock | Outcome |
|---|---|---|---|
| 1 | `SELECT book_id, member_id, status FROM loan WHERE id = :l FOR NO KEY UPDATE` | NKU on `L`; may wait | no row: 404 `LOAN_NOT_FOUND` |
| 2 | (Java) the caller may act for the loan's member | none | 403 `FORBIDDEN` |
| 3 | (Java) `status = 'RETURNED'` | none | 409 `LOAN_ALREADY_RETURNED`; the first `return_date` is kept |
| 4 | `UPDATE loan SET status = 'RETURNED', return_date = :today WHERE id = :l AND status = 'ACTIVE'` | holds `L` | row count must be 1 |
| 5 | `UPDATE book SET available_copies = available_copies + 1 WHERE id = :b AND available_copies < total_copies` | takes `B`; may wait (holding `L`) | row count must be 1 |
| 6 | fresh `findById` for the response, `COMMIT` | releases all | 200 |

The member is not locked: a return can only lower a member's ACTIVE count.

## 2. Why READ COMMITTED (declared explicitly)

The design relies on two READ COMMITTED behaviours: (a) a locking read or `UPDATE` that meets a newer committed
version **follows it and re-checks it** instead of failing, and (b) **every statement takes a new snapshot**.

Borrow step 4 depends on (b). It runs after step 1 returned, so its snapshot includes every borrow of this member that
committed while we waited for `M`; and no other borrow of this member can start until we commit. So the count is exact
and a 4th ACTIVE loan is impossible. The count must stay a separate statement after the lock: folded into the step 1
statement it would use the snapshot taken before the wait.

Under REPEATABLE READ the snapshot is taken at the first statement, before the lock wait: two borrows of a member with
2 loans could both count 2 and both insert, so the member would get 4 loans. That is why the isolation is pinned on
every method instead of relying on the default.

## 3. Lock order and deadlock freedom

**Rank:** member (1) < loan (2) < book (3). Borrow takes 1 then 3; return takes 2 then 3; every administrative
operation takes a single book or member row. No transaction holds two rows of the same rank.

Statements that can wait: borrow 1 (holds nothing), borrow 2 (holds `M`), return 1 (holds nothing), return 5 (holds
`L`), and the single lock of each administrative operation (holds nothing). Everything else does not wait:

- The count (borrow 4) is a plain read.
- Borrow 5 and return 4 update rows the transaction already holds.
- The loan `INSERT` creates an invisible new row; its only indexes are non-unique. Its foreign-key `KEY SHARE` locks
  fall on `M` and `B`, which the inserter already holds, and `KEY SHARE` conflicts only with `FOR UPDATE`, `DELETE`
  or a key-changing `UPDATE`, which R4 rules out on rows held by others.

Each transaction therefore waits only for a row of a strictly higher rank than anything it holds. A wait-for cycle
would need ranks to increase all the way around the cycle, which is impossible, so lending cannot deadlock.

**Known exception (administration):** two edits that swap unique values (book 1 ISBN `p→q` while book 2 `q→p`) wait
for each other in the unique index, so PostgreSQL reports a deadlock (`40P01`) and one gets 503 `CONCURRENCY_TIMEOUT`,
safe to retry.

## 4. Re-checks after a lock wait

| Waiting step | Re-checked | Why it is fresh |
|---|---|---|
| Borrow 1 (`M`) | member exists, `active` | the latest committed version is locked and returned |
| Borrow 2 (`B`) | book exists, stock, `archived` | same; while we hold `B` nothing else can change the stock (R3: every writer locks `B`) |
| Borrow 4 (no wait) | ACTIVE count | new snapshot taken after we own `M` (section 2) |
| Return 1 (`L`) | `status` | a simultaneous second return sees `RETURNED` and gets 409 without writing |
| Return 5 (`B`) | `available_copies < total_copies` | the `UPDATE` re-evaluates its `WHERE` on the latest version; 0 rows would be a broken invariant (500) |

**Conservative case (by design):** a borrow running while a return of the same member's loan has not committed yet
still counts that loan and may answer 409 `LOAN_LIMIT_REACHED` (the order "borrow, then return"). Counts can only be
over-estimated, never under-estimated.

## 5. Several application instances

All coordination is in PostgreSQL row locks and constraints. There is no JVM lock or cache of stock or counts, so the
reasoning above holds for any number of instances. Requirements: reads for lending go to the primary, every instance
uses the same `lock_timeout`, clocks are NTP-synced. The only per-instance state is the login rate limiter (in
memory), which is not part of lending.

## 6. Timeouts, failures and HTTP mapping

Set on every pooled connection by Hikari (`connection-init-sql`), separately from the URL:

- `lock_timeout = 2s` (`library.db.lock-timeout`): a lock wait longer than that means a stuck transaction, not a
  queue. It applies per wait (a borrow may wait twice).
- `statement_timeout = 15s`, deliberately greater, so lock waits surface as `55P03`.
- Liquibase has its own DataSource without these timeouts, so a long migration is not killed at startup.

**A second write fails** (borrow 6 after 5, return 5 after 4): the exception leaves the method and the transaction
rolls back, undoing the first write.

**The COMMIT fails** (connection lost, server crash): the outcome is unknown. `TransactionConfig` wraps every commit
failure in `CommitFailedException`, and the handler answers 500, never a retryable 503, whatever the SQLState says.
Because the controller only gets the result after the commit, 201/200 is never sent for an uncommitted change.

`GlobalExceptionHandler` maps by the SQLState found anywhere in the cause chain:

| Source | HTTP |
|---|---|
| `ApiException` thrown by a service (404/409 business rules, 403 ownership) | its `ErrorCode` |
| `23505` on `uq_book_isbn` / `uq_member_email` | 409 `BOOK_ISBN_ALREADY_EXISTS` / `MEMBER_EMAIL_ALREADY_EXISTS` (also covers two requests racing for the same value) |
| `23503` on `fk_loan_book`, `fk_book_stock_adjustment_book` / `fk_loan_member` | 409 `BOOK_HAS_HISTORY` / `MEMBER_HAS_HISTORY` (backstop for delete) |
| any other `23xxx` (e.g. a CHECK constraint) | 500 (a bug or a bypassed rule, never a business answer) |
| `55P03`, `57014`, `40P01`, `40001` | 503 `CONCURRENCY_TIMEOUT` + `Retry-After: 1` (rolled back, safe to retry) |
| `08xxx` or no connection from the pool | 503 `DATABASE_UNAVAILABLE` |
| `CommitFailedException`, `IllegalStateException` from a row-count check, anything else | 500 `INTERNAL_ERROR` |

The constraint name is read from the PostgreSQL error fields (`PSQLException.getServerErrorMessage().getConstraint()`),
so it does not depend on the server's message language.

## 7. Administrative operations

Each runs in one transaction and touches one book or member row.

| Operation | Statements | Why it is safe |
|---|---|---|
| Edit book / member (`PUT`) | lock `B`/`M` → `findById` → change → `saveAndFlush` | loaded after the lock, so it is the latest version; stock and flags are `updatable = false`, so only the edited columns are written; a duplicate ISBN/e-mail is rejected by the unique constraint (409) |
| Archive / reactivate, deactivate / reactivate | one `UPDATE book SET archived = ...` (or `member.active`) | its row lock waits for a borrow holding `B`/`M`; a borrow that comes later re-reads the committed flag |
| Stock adjustment | lock `B` → check → guarded `UPDATE` of both columns → insert history row | serialised with lending by the `B` lock; both columns move by the same amount, so copies on loan are unchanged |
| Delete book / member | lock `B`/`M` → any loan (or adjustment)? → 409, else `DELETE` | while the lock is held no borrow of that row can start; the FK `RESTRICT` constraints are the backstop |

## 8. Where it is tested

All integration tests run on a real PostgreSQL 18 (embedded process, no Docker), with blockers that hold row locks on
separate JDBC connections and wait until the requests are parked (`LockBlocker`, `pg_blocking_pids`), so races are
deterministic. After every test the invariant oracle (`Db.assertInvariants`) checks
`available = total − ACTIVE loans` per book and at most 3 ACTIVE loans per member.

| Test | Proves |
|---|---|
| `LendingConcurrencyIT` | no oversell (N borrows of the last copy), no 4th ACTIVE loan, no double return, borrow/return of the same book without deadlock, the conservative case of section 4 |
| `UniqueConstraintRaceIT` | two requests with the same ISBN / e-mail: one 201, one 409 |
| `LockTimeoutIT` | a lock wait longer than `lock_timeout` → 503 `CONCURRENCY_TIMEOUT`, nothing changed; production timeouts are set on the connection |
| `TransactionFailureIT`, `CommitConnectionLossIT` | a failing second write rolls back the first; a failure during COMMIT → 500, never 201 |
| `BusinessDateIT` | borrow/return/due dates follow the Asia/Baku calendar day; overdue from the day after the due date |
| `BorrowRulesIT`, `AdminFeaturesIT` | the business rules and their order end to end |
| `SecurityIT` | login, tokens, role rules, member ownership |
| `SchemaIT` | search uses the trigram indexes (EXPLAIN); the seed only runs in the dev profile |
