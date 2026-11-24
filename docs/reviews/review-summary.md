# Review summary

Findings from the earlier design and code reviews that still shape the code, and what the 2026-11-24 refactor
(simplify + security) changed. Each kept item names its regression test.

## Still in force

| Finding | Fix in the code | Regression check |
|---|---|---|
| A stale managed `Book` saved by dirty checking would overwrite stock. | Stock, `archived`, `active`, loan `status`/`returnDate` are `@Column(updatable = false)`; stock changes only through guarded relative UPDATEs with checked row counts. | `AdminFeaturesIT` (edits keep stock), `LendingConcurrencyIT` |
| A locking SELECT with a status filter turns a lost return race into 404; isolation must be pinned. | `lockById` filters by id only; lending and admin methods declare `READ_COMMITTED`; lock/modify repository methods are `Propagation.MANDATORY`. | `LendingConcurrencyIT` (double return) |
| Connection lost **during COMMIT** was reported as a retryable 503; a retried borrow could create a second loan. | `TransactionConfig` wraps commit failures in `CommitFailedException` → 500. | `CommitConnectionLossIT`, `DatabaseErrorClassificationTest` |
| `\u0000` in text → PostgreSQL 22021 → 500; lone surrogates stored as `?`. | `TextRules.SAFE_TEXT`; ASCII-only e-mail. | `InputHardeningTest` |
| Jackson 3 accepts `1.9` for an int and `"5"` for a number. | `accept-float-as-int: false`, `allow-coercion-of-scalars: false`, `fail-on-unknown-properties: true`. | `ScalarCoercionTest` |
| Liquibase inherited the request-path timeouts. | Liquibase has its own DataSource. | (configuration) |
| Lock waiters hold pooled connections. | `lock_timeout` 2 s. | `LockTimeoutIT` |
| Deep OFFSET pagination. | `page` ≤ 100,000, `size` ≤ 100. | `BookControllerV1Test` |
| Echoed unknown property names unbounded. | Capped at 100 characters. | `GlobalExceptionHandlerWebTest` |
| Container hardening. | Loopback-only ports, `cap_drop: [ALL]`, `no-new-privileges`, non-root user. | static review in `docs/docker.md` |
| Constraint-name detection relied on English server messages. | **Fixed in the refactor:** the name comes from `PSQLException.getServerErrorMessage().getConstraint()`. | `DatabaseErrorClassificationTest` |

## Changed by the 2026-11-24 refactor

| Before | Now | Why it is safe |
|---|---|---|
| `loan.active_slot` + partial unique index as a database backstop for the 3-loan limit | `SELECT count(*) ... status = 'ACTIVE'` after the member row lock; limit in `library.max-active-loans` | The member lock serialises every borrow of a member, and the count is a new READ COMMITTED snapshot taken after the lock (`transactions.md` section 2). `LendingConcurrencyIT` races still give exactly one winner; the invariant oracle checks ≤ 3 ACTIVE loans after every test. The backstop only mattered for writers that bypass `LoanService`, and none exist. |
| `InfrastructureFailureClassifier` (141-case test) | A short SQLState switch in `GlobalExceptionHandler` | Same outcomes for the SQLStates PostgreSQL actually raises (`55P03`, `57014`, `40P01`, `40001` → 503; `08xxx` / no pooled connection → 503; commit failure → 500). Type-only rules (exceptions without a SQLState) now give 500. |
| No authentication; cross-site form posts possible | JWT bearer tokens, roles LIBRARIAN / MEMBER, CSRF not applicable (no cookies), CORS deny by default | `SecurityIT`, `SecurityRulesWebTest` |
| `SecurityHeadersFilter` | Spring Security's default headers (nosniff, `X-Frame-Options: DENY`, `Cache-Control: no-store`) | `SecurityRulesWebTest.securityHeadersAreSet` |
| Performance ITs, multi-instance and mixed-workload ITs, test-infrastructure self-tests, Testcontainers mode | Removed | The correctness guarantees they touched are covered by the remaining concurrency ITs; performance numbers were informational. |

## Accepted limitations

1. **Hot-row pool starvation:** ≥ 10 requests queued on one book or member row can hold all 10 pooled connections
   for up to `lock_timeout` (2 s). Correctness is unaffected.
2. **Unknown-outcome commits** are 500; clients re-read before retrying. There is no Idempotency-Key.
3. **Login rate limit is per instance and in memory**; it resets on restart and does not cover several instances.
4. **No token revocation:** a token stays valid until it expires (1 hour). Disabling an account stops new logins only.
5. **Business zone change between borrow and return** can make `return_date < borrow_date` → 500 (CHECK constraint).
