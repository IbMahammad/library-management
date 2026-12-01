# Postman

- `library-management.postman_collection.json`: the collection
- `library-management.postman_environment.json`: environment "Library Management - local dev" (base URL, dev logins,
  token variables)

## Use it

1. Start the API with the **dev profile** on a **fresh database** (the collection relies on the seed data):
   - Docker: `docker compose down -v` then `docker compose up --build -d`, or
   - without Docker: `.\gradlew.bat runLocalEmbeddedApp` (embedded PostgreSQL, seeded every start).
2. Import both files in Postman and select the environment.
3. Run the whole collection with the Collection Runner, top to bottom.

Folders: **Auth** → **Books** → **Members** → **Loans** → **Security negative tests**.

- "Login as librarian" and "Login as member" store `librarianToken` and `memberToken` in the environment. Every
  request uses `Bearer {{librarianToken}}` (collection auth) unless it says otherwise; member requests override it
  with `{{memberToken}}`.
- Every request checks the status code and the key fields; errors are checked for `application/json`, the exact
  `code` and `status` (and the Azerbaijani/English `message` where the business rules name it).
- Negative cases: no or invalid token → 401, member on an admin endpoint → 403, member borrowing for another member
  → 403, member returning someone else's loan → 404 `LOAN_NOT_FOUND`, 0-stock book → 409 `BOOK_UNAVAILABLE`, 4th loan → 409
  `LOAN_LIMIT_REACHED`, double return → 409 `LOAN_ALREADY_RETURNED`, archived book → 409 `BOOK_ARCHIVED` for the
  librarian but 404 `BOOK_NOT_FOUND` for a member (read or borrow), inactive member → 409 `MEMBER_INACTIVE`, duplicate
  ISBN / e-mail → 409.
- New books and members get unique names (`{{$timestamp}}`) and every borrowed copy is returned, so the collection
  can run again on the same database.

## Dev logins (seed data, development only)

| Username | Password | Role | Member |
|---|---|---|---|
| `librarian` | `Librarian123!` | LIBRARIAN | – |
| `aysel` | `Member123!` | MEMBER | 1 Aysel Məmmədova (no active loan) |
| `rashad` | `Member123!` | MEMBER | 2 Rəşad Əliyev (3 active loans, one overdue) |
| `elvin` | `Member123!` | MEMBER | 4 Elvin Quliyev |

Member 3 (Leyla Həsənova) is inactive and has no login. Seeded books: 1 "Əli və Nino" (2 of 3 on the shelf),
2 "Dəli Kür" (0 of 1), 3 "Ölüm hökmü" (4 of 5), 4 "Köhnə kataloq" (archived). Seeded authors (the book requests
send their ids in `authorIds`): 1 Qurban Səid, 2 Yusif Vəzir Çəmənzəminli (both on book 1), 3 İsmayıl Şıxlı,
4 İlyas Əfəndiyev, 5 Naməlum Müəllif.

## Command line (newman)

```powershell
npx.cmd --yes newman run postman\library-management.postman_collection.json `
  -e postman\library-management.postman_environment.json
```

The "wrong password" request counts as a failed login for `elvin`; after 5 runs within 15 minutes that one request
answers 429 instead of 401 (the rate limit). Restarting the app clears the counter.
