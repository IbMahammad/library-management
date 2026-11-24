# Lending transaction design (authoritative)

Scope: `POST /api/v1/loans` (borrow) and `POST /api/v1/loans/{loanId}/return` (return), plus the administrative
operations that touch the same rows (section 9).
Input: `docs/design/lending-proposal.md`. This document is binding for the implementation; where it differs from the
proposal, this document wins (differences are listed in the hand-off summary).

Notation: `M` = member row, `L` = an existing loan row, `B` = book row. "NKU" = `FOR NO KEY UPDATE`.
`:today` = `LocalDate.ofInstant(clock.instant(), businessZone)` (default `Asia/Baku`, `LIBRARY_BUSINESS_ZONE`) (the injected `java.time.Clock`, converted to the business
zone whatever the clock's own zone is), computed in Java at the write step and bound as a parameter. Borrow reads the
clock once and uses the same instant for `borrow_date` and `created_at`. SQL never uses `CURRENT_DATE`/`now()` for business
dates (they depend on the session `TimeZone` and cannot be faked in tests).

## 0. Ground rules (apply to every statement below)

| # | Rule | Why |
|---|------|-----|
| R1 | Each service method is one `@Transactional(isolation = READ_COMMITTED)` on a public method of a Spring bean, called from a non-transactional controller. No self-invocation, no `REQUIRES_NEW`, no catching of persistence exceptions inside the method. `spring.jpa.open-in-view=false`. | Self-invocation would run each statement in autocommit: the lock would be released immediately and the stock decrement could commit without a loan. |
| R2 | Locking reads are native SQL, return scalar projections (never a managed entity), filter by **primary key only**, and are the first statement touching that row in the transaction. | A status/stock predicate in a locking `SELECT` is re-evaluated after a lock wait and would silently drop the row, turning a 409 into a 404. A managed entity loaded earlier could be stale. |
| R3 | `available_copies` is changed **only** by the guarded relative `UPDATE`s below, with the row count checked. `Book.totalCopies`, `Book.availableCopies`, `Loan.status` and `Loan.returnDate` are mapped `@Column(updatable = false)`, so entity dirty-checking can never write them. `Loan.activeSlot` is too, since a slot never changes after insert. | Hibernate writes every mapped column on a dirty-checked update. A future "edit book title" endpoint that saves the entity would otherwise overwrite stock with a stale value, a lost update outside the lending path. |
| R4 | Only `FOR NO KEY UPDATE` is used on `member`/`book` (explicit native SQL; no JPA lock modes, since what they emit is dialect-dependent). No update of their PK. A `DELETE` of a member/book happens only after that row is locked and has no history (section 9). | Keeps the FK `FOR KEY SHARE` locks from the loan `INSERT` wait-free (section 3). |
| R5 | The response DTO is built inside the transaction: borrow from the entity just written by `saveAndFlush`, return from a fresh `findById` after its `UPDATE`s (which cleared the persistence context). | The body never shows a value the transaction did not write or read back. |
| R6 | `total_copies` changes only through the stock adjustments of section 9, which follow this rule (the old wording follows). Any such endpoint must `SELECT ... FROM book WHERE id = :b FOR NO KEY UPDATE` first and adjust both columns in one guarded statement: `UPDATE book SET total_copies = :t, available_copies = available_copies + (:t - total_copies) WHERE id = :b AND available_copies + (:t - total_copies) >= 0` (row count 0 means a 409 with its own message). | Same lock and same rank (B) as lending, so section 3 still holds. |

## 1. Sequences

### Borrow: `{bookId, memberId}`

| Step | SQL | Lock taken / waited for | Outcome |
|---|---|---|---|
| 1 | `SELECT active FROM member WHERE id = :memberId FOR NO KEY UPDATE` (`MembersRepository.lockById`) | NKU on `M`; may wait | no row: 404 `MEMBER_NOT_FOUND`; `active = false`: 409 `MEMBER_INACTIVE` |
| 2 | `SELECT available_copies, total_copies, archived FROM book WHERE id = :bookId FOR NO KEY UPDATE` (`BooksRepository.lockById`) | NKU on `B`; may wait (holding `M`) | no row: 404 `BOOK_NOT_FOUND`; `archived`: 409 `BOOK_ARCHIVED` |
| 3 | (Java) `available_copies <= 0` | none | 409 `BOOK_UNAVAILABLE` "Kitab hal-hazırda mövcud deyil" (checked before the limit) |
| 4 | `SELECT CAST(active_slot AS integer) FROM loan WHERE member_id = :memberId AND status = 'ACTIVE'` (`LoansRepository.findActiveSlots`), then in Java `LoansService.firstFreeSlot`: the lowest slot in 1..3 (3 = `LoansEntity.MAX_ACTIVE_LOANS`) not in the result. `'ACTIVE'` is a literal so every plan can use the partial index `uq_loan_member_active_slot`. | none (plain MVCC read, never waits) | no free slot: 409 `LOAN_LIMIT_REACHED` "Maksimum götürmə limitinə çatmısınız"; otherwise `:slot` = the lowest free slot |
| 5 | `UPDATE book SET available_copies = available_copies - 1 WHERE id = :bookId AND available_copies > 0` | already holds `B`; never waits | row count must be 1, else `IllegalStateException`: rollback, 500 |
| 6 | `INSERT INTO loan (book_id, member_id, status, borrow_date, active_slot) VALUES (:bookId, :memberId, 'ACTIVE', :today, :slot)` (`saveAndFlush` of a new `LoansEntity` built with `getReferenceById` proxies; `created_at` also comes from the clock) | FK triggers take `FOR KEY SHARE` on `M` and `B`, which this transaction already holds. Unique check on `uq_loan_member_active_slot` never waits under this protocol (section 3) | `23505` is possible only if the protocol was bypassed: rollback, 500 |
| 7 | (implementation) step 6 is `saveAndFlush`, so the INSERT is flushed here | none | surfaces any pending SQL error inside the method |
| 8 | (implementation) no extra SELECT: the 201 body is built from the entity just flushed by `saveAndFlush` (id from IDENTITY; status/dates are the values written). `LoanResponse` carries no stock field. | none | builds the 201 body |
| 9 | `COMMIT` (method returns; Spring transaction interceptor) | releases all | 201 sent only after this |

Validation order for valid input: member 404, member inactive 409, book 404, book archived 409, stock 409, limit 409. All business rejections happen before
any write, so the rollback they trigger only releases locks.

Why member is locked before book: a borrow queued behind the same member holds **no** book lock while it waits, so a
member's queue never blocks other borrows or returns of a hot book. Book first would convoy the whole book behind one
member's queue.

### Return: `{loanId}`

| Step | SQL | Lock taken / waited for | Outcome |
|---|---|---|---|
| 1 | `SELECT book_id AS bookId, status FROM loan WHERE id = :loanId FOR NO KEY UPDATE` (`LoansRepository.lockById`) | NKU on `L`; may wait | no row: 404 `LOAN_NOT_FOUND` |
| 2 | (Java) `status = 'RETURNED'` | none | 409 `LOAN_ALREADY_RETURNED`; nothing written, original `return_date` intact |
| 3 | `UPDATE loan SET status = 'RETURNED', return_date = :today WHERE id = :loanId AND status = 'ACTIVE'` | already holds `L`; never waits. FK columns unchanged, and any FK check would only take `FOR KEY SHARE` on `B`, which is compatible with NKU | row count must be 1, else 500 |
| 4 | `UPDATE book SET available_copies = available_copies + 1 WHERE id = :bookId AND available_copies < total_copies` | NKU on `B` taken implicitly; may wait (holding `L`) | row count must be 1, else 500 |
| 5 | (implementation) the `@Modifying(clearAutomatically = true)` updates flush and clear the persistence context; `loanRepository.findById(loanId)` then issues a fresh SELECT of the committed-in-this-transaction row | none | 200 body |
| 6 | `COMMIT` | releases all | |

The member is not locked: a return can only lower a member's ACTIVE count (see the conservative case in section 4).

## 2. Isolation: READ COMMITTED, declared explicitly on both methods

Declared with `@Transactional(isolation = Isolation.READ_COMMITTED)` so that a changed server, role, or Hikari
`transaction-isolation` default cannot silently change the reasoning below. The design relies on two RC-specific
behaviours: (a) a locking read or `UPDATE` that meets a newer committed version **follows it and rechecks**
(EvalPlanQual) instead of failing; (b) **every statement takes a new snapshot**.

**REPEATABLE READ breaks the member limit.** The RR snapshot is taken at the first statement, which is the member-lock
`SELECT`, *before* it waits:

1. Member m has 2 ACTIVE loans. T1 locks `M`.
2. T2 starts step 1: snapshot S2 taken, blocks on `M`.
3. T1 inserts loan #3, commits. T1 only *locked* `M` and never modified it, so T2 gets the lock **without** a
   serialization error.
4. T2's slot query runs on S2 and sees slot 3 as free. Without the slot index, T2 would insert loan #4 and violate
   the limit. With `uq_loan_member_active_slot`, the INSERT hits T1's committed `(m, 3)` entry and fails with `23505`,
   so the backstop saves the data but the client receives 500 instead of the correct 409. RR is still wrong.

Under RR the stock rule stays safe but fails noisily: `B` *was* modified by T1, so T2's locking read raises `40001`, a
spurious 503 for a request that should have received 201 or 409.

**SERIALIZABLE** (SSI) would catch the RR anomaly, but only by aborting with `40001` (plus page-granularity false
positives). Correctness would then rest on abort-and-retry instead of lock reasoning a developer can step through, and
contention would turn into 503s.

## 3. Global lock order and deadlock freedom

**Rank:** `member (1)` < `existing loan (2)` < `book (3)`. Borrow takes 1 then 3; return takes 2 then 3. No transaction
holds two rows of the same rank (single-book, single-loan operations; a future multi-row operation must lock same-rank
rows in ascending `id` order).

**Every statement that can wait:** borrow step 1 (holds nothing), borrow step 2 (holds `M`), return step 1 (holds
nothing), return step 4 (holds `L`). Nothing else waits:
- The slot query (borrow 4) and the re-reads are plain MVCC reads.
- Borrow 5 and return 3 update rows the transaction already holds.
- The loan `INSERT` creates a new, invisible tuple. Its PK is identity-generated. The `ix_loan_member_id_id` index
  is non-unique. **Slot index** `uq_loan_member_active_slot (member_id, active_slot) WHERE status = 'ACTIVE'`: a
  unique check waits only if a conflicting entry `(m, :slot)` belongs to a tuple whose inserter or updater is still in
  progress. Under the protocol no such entry exists:
  - *Another borrow of m* would have to hold `M`, which we hold.
  - *A return of m's loan in slot s* leaves the old ACTIVE version `(m, s)` in the index with an in-progress `xmax`
    until it commits. But our slot query (a snapshot taken after we own `M`) still sees that loan as ACTIVE, so slot s
    is never chosen. If the return commits first, our snapshot sees slot s free and the old entry is dead (committed
    `xmax`), so there is no wait.
  - *Returns themselves* never insert into the slot index: the RETURNED version fails the index predicate, so a return
    never performs a unique check.

  This matters for the proof. If borrow 6 could wait on a return, the borrow (holding `B`) would wait for a return
  that holds `L` and may itself be waiting for `B`, which is a cycle. The protocol makes that edge impossible.
- FK `FOR KEY SHARE` locks (borrow 6) target `M` and `B`, which the inserter already holds. On rows held by others,
  `KEY SHARE` conflicts only with `FOR UPDATE`, `DELETE`, or a key-changing `UPDATE`, which R4 forbids. So FK locks
  contribute no wait-for edge.
- Queue detail: later waiters on a row wait on the tuple lock held by the first waiter. That is still "waiting for `B`
  (or `M`/`L`)" with the same rank, so the argument is unchanged.

**Proof sketch.** Each transaction waits only for a row whose rank is strictly greater than every rank it holds.
Suppose a wait-for cycle T1 → T2 → … → Tk → T1, where Ti waits for row Ri held by Ti+1. Ti+1 is itself waiting for
Ri+1, so rank(Ri+1) > rank(Ri). Ranks strictly increase around the cycle, which is a contradiction. Concretely:

| Pair | Why no cycle |
|---|---|
| borrow / borrow | Same member: the second waits at `M` holding nothing. Different members, same book: each holds its own `M` and waits for `B`. The `B` holder waits for nothing further. |
| borrow / return | Borrow holds `M` and waits for `B`; return holds `L` and waits for `B`. Neither ever waits for `M` or `L` while holding `B`. |
| return / return | Same loan: the second waits at `L` holding nothing, then gets 409. Different loans, same book: both wait for `B` only. |

Other writers: the administrative operations (section 9) each lock a single book or member row and wait holding
nothing, so they add no wait-for edge between ranks. GETs never block on row locks. Liquibase DDL (`ACCESS EXCLUSIVE`,
at startup) can block or be blocked. Its connection has no request-path timeouts, so V1-V4 waits are unbounded; V5 sets
`SET LOCAL lock_timeout = '10s'` in each changeset, so a blocked migration fails fast instead. `40P01` is not expected
from lending; the one known source is two concurrent edits swapping unique values (section 9). It is mapped to 503.

## 4. Re-checks after a lock wait

| Waiting step | Re-checked after the wait | Why the data is fresh |
|---|---|---|
| Borrow 1 (`M`) | Member still exists (row returned) | EvalPlanQual: the latest committed version of `M` is locked and returned. |
| Borrow 2 (`B`) | Book exists; `available_copies` (step 3) | EvalPlanQual returns the latest committed version, both after a wait and when a commit landed between our snapshot and the lock. While we hold NKU, nothing else can change `available_copies` (R3: every writer locks `B`), so the step 3 value stays valid through step 5. |
| Borrow 4 (no wait itself) | Free slot (equivalent to ACTIVE count < 3) | A separate statement issued **after** step 1 has returned, so its snapshot is taken after we own `M`. Every earlier borrow of this member held `M` and committed or rolled back before we got it, and its commit is visible to any later snapshot. No later borrow of this member can start until we commit, so the chosen slot stays free until our INSERT. The query must never be folded into the step 1 statement (for example as a subquery): that would evaluate it against the pre-wait snapshot. |
| Return 1 (`L`) | `status` (step 2) | EvalPlanQual returns the latest committed version. A simultaneous second return therefore sees `RETURNED` and gets 409 with no write. If the first return rolled back, it sees `ACTIVE` and proceeds. |
| Return 4 (`B`) | Guard `available_copies < total_copies` | The `UPDATE` re-evaluates its whole `WHERE` on the latest version. Our ACTIVE loan guarantees the guard holds, so 0 rows means a broken invariant (500). |

**Conservative case (by design, not a bug):** a borrow concurrent with an *uncommitted* return of the same member's
loan sees that loan's slot as occupied and may answer 409 `LOAN_LIMIT_REACHED`. That is the linearization "borrow
before return". Occupancy can only be over-estimated, never under-estimated. The same applies to stock while a return of that book
is still waiting for `B`.

## 5. Multiple application instances

All coordination lives in PostgreSQL row locks and constraints on the single primary. There is no JVM lock, no
in-memory or second-level cache of stock or counts, and no query cache on these paths. A row lock taken through
instance A's Hikari pool blocks instance B's connection exactly like a local one, so sections 3 and 4 hold for any
number of instances. Requirements:
- Lending reads must go to the primary, never to a replica.
- Every instance uses the same `lock_timeout`.
- Clocks are NTP-synced. Skew around midnight can only produce `return_date < borrow_date`, which the loan CHECK
  rejects (500) instead of storing.
- Concurrent startup migrations are serialized by Liquibase's `DATABASECHANGELOGLOCK`.

## 6. Timeouts, failure, and rollback semantics

**Timeouts.** Set on every physical connection through Hikari, kept separate from the URL so a Docker
`SPRING_DATASOURCE_URL` override cannot drop them:

```yaml
library.db.lock-timeout: 2s     # lowered from 5s after the security review (pool hogging by lock waiters)
library.db.statement-timeout: 15s
spring.datasource.hikari.connection-timeout: 5000      # pool exhaustion -> 503 within 5 s
spring.datasource.hikari.connection-init-sql: >-
  SET lock_timeout = '${library.db.lock-timeout}'; SET statement_timeout = '${library.db.statement-timeout}'
```

- `lock_timeout = 2s` (was 5s; lowered after the security review so contended waiters free pooled connections sooner): lending critical sections are a few PK statements (milliseconds), so a 2 s wait means a stuck
  transaction or DDL, not a queue. It applies **per wait**, so a borrow may wait twice (`M`, then `B`), each wait
  capped at 2 s.
- `statement_timeout = 15s`, deliberately greater than `lock_timeout`, so lock waits surface as `55P03` and not
  `57014`. It caps runaway queries holding pool connections.
- Liquibase does NOT share this pool: `spring.liquibase.url/user/password` give it its own DataSource without the
  request-path timeouts, so a long index build or backfill at startup is not killed (changed after review).
- A config test, in a context *without* the section 8 override, asserts `SHOW lock_timeout` = `2s` and
  `SHOW statement_timeout` = `15s` on an application connection.

**Flush and writes.** All writes execute inside the method: native statements run immediately, the IDENTITY insert
runs immediately, borrow's `saveAndFlush` flushes the loan, and return's `@Modifying` UPDATEs flush before they run. When the method returns there is nothing left to
flush, so commit is only the JDBC `COMMIT`.

**Second write fails** (borrow step 6 after step 5, or return step 4 after step 3): the exception propagates out of the
method and the interceptor rolls back, which undoes the first write. PostgreSQL has already aborted the transaction
(`25P02` for any further statement), so nothing partial can commit.

**Commit fails.** The schema has no deferred constraints and the isolation level is RC, so commit only fails on
connection loss, server crash, or admin termination. The **outcome is unknown**. `TransactionConfig` wraps every
exception thrown by the physical commit in `CommitFailedException`, and the classifier maps it to 500 (rule 0, before
any SQLState rule), never to a retryable 503. `rollbackOnCommitFailure` is left `false` on purpose: Hibernate already
rolls back after a failed commit, and with the flag on Spring would rethrow a failing rollback's exception instead of
`CommitFailedException`, losing that mark. Because the controller only receives the DTO after the
proxy has committed, 201/200 is never sent for an uncommitted change.

**HTTP mapping.** The `@RestControllerAdvice` classifies by **SQLState found anywhere in the cause chain**
(`SQLException#getSQLState`), not by exception class. Translation to Spring types depends on which bean threw
(`EntityManager` calls outside a `@Repository` are not translated), and Hibernate's class for `55P03` is not something
we should depend on.

| Source | HTTP | Client meaning |
|---|---|---|
| Explicit `MemberNotFound` / `BookNotFound` / `LoanNotFound` | 404 | |
| Explicit `BookUnavailable` / `LoanLimitReached` / `LoanAlreadyReturned` | 409 with the exact message | Definitely rolled back. |
| SQLState `23505` / `23514` (e.g. slot index or CHECK), i.e. any `DataIntegrityViolationException` on the lending path | 500, generic body, logged as an invariant breach | Rolled back; this indicates the protocol was bypassed or there is a bug. |
| SQLState `55P03` (lock_timeout), `40P01` (deadlock), `40001` (serialization), `57014` (statement_timeout); `CannotCreateTransactionException` (pool exhausted) | 503 (with `Retry-After: 1` only for `CONCURRENCY_TIMEOUT`), code `CONCURRENCY_TIMEOUT` (lock/deadlock/serialization/statement timeout) or `DATABASE_UNAVAILABLE` (pool exhausted, connection lost before `COMMIT`) | Rolled back (a failure during `COMMIT` never lands here: it is a `CommitFailedException`, see the last row). The API still tells clients to re-read before retrying a write after `DATABASE_UNAVAILABLE`. |
| `IllegalStateException` from `LoansService.requireOneRow` (guarded row count not 1) | 500 | Rolled back; logged at ERROR, page someone. |
| Any other `DataAccessException`, `PersistenceException`, or `TransactionException`, including commit failure | 500, generic body | May be the unknown-outcome case. Clients reconcile (GET the member's loans) before retrying a borrow. |

Forbidden: a global `DataIntegrityViolationException` → 409 mapping. Business 409s come only from explicit service
exceptions. A future idempotency key would remove the reconcile step and is out of scope.

## 7. Database backstop for the member limit: active-slot unique index (adopted by the lead)

Schema: `loan.active_slot smallint NOT NULL CHECK (active_slot BETWEEN 1 AND 3)` and
`CREATE UNIQUE INDEX uq_loan_member_active_slot ON loan (member_id, active_slot) WHERE status = 'ACTIVE'`.
RETURNED loans keep their slot value but stop occupying it, because they fall outside the partial index. The limit is
the constant `LoansEntity.MAX_ACTIVE_LOANS = 3` and is no longer configurable (it must match the CHECK constraint).

Roles are layered:
- **Member lock (primary mechanism):** decides the correct business answer (201 or 409 `LOAN_LIMIT_REACHED`), and the
  free-slot query provides that answer.
- **Slot index (backstop):** makes a 4th ACTIVE loan for one member physically impossible for *any* writer. Only 3
  slot values exist, `active_slot` is NOT NULL, and two ACTIVE rows cannot share `(member_id, slot)`.

Alternatives considered, judged on (Q1) holds if a path skips the member lock, and (Q2) adds a wait that section 3 must
cover:
- A counting trigger fails Q1: the trigger's own count races without a lock.
- A `member.active_loan_count` counter fails Q1 for raw INSERTs, makes returns lock `M`, and can drift.
- The slot index passes Q1. Its Q2 cost (unique-check waits) is proven never to occur under the protocol in section 3.

**If the protocol is bypassed** (a path inserts loans without the member lock, or a bug in slot selection):
- Two writers choosing the same `(m, s)`: the second INSERT waits on the first's transaction in the unique check. If
  the first commits, the second fails with `23505`; if it rolls back, the second proceeds. Result: never a 4th ACTIVE
  loan.
- A slot outside 1..3 fails with `23514`.
- Both errors are `DataIntegrityViolationException`/SQLState `23xxx`, mapped to **500** (rolled back, stock decrement
  undone, logged at ERROR as an invariant breach), never 409. This is why the global
  `DataIntegrityViolationException` → 409 mapping is forbidden.
- A bypassing path may also create waits that section 3 does not cover. Any resulting `40P01` maps to 503, but the
  fix is to route the path through `LoansService`.

The stock invariant has no equivalent backstop beyond `CHECK (available_copies BETWEEN 0 AND total_copies)`. The
following reconciliation queries are assertions after every concurrency test and an on-demand ops query. They are not
a health probe, because they are full-table aggregates. The first query is now redundant with the index and is kept as
a test assertion only:

```sql
SELECT member_id FROM loan WHERE status = 'ACTIVE' GROUP BY member_id HAVING count(*) > 3;           -- must be empty
SELECT b.id FROM book b LEFT JOIN loan l ON l.book_id = b.id AND l.status = 'ACTIVE'
GROUP BY b.id, b.total_copies, b.available_copies
HAVING b.available_copies <> b.total_copies - count(l.id);                                         -- must be empty
```

Trade-offs accepted:
- An extra column and index.
- The limit is a schema constant; changing it needs a migration of the CHECK constraint and the constant together.
- A slightly less obvious borrow query, whose correctness argument (no unique-check waits) is in section 3 and tested
  by T13.

## 8. Concurrency acceptance tests

Implementation map: T13(a) and T6 → `ProtocolBackstopIT` (plus the READ COMMITTED pin test, verified by a negative
control); T13(b) → `RelationshipIntegrityIT`; T7 → `LockTimeoutIT`; T8 → `MultiInstanceIT`; T9/T10 →
`TransactionFailureIT`, `CommitConnectionLossIT`; races → `LendingConcurrencyIT`.

The suite is provider-agnostic: `integrationTest` runs it on an embedded native PostgreSQL 18 (zonky, no Docker) and
`dockerIntegrationTest` runs the same classes on a Testcontainers PostgreSQL 18 (requires Docker; user-run).

Harness rules:
- The **blocker** and **poller** use raw JDBC connections from `DriverManager`, outside the Hikari pool. The blocker
  runs with autocommit off.
- N workers ≤ Hikari `maximum-pool-size` minus 1; otherwise "N waiting" is never reached.
- The test profile sets `library.db.lock-timeout=30s` and `statement-timeout=60s` so blocked workers do not time out.
  Only T7 lowers the lock timeout.
- The waiter predicate is `SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND
  wait_event_type = 'Lock' AND pid <> :blockerPid`. The first waiter shows `wait_event = 'transactionid'`, later ones
  `'tuple'`. Awaitility polls until the count equals N, then the blocker commits or rolls back. There are no sleeps.
- After every test, both reconciliation queries return empty. Every blocker that commits a loan also decrements that
  book's stock, as T1's does. The primary deadlock assertion is the set of response statuses (no 503/5xx).
  `pg_stat_database.deadlocks` is secondary, because statistics are flushed lazily.
- T7 runs in its own application context (own Hikari pool) with `library.db.lock-timeout=300ms`. The value is fixed
  when each connection is created, so it cannot be changed at runtime.

| Test | Setup and coordination | Proves |
|---|---|---|
| T1 Stock race, blocker commits a borrow | Book stock 1. The blocker runs `UPDATE book SET available_copies = 0` plus a loan `INSERT` (holding `B`). N borrows by N distinct members wait; then commit. | All N get 409 "Kitab hal-hazırda mövcud deyil"; stock 0; 1 ACTIVE loan. Shows EvalPlanQual sees the committed write (sections 1 and 4). |
| T1b Same, blocker rolls back | Blocker only locks `B` (`SELECT ... FOR NO KEY UPDATE`), then rolls back. | Exactly one 201 and N-1 409; stock 0. |
| T2 Limit race | Member has 2 ACTIVE loans. The blocker locks `M`; N borrows of N different in-stock books wait; release. Variant: the blocker inserts loan #3 (`active_slot = 3`, with its book decremented) before committing. | Exactly 1 success (variant: 0); every rejection is 409 "Maksimum götürmə limitinə çatmısınız"; only the winner's book lost a copy. Shows the per-statement snapshot after the lock (section 4). |
| T3 Precedence | Member has 3 ACTIVE loans; book stock 0. | 409 with the stock message. |
| T4 Double return | ACTIVE loan. The blocker performs the return itself with a distinguishable `return_date = DATE '2000-01-02'`, +1 stock, holds, N returns wait, commit. Variant: blocker only locks `L`, then rolls back. | All N get 409, `return_date` stays 2000-01-02, stock +1 once. Variant: exactly one 200 with `:today`. |
| T5 Borrow vs return, stock 0 | The blocker locks `B`. Start the return of the only loan and await 1 waiter; start a borrow by another member and await 2 waiters; release. | No 503/500, no deadlock; FIFO gives return then borrow, so the borrow returns 201 and final stock is 0. |
| T6 Cross-pattern | The blocker locks `B1` and `B2`. Borrows (m1,b1), (m1,b2), (m2,b1), (m2,b2) and returns of existing loans on b1/b2 all wait; release. | No 40P01 and no 5xx; invariants hold (section 3). |
| T7 Lock timeout | Separate context with `lock-timeout=300ms`. The blocker holds `B`; one borrow runs. | 503, `Retry-After`, no loan, stock unchanged; never 409. |
| T8 Two instances | Two Spring contexts (separate Hikari pools, two ports) on the same database. Re-run T1b and T2 with the workers split across both. | No JVM-local coordination (section 5). |
| T9 Second write fails | Test-only `BEFORE INSERT ON loan` trigger that raises an exception; for return, a `BEFORE UPDATE ON book` trigger. | 500 generic body; stock and loan unchanged. Also catches a missing transaction (R1). |
| T10 Commit fails | Test-only `CREATE CONSTRAINT TRIGGER ... AFTER INSERT ON loan DEFERRABLE INITIALLY DEFERRED` that raises an exception at `COMMIT`. | 500 (never 201/409); nothing persisted. |
| T11 Business date | Fixed `Clock` at `2026-11-16T20:30:00Z` (00:30 on 17 Nov in Baku). | `borrow_date` / `return_date` = 2026-11-17. |
| T12 Stale-entity guard | Book-edit endpoint (if present) saves a title while a borrow holds `B`. | `available_copies` is not overwritten (R3). |
| T13 Slot backstop and bypass | (a) Member has 2 ACTIVE loans (slots 1 and 2). The blocker, bypassing the protocol (no `M` lock), inserts an ACTIVE loan with slot 3 (and decrements its book) and holds it. An app borrow chooses slot 3 (the blocker's row is invisible) and waits in the unique check; await 1 waiter; commit. (b) Raw INSERT of a 4th ACTIVE loan with slot 1 gives `23505`; slot 4 gives `23514`. (c) Return a loan in slot 2, then borrow: slot 2 is reused. | (a) 500, never 409 or 201; exactly 3 ACTIVE loans; stock unchanged. (b) The DB rejects a 4th loan. (c) RETURNED rows release their slot. |
| T14 Slot vs concurrent return | Member has 3 ACTIVE loans. The blocker locks `B` of loan L (slot 2). Start L's return and await 1 waiter (it holds `L`, waits for `B`). A borrow of another, in-stock book by the same member runs. Release. | The borrow returns 409 `LOAN_LIMIT_REACHED` (the uncommitted return is still occupying slot 2) and **does not wait** on the return: its response arrives while the blocker still holds `B`. After release the return returns 200; there is no deadlock. |

## 9. Administrative operations

All of them run in one transaction each and touch **one** book or member row; the ones that read before writing pin
READ COMMITTED for the same reason as lending (a statement after the lock must see what earlier lock holders committed).

| Operation | Statements | Why it is safe |
|---|---|---|
| Edit book (`PUT`) | lock `B` (NKU) → ISBN exists for another id? → `findById` → change title/author/isbn → `saveAndFlush` | The entity is loaded after the lock, so it is the latest version. `total_copies`, `available_copies` and `archived` are `updatable = false`, so dirty checking writes only the three metadata columns. A race on the same new ISBN ends at `uq_book_isbn` → 409. |
| Edit member (`PUT`) | lock `M` → e-mail exists for another id? → `findById` → change name/e-mail → `saveAndFlush` | Same; `active` is `updatable = false`; `uq_member_email` → 409. |
| Archive / reactivate, deactivate / reactivate | `UPDATE book SET archived = :v WHERE id = :b` (or `member.active`) | One statement; its row lock waits for a borrow holding `B`/`M`, and a borrow that waits for the lock afterwards re-reads the committed flag (EvalPlanQual) and answers 409 `BOOK_ARCHIVED` / `MEMBER_INACTIVE`. Returns ignore both flags. |
| Stock adjustment | lock `B` → check (`ADD`: total + n ≤ 10000; `WITHDRAW`: available ≥ n) → guarded `UPDATE` of both columns (row count must be 1) → `INSERT` into `book_stock_adjustment` (`saveAndFlush`) | Serialised with borrow/return/other adjustments by the `B` lock. Both columns move by n, so `total - available` (copies on loan) is unchanged: the return guard `available < total` keeps holding and the reconciliation query stays empty. `ck_book_total_copies_non_negative` (V5) allows a book with 0 copies. |
| Delete book / member | lock `B`/`M` → any loan (or stock adjustment) for it? → 409, else `DELETE` (row count must be 1) | While the lock is held no borrow or adjustment of that row can start, and the history check is a new statement after the lock, so it sees every committed loan. FK RESTRICT is the backstop; its violation maps to 409 `*_HAS_HISTORY`. |

Deadlocks: each operation holds at most one ranked row lock, and the FK `KEY SHARE` locks of the adjustment `INSERT`
fall on `B`, which it already holds. Changing `isbn`/`email` is a key-changing `UPDATE` (unique index), which upgrades
our NKU to `FOR UPDATE`; that only conflicts with `KEY SHARE` holders, and every inserter of a referencing row holds
`B`/`M` first, so none can exist. **Known exception:** two edits that swap unique values (book 1 `p→q` while book 2
`q→p`) each wait in the unique check for the other's uncommitted old entry → `40P01` → 503 `CONCURRENCY_TIMEOUT`,
safe to retry. It needs two concurrent edits with crossed values, so it is accepted and documented instead of adding
advisory locks.
