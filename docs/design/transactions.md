# Lending transaction design

Every service method that changes data runs in one `@Transactional` transaction (PostgreSQL's default isolation,
READ COMMITTED). Rows that must not change under our feet are loaded with a **row lock**:

```java
@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("select b from BookEntity b where b.id = :id")
Optional<BookEntity> findByIdForUpdate(long id);
```

Hibernate turns this into `SELECT ... FOR NO KEY UPDATE` on PostgreSQL. A second transaction that asks for the same
row waits until the first one commits or rolls back, then reads the new values. Changes are made with entity methods
(`book.takeOneCopy()`, `loan.markReturned(date)`, ...) and written by dirty checking (or at `saveAndFlush`).

## What is locked, in which order

| Operation | Locks (in this order) | Then |
|---|---|---|
| Borrow | member → book | checks, count active loans, `book.takeOneCopy()`, insert loan |
| Return | loan → book | `loan.markReturned(today)`, `book.returnOneCopy()` |
| Stock adjustment | book | `book.addCopies(n)` / `book.withdrawCopies(n)`, insert history row |
| Edit / archive / reactivate a book | book | entity method |
| Edit / deactivate / reactivate a member | member | entity method |
| Delete a book / member / author | that one row | `exists...` history check, delete, flush |

Every operation locks at most one member or loan first and the book last, so two transactions never wait for each
other in a circle (no deadlock between these operations).

## Why no overselling happens

Two borrows of the last copy both call `findByIdForUpdate(book)`. Only one gets the lock; it sees
`availableCopies = 1`, takes the copy and commits. The second one was waiting; it now reads `availableCopies = 0`
and answers 409 `BOOK_UNAVAILABLE`. The database also has `CHECK (available_copies >= 0)` as a last safety net.

## Why the member is locked before counting loans

The loan limit is "at most 3 ACTIVE loans", checked with a `count` query. Two borrows of the same member for two
different books lock different book rows, so the book lock alone would let both count 2 and both insert a third and
fourth loan. Locking the member row first makes all borrows of one member run one after another; the second borrow
counts after the first committed, so it already sees 3 loans.

## Why every change of a book or member takes the lock

Hibernate's UPDATE writes all columns of a changed entity. If an archive read the book without the lock, a borrow
could commit in between and the archive would write back the old `available_copies`. With the lock, the archive
waits for the borrow and then works on the latest values.

## Deletes

A delete checks `exists...` first (friendly 409 `BOOK_HAS_HISTORY`, `MEMBER_HAS_HISTORY`, `AUTHOR_HAS_BOOKS`). If a
loan or book link is created at the same moment, the foreign keys (`ON DELETE RESTRICT`) stop the DELETE and
GlobalExceptionHandler maps the constraint name to the same 409.

The row is loaded with `findByIdForUpdate` before it is deleted. When the same row is deleted twice at once (a double
click), the second request waits for the first; after the first commits, its locking SELECT finds no row and it
answers 404. Without the lock both would load the row, and the second DELETE would hit 0 rows, which Hibernate
reports as an error (500).

## Failures

Any runtime exception (`ApiException` included) rolls back the whole transaction, so a borrow never leaves "stock −1 without a loan". A deadlock or
serialization failure (SQLSTATE 40P01 / 40001) → 503 `CONCURRENCY_TIMEOUT` with `Retry-After: 1`; a lost connection →
503 `DATABASE_UNAVAILABLE`; anything else → 500.

The lock order is checked by unit tests (`LoanServiceTest` verifies with Mockito `InOrder` that the member is locked
before the book and the loans are counted after the locks). The tests run without a database, so real concurrent
requests against PostgreSQL are not tested automatically; an integration test (for example with Testcontainers) is
the next step.
