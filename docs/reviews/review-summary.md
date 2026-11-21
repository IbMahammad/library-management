# Review summary and dispositions

Each material finding: code path · trigger · consequence · fix · regression check. "Documented" = accepted limitation,
not changed.

## Design phase

| Source | Finding | Disposition |
|---|---|---|
| Fable (advisor, pre-implementation) | No SQL-level counterexample (oversell / 4th loan / deadlock / double restore) under READ COMMITTED. The member limit had no DB backstop: REPEATABLE READ or a missing transaction would allow a 4th loan undetected. | **Fixed:** `loan.active_slot` 1..3 + partial unique index `uq_loan_member_active_slot (member_id, active_slot) WHERE status='ACTIVE'`. Regression: `SchemaMappingIT` (slot index), `RelationshipIntegrityIT.databaseRejectsAFourthActiveLoanAndAnOutOfRangeSlot`, `maxActiveLoansConstantMatchesTheSlotRangeCheckConstraint`. |
| Fable | A stale managed `Book` flushed by dirty checking would overwrite stock (phantom copy, then oversell). | **Fixed:** `Book.totalCopies/availableCopies`, `Loan.status/returnDate/activeSlot` are `@Column(updatable = false)`; stock changes only through guarded relative UPDATEs with checked row counts. Regression: `SchemaMappingIT` dirty-checking test. |
| Fable | Locking SELECT must filter by PK only (a status filter turns a lost return race into 404). Isolation must be pinned. | **Fixed:** `lockById` filters by id only; both service methods declare `READ_COMMITTED`; lock/modifying repository methods are `Propagation.MANDATORY`. Regression: `LendingConcurrencyIT` double-return tests. |
| Backend Architect | Classify infrastructure errors by SQLState across the cause chain, not by Spring type. Business dates bound from the injected Clock. | **Fixed:** `InfrastructureFailureClassifier`. Regression: `InfrastructureFailureClassifierTest` (141 cases). |

## Implementation reviews

| Source | Severity | Finding (path · trigger · consequence) | Fix · regression check |
|---|---|---|---|
| silent-failure-hunter + java-reviewer (independently) | Medium | `GlobalExceptionHandler`/`InfrastructureFailureClassifier`: connection lost **during COMMIT** (08006/57P01) → 503 "retry". Outcome unknown, so a client retry could create a duplicate loan. | `CommitAwareJpaTransactionManager` wraps every `doCommit` failure in `CommitFailedException`; classifier rule 0 → 500. Regression: `CommitFailureClassificationTest` (unit), `CommitConnectionLossIT` (backend terminated at commit by a deferred trigger → 500, nothing persisted, instance recovers). |
| silent-failure-hunter | Medium | `BookCreateRequestV1/MemberCreateRequestV1`: `\u0000` → PostgreSQL 22021 → 500; a lone surrogate was silently stored as `?`. | `TextRules.SAFE_TEXT` on title/author/fullName; e-mail restricted to printable ASCII. Regression: `InputHardeningTest`, `ApiEdgeCasesIT`. |
| silent-failure-hunter | Low | Unhandled Spring 4xx (`ResponseStatusException`, …) became 500. | Catch-all honours `ErrorResponse` 4xx. Regression: `InputHardeningTest.unhandledSpringClientErrorKeepsItsStatusInsteadOfBecoming500`. |
| silent-failure-hunter | Test | `Workers.close()` ignored unconsumed futures; `awaitWaiters` counted any lock waiter. | `Workers.close()` fails on unconsumed/failed futures; `LockBlocker.waiters()` counts only backends blocked by the blocker (`pg_blocking_pids` CTE). Regression: `WorkersSelfTest`. |
| silent-failure-hunter + database-reviewer | Medium (latent) | `connection-init-sql` timeouts (lock 5s / statement 15s) applied to Liquibase: a future index build or backfill would be killed at startup. | Liquibase gets its own DataSource (`spring.liquibase.url/user/password`). |
| API Platform Engineer | Medium | Jackson 3 accepts `1.9` for an int and `"5"` for a number: `{"bookId":1.9}` would borrow book 1. | `accept-float-as-int: false`, `allow-coercion-of-scalars: false`. Regression: `ScalarCoercionTest` (negative control: 5/6 fail with the settings off), `ApiEdgeCasesIT`. |
| API Platform Engineer | Low | Lower-casing some Unicode lengthens the e-mail beyond the column. | Length re-check after normalisation + ASCII-only e-mail. |
| security-reviewer | Medium | `compose.yaml`: unauthenticated API published on all host interfaces. | Published on `127.0.0.1:8080` only. |
| security-reviewer | Medium | Lock waiters hold pooled connections (DoS lever). | `lock_timeout` 5s → 2s. Remaining risk documented below. |
| security-reviewer | Low | Deep OFFSET pagination (page ≤ 10,000,000). | `MAX_PAGE` = 100,000. Regression: `BookControllerV1Test` (`page=100001` → 400). |
| security-reviewer | Low | No security headers; echoed property names unbounded. | `SecurityHeadersFilter` (nosniff, DENY, `no-store` on /api); echoed names capped at 100 chars. Regression: `SecurityHeadersFilterTest`. |
| security-reviewer | Low | Container hardening. | `cap_drop: [ALL]` on app, `no-new-privileges` on both services. Image digests not pinned (documented). |
| database-reviewer | — | Migrations, mappings and queries agree; FK RESTRICT, no cascades, status/date and stock CHECKs, history preserved. No defect. | — |
| java-reviewer | Low | Doc drift (business date computed with `ofInstant(clock, zone)`, response built from flushed entity). | `transactions.md` updated. |
| Performance Benchmarker | — | Borrow = 5 statements, return = 4, no N+1, no deadlocks, unrelated borrows never wait on each other. | — |

