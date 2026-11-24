# Postman collection

`library-management.postman_collection.json` (Postman v2.1) is a walkthrough of the API's acceptance scenarios.
Each run creates its own data: e-mails are unique per run, and generated ids are stored in collection variables.
You can re-run it as often as you like without editing anything.

| Folder | What it proves |
|---|---|
| 1. First run | Borrowing a one-copy book sets stock to 0. A second borrow gets `409` with "Kitab hal-hazırda mövcud deyil". Returning sets stock back to 1. A second return gets `409 LOAN_ALREADY_RETURNED` and keeps the original `returnDate`. |
| 2. Member limit | A member gets three `201`s. The fourth borrow of a book that is still on the shelf gets `409` with "Maksimum götürmə limitinə çatmısınız", and that book's stock is unchanged. |
| 3. Errors & i18n | Validation `400`. Server-owned fields give `400 MALFORMED_REQUEST`. Unknown ids give `404`. A non-numeric id gives `400`. `Accept-Language: en` returns English messages. Run this folder after folder 2. |
| 4. Administration | Self-contained. Edit a book (stock unchanged; `availableCopies` in the body is `400`), add copies and withdraw only shelf copies (`409 NOT_ENOUGH_AVAILABLE_COPIES` when a copy is borrowed), read the stock history, archive (`409 BOOK_ARCHIVED` on borrow, the loan can still be returned), deactivate a member (`409 MEMBER_INACTIVE`, English message), edit a member, search, delete only records without history (`409 *_HAS_HISTORY`, `204` for a fresh record). Not admin-only: there is no authentication. |

The collection variable `baseUrl` defaults to `http://localhost:8080`. Run the folders in order.

## Running from the command line (PowerShell)

1. Start the API against any PostgreSQL 18 instance (for example `docker compose up -d` after `Copy-Item .env.example .env`), or without Docker:
   `.\gradlew.bat runLocalEmbeddedApp` (embedded PostgreSQL, test-only data; wait for "LocalEmbeddedApp READY on port 8080").
2. Run the collection (Node.js required; `npx.cmd` avoids PowerShell's script execution policy blocking `npx.ps1`):

```powershell
npx.cmd --yes newman run postman\library-management.postman_collection.json
```

3. Stop the embedded launcher cleanly with `New-Item build\local-embedded-app.stop` (closes the app and the
   embedded PostgreSQL; Ctrl+C on Windows can leave `postgres.exe` running).