## Accepted / documented limitations

1. **Hot-row pool starvation** (Performance Benchmarker, measured): ≥10 requests queued on one book or member row
   hold all 10 pooled connections. Unrelated requests wait up to about 2 s (lock_timeout), or get 503
   `DATABASE_UNAVAILABLE` after 5 s if a lock is held longer by an external session. Correctness is unaffected
   (no oversell, no 4th loan, every 409 correct). Mitigation if needed: a per-instance admission semaphore for lending,
   or a separate read pool.
2. **`GET /loans?status=ACTIVE` and full-page counts scan loan history** (about 25 ms at 100k loans). Fix when
   needed: `CREATE INDEX CONCURRENTLY ix_loan_active_id ON loan (id) WHERE status='ACTIVE'` (measured 0.1 ms), and
   keyset pagination.
3. **Business zone change between borrow and return** can make `return_date < borrow_date` → 500 for that return
   (CHECK constraint). The zone is treated as fixed configuration.
4. **No authentication**; a cross-site `POST /loans/{id}/return` from a page in the local browser is possible.
   Add authentication before any non-local use.
5. **Unknown-outcome commits** are reported as 500. A client must re-read before retrying. There is no
   Idempotency-Key.

## Final advisor (Fable) consultation, before handoff

Inputs: implemented transaction paths, this summary, actual test results. Verdict: **nothing consequential remains in
borrow/return** (no stock corruption, no 4th ACTIVE loan, no orphaned loan or lost history, no 2xx after a failed
commit). Fable reran `BusinessDateIT`/`BorrowRulesIT` with the JVM in UTC and America/Los_Angeles: all pass, so
dates do not depend on the JVM time zone (the container JVM runs in UTC). Residual items and what was done:

| Residual risk | Action |
|---|---|
| T13(a) protocol bypass and T6 two-book cross pattern were proof-only. | **Added** `ProtocolBackstopIT`: bypass commit → 500, exactly 3 ACTIVE, app stock decrement rolled back; bypass rollback → 201; cross pattern of 6 parked requests over two books → no 5xx, no deadlock. |
| The READ COMMITTED pin had no regression test. | **Added**: member-limit race on an instance whose pool default is REPEATABLE READ → 1×201 + 409s. **Negative control run:** with the pin removed the test fails with 5xx. |
| Docker data volume (`pgdata:/var/lib/postgresql`) never exercised. | Not runnable here (Docker boundary). User check: create a book, `docker compose down`, `docker compose up -d`, GET the book → 200. |
| `SchemaMappingIT` starts its own embedded PostgreSQL, so `dockerIntegrationTest` does not re-validate schema there. | Documented. The acceptance suite still boots the app (Liquibase + `ddl-auto=validate`) on the container database. |
| Barrier-only races (`sixteenThreads…`, duplicate-email race) can pass if requests serialise. | Accepted: each has a deterministic blocker-based twin. |

## Readability refactor (2026-11-21)

Goal: easier to follow for a junior-to-middle developer, with every guarantee above kept. Advisor (Fable) and all
specialists reviewed the plan before any edit; the final project was reviewed again afterwards.

| Change | Why | Regression check |
|---|---|---|
| `findFreeActiveSlot` (native `generate_series` + `NOT EXISTS`) → `LoansRepository.findActiveSlots` (`SELECT CAST(active_slot AS integer) ... status = 'ACTIVE'`) + `LoansService.firstFreeSlot` | The member-limit rule is now visible in the service. Same statement position (after the member lock, own snapshot). `'ACTIVE'` stays a literal so every plan can use `uq_loan_member_active_slot`; the cast avoids the `Short`/`Integer` `contains` trap. | `LoansServiceTest.FirstFreeSlot` ({}, {1}, {2,3}, {1,3}, {1,2,3}), `SchemaMappingIT.findActiveSlots...`, `BorrowRulesIT`, `LendingConcurrencyIT`, `ProtocolBackstopIT` |
| `BookStockView` removed: `BooksRepository.lockAvailableCopiesById` returns `Optional<Integer>` | Only one of its three values was used. Still a plain value from the locked row, never an entity. | `SchemaMappingIT`, concurrency ITs |
| `LoanLockView` keeps only `bookId` and `status` (now `LoanStatus`) | Unused getters removed; no `LoanStatus.valueOf` in the service. | `SchemaMappingIT.loanRepositoryLockAndReturn` |
| `RowCounts` → `LoansService.requireOneRow` | Single user; same `IllegalStateException` → 500. | `LoansServiceTest`, `TransactionFailureIT` |
| `CommitAwareJpaTransactionManager` → private nested class in `TransactionConfig`; `rollbackOnCommitFailure` back to `false` | One file explains the whole mechanism. The flag did nothing with Hibernate 7.4 (it already rolls back) and could replace `CommitFailedException` with a rollback error, losing the "outcome unknown → 500" mark. | `CommitConnectionLossIT`, `TransactionFailureIT` (T10), `RelationshipIntegrityIT` |
| Dead code removed: `MembersService` email length re-check and `strip()`, `BooksService.normalizeIsbn` | Validation already guarantees them (ASCII-only email without spaces; ISBN pattern forbids spaces, lowercase `x`, blank). | `InputHardeningTest`, `BookControllerV1Test`, `ApiEdgeCasesIT` |
| Docs: `transactions.md` (step 4, R3, R5, step 7, commit failure, stale names), README "Where to start reading", `docker.md` without line numbers, Postman README commands, OpenAPI example/description text | Docs agreed with older code. | `OpenApiDocumentTest` |
| Tests strengthened | Winner/row ties in races, slot 3 asserted, T10 code/detail/no leak, return keeps loan history, client `returnDate` ignored. Postman: server-owned-field checks no longer depend on earlier folders and assert the rejected field. | the tests themselves |

Proposals NOT applied (contract or behaviour changes, reported to the owner): Unicode-whitespace-only title/name is
stored as an empty string (fix turns a 201 into a 400); a distinct error code for unknown-outcome commits; duplicate
JSON keys accepted (last wins); JDBC `socketTimeout`/`tcpKeepAlive`; splitting `LoansRepository.search` into four
queries for generic-plan index use (not measured); constraint-name detection relies on English server messages
(`lc_messages`), so a concurrent duplicate ISBN/e-mail on a localized server could be 500 instead of 409.

Notes:
- `V4__add_loan_indexes.yaml` still names `findFreeActiveSlot` in a comment. The file is intentionally left
  byte-identical to keep migration compatibility obviously intact; the current query is `LoansRepository.findActiveSlots`.
- Measured after the refactor (`LIBRARY_PERF=1`, 100k loans): `findActiveSlots` uses `uq_loan_member_active_slot` in
  custom and `force_generic_plan` (0.04 ms). Unchanged `search` limitation, now measured: with a generic plan the
  memberId / `status=ACTIVE` filters fall back to a `pk_loan`/seq scan (~11 ms). `ExplainPerfIT` had a stale Hibernate
  alias (`l1_0` instead of `le1_0`) since the entity rename and failed whenever it was enabled; fixed.
