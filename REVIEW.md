# Kod review (junior-simplify branch-i, "Simplify to junior level" commit-indən sonra)

Review 5 paralel track ilə aparılıb. Hər tapıntını əsas agent kodla özü yoxlayıb, yalnız təsdiqlənənlər yazılıb.
Qəbul edilmiş dizayn qərarları (pessimistic lock, sadə ErrorResponse, sadə LIKE axtarışı, yaddaşda login limiter və s.)
tapıntı sayılmayıb.

| Track | Agent |
|---|---|
| 1. Düzgünlük və biznes qaydaları | `java-reviewer` |
| 2. Təhlükəsizlik | `security-reviewer` |
| 3. Persistence | `database-reviewer` |
| 4. Kod keyfiyyəti | `code-reviewer` |
| 5. Testlər, API müqaviləsi, layihə faylları | `pr-test-analyzer` |

Status: **Düzəldildi** (testin adı ilə), **Düzəldilmədi** (səbəbi ilə), **Sahibə sual**.

Hər bug üçün əvvəlcə uğursuz test yazılıb və onun düzgün səbəbdən qırmızı olduğu görülüb, sonra kod düzəldilib.
Mövcud düzgün davranışı yoxlayan yeni testlər (M-5, M-6, M-7) müvəqqəti mutasiya ilə yoxlanılıb (archive lock-suz,
`uq_book_isbn` xəritəsi pozulmuş, librarian hash dəyişdirilmiş). Hər üç test qırmızı olub, mutasiyalar geri qaytarılıb.

Yekun: `gradlew clean test integrationTest` — test 425 (əvvəl 423), integrationTest 81 (əvvəl 79), hamısı yaşıl.

## Critical / High

Təsdiqlənmiş Critical və ya High tapıntı yoxdur.

## Medium

### M-1. Login limiter-i paralel sorğularla keçmək olur
- Agent: `security-reviewer`
- Fayl: `service/AuthService.java` (`login`), `security/LoginAttemptLimiter.java`
- Sübut: `limiter.isBlocked(...)` əvvəl yoxlanır, uğursuz cəhd isə `recordFailure(...)` ilə yalnız BCrypt yoxlamasından
  (strength 12, ~250 ms) SONRA sayılır.
- Ssenari: eyni IP və `librarian` üçün eyni anda 100 yanlış parol göndərilir. Hamısı `isBlocked` yoxlamasını sayğac hələ
  0 olanda keçir, hamısı yoxlanır. "15 dəqiqədə 5 cəhd" limiti faktiki olaraq Tomcat thread sayına bərabər olur.
- Düzəliş: cəhdi parol yoxlamasından ƏVVƏL bir atomik (synchronized) addımda saymaq; uğurlu girişdə sayğacı silmək.
- Status: Düzəldildi — `LoginAttemptLimiter.tryAttempt` cəhdi parol yoxlamasından əvvəl, bir synchronized addımda sayır; `recordSuccess` sayğacı silir. Test: `AuthServiceTest.parallelWrongPasswordsCannotGetPastTheLoginLimit` (əvvəl: 10 parol yoxlaması, indi: 5). `LoginAttemptLimiterTest` yeni API-yə köçürüldü, yoxlamalar eyni gücdədir. Qeyd: eyni anda eyni IP+user üçün 5-dən çox DÜZGÜN parol da 429 ala bilər (javadoc-da yazılıb).

### M-2. Login BCrypt yoxlaması boyunca DB connection-u tutur
- Agent: `code-reviewer`
- Fayl: `service/AuthService.java` — `@Transactional(readOnly = true) public LoginResponse login(...)`
- Sübut: transaction başlayanda Hikari-dən connection götürülür və `passwordEncoder.matches(...)` (strength 12) bitənə
  qədər saxlanılır. Pool 10 connection-dur (`maximum-pool-size: 10`).
- Ssenari: 10-dan çox paralel login (məs. parol təxmin edən hücum) bütün pool-u tutur. Digər endpoint-lər 5 s gözləyir
  və 503 DATABASE_UNAVAILABLE alır.
- Düzəliş: `login`-dən `@Transactional`-ı silmək (`findByUsername` öz qısa sorğusu ilə işləyir, lazy məlumat yoxdur).
- Status: Düzəldildi — `login`-dən `@Transactional` silindi, səbəbi javadoc-da yazıldı. Test: `AuthServiceTest.loginDoesNotHoldADatabaseTransactionDuringThePasswordCheck` (positive control ilə; annotasiya geri qaytarılanda test qırmızı olur).

### M-3. OpenAPI create endpoint-ləri üçün 201 əvəzinə 200 göstərir
- Agent: `pr-test-analyzer`
- Fayl: `controller/BookController.java`, `MemberController.java`, `AuthorController.java`, `LoanController.java` (`create`/`borrow`)
- Sübut: `return ResponseEntity.created(location).body(created);`. Bu metodlarda `@ApiResponse` də, `@ResponseStatus` da
  yoxdur, springdoc isə `ResponseEntity` içindəki statusu görmür. `ce6e0bd` commit-i bu səbəbdən "201 line" saxlamışdı,
  sadələşdirmədə o da silinib.
- Ssenari: Swagger `POST /api/books` üçün `200 OK` göstərir, real cavab isə `201 Created` + `Location`-dur.
- Düzəliş: 4 metoda `@ApiResponse(responseCode = "201")` əlavə etmək və bunu OpenApiDocumentTest-də yoxlamaq.
- Status: Düzəldildi — 4 create metoduna `@ApiResponse(responseCode = "201", description = "Created")`. Test: `OpenApiDocumentTest.apiDocsDescribeTheContract` (5 create endpoint-i üçün yalnız "201" və JSON body; əvvəl `["200"]` idi).

### M-4. OpenApiDocumentTest Authors API-ni yoxlamır
- Agent: `pr-test-analyzer`
- Fayl: `src/test/.../controller/OpenApiDocumentTest.java`
- Sübut: `@WebMvcTest(controllers = {BookController.class, MemberController.class, LoanController.class, AuthController.class})`,
  `ENDPOINTS` siyahısında `/api/authors` yoxdur.
- Ssenari: Authors endpoint-lərində summary/tag itsə və ya `user` parametri sənədə düşsə, heç bir test bunu tutmur.
- Düzəliş: `AuthorController`-i və 6 author endpoint-ini testə əlavə etmək.
- Status: Düzəldildi — `AuthorController` və 5 author endpoint-i testə əlavə edildi (`OpenApiDocumentTest`; controller-də 6 yox, 5 endpoint var).

### M-5. Seed parol hash-ləri sənəddəki parollarla yoxlanmır
- Agent: `database-reviewer`
- Fayl: `src/integrationTest/.../schema/SchemaIT.java`
- Sübut: `... WHERE password_hash LIKE '$2a$12$%'")).isEqualTo(4);` və `dev.api().get("/api/books/1").status()).isIn(200, 401)`.
- Ssenari: kimsə `100-seed-data.yaml`-da hash-i dəyişsə, test yaşıl qalır, amma `librarian / Librarian123!` girişi
  (README, Postman) işləmir. Bu gün hash-lər düzgündür (agent BCrypt ilə yoxlayıb).
- Düzəliş: dev profilli testdə `librarian` və `aysel` ilə login edib 200 gözləmək.
- Status: Düzəldildi — Test: `SchemaIT.devProfileLoadsConsistentSeedRows` indi `librarian`, `aysel`, `rashad`, `elvin` ilə login edib 200 gözləyir (hash dəyişdiriləndə 401 ilə qırmızı olur).

### M-6. Kitab yaradılarkən dublikat ISBN üçün integration test yoxdur
- Agent: `pr-test-analyzer`
- Fayl: `src/integrationTest/.../acceptance/AdminFeaturesIT.java`
- Sübut: yalnız `duplicateIsbnOnEditIs409...` (PUT) var. `BookService.create` heç bir öncədən yoxlama etmir, tamamilə
  `uq_book_isbn` və `saveAndFlush`-a güvənir.
- Ssenari: flush silinsə və ya constraint adı dəyişsə, `POST /api/books` 409 əvəzinə 500 qaytarır, testlər isə yaşıl qalır.
- Düzəliş: eyni ISBN ilə iki kitab yaradan və 409 BOOK_ISBN_ALREADY_EXISTS gözləyən IT.
  (Dublikat e-poçt üçün yaradılma `UniqueConstraintRaceIT` ilə artıq yoxlanılır.)
- Status: Düzəldildi — Test: `AdminFeaturesIT.duplicateIsbnOnCreateIs409AndNoSecondBookIsStored` (constraint xəritəsi pozulanda qırmızı olur).

### M-7. Redaktə əməliyyatlarındakı lock-un səbəbi testlə yoxlanmır
- Agent: `pr-test-analyzer`
- Fayl: `docs/design/transactions.md`, `src/integrationTest/.../acceptance/LendingConcurrencyIT.java`
- Sübut: sənəddə deyilir ki, archive lock-suz oxusa, paralel borrow-dan sonra köhnə `available_copies`-i geri yaza bilər.
  Heç bir IT archive/edit/stock-u borrow ilə paralel işlətmir.
- Ssenari: kimsə `BookService.archive`-də `findByIdForUpdate`-i `findById` ilə əvəz edir, bütün testlər yaşıl qalır,
  stok isə paralel işdə səssizcə pozulur.
- Düzəliş: kitab sətrini JDBC ilə lock edən "yarımçıq borrow", eyni anda archive, sonra borrow commit; stokun
  qorunduğunu yoxlayan bir deterministik IT.
- Status: Düzəldildi — Test: `LendingConcurrencyIT.archiveWaitsForARunningBorrowAndDoesNotWriteBackTheOldStock` (archive `findById` ilə olanda `availableCopies` 1 əvəzinə 2 olur, test qırmızıdır).

## Low

### L-1. Repository şərhləri yanlış SQL deyir
- Agent: `pr-test-analyzer`
- Fayl: `repository/BookRepository.java:18`, `repository/MemberRepository.java:18` — `(SELECT ... FOR UPDATE)`
- Sübut: Hibernate 7.4 `PostgreSQLDialect.getForUpdateString()` `" for no key update"` qaytarır (javap ilə yoxlanıb).
  `docs/design/transactions.md` düzgün olaraq `FOR NO KEY UPDATE` yazır.
- Düzəliş: şərhləri `SELECT ... FOR NO KEY UPDATE` etmək.
- Status: Düzəldildi — şərhlər "on PostgreSQL: SELECT ... FOR NO KEY UPDATE" oldu.

### L-2. Class şərhləri "hər dəyişiklik lock alır" deyir, delete isə lock almır
- Agent: `code-reviewer`
- Fayl: `service/BookService.java` (class Javadoc), `service/MemberService.java` (class Javadoc)
- Sübut: "Every change loads the book with findByIdForUpdate", amma `delete` `findById` istifadə edir (FK ilə qorunur).
- Düzəliş: "Every edit, archive and reactivate (delete is protected by the foreign keys instead)".
- Status: Düzəldildi — BookService və MemberService class javadoc-ları.

### L-3. README port 8080 üçün yanlış məsləhət verir
- Agent: `pr-test-analyzer`
- Fayl: `README.md:22` — "If port 8080 or 5432 is taken, change `DB_HOST_PORT` in `.env`"
- Sübut: `DB_HOST_PORT` yalnız PostgreSQL portudur, app portu compose.yaml-da `"127.0.0.1:8080:8080"` kimi sabitdir.
- Düzəliş: README mətnini düzəltmək.
- Status: Düzəldildi — README.

### L-4. İstifadə olunmayan test asılılığı `awaitility`
- Agent: `pr-test-analyzer`
- Fayl: `build.gradle:63` — `integrationTestImplementation 'org.awaitility:awaitility'`
- Sübut: `grep -rn awaitility src` heç nə tapmır.
- Düzəliş: sətri silmək.
- Status: Düzəldildi — `build.gradle`-dan sətir silindi (suite yaşıldır).

### L-5. Konfiqurasiya olunan dəyərlər mətnlərə sabit yazılıb
- Agent: `java-reviewer`, `code-reviewer`, `pr-test-analyzer`
- Fayl: `model/response/LoanResponse.java` (`"Date in Asia/Baku"`, `"borrowDate + 14 days"`),
  `messages*.properties` (`error.TOO_MANY_ATTEMPTS` "15 dəqiqə" / "15 minutes")
- Ssenari: `LIBRARY_BUSINESS_ZONE`, `loan-period-days` və ya `login-failure-window` dəyişəndə Swagger və xəta mətni yalan olur.
- Düzəliş: mətnləri rəqəmsiz yazmaq. (`10000` mətni dəyişdirilmir: o, koddakı sabitdir `BookEntity.MAX_TOTAL_COPIES`,
  konfiqurasiya deyil.)
- Status: Düzəldildi — LoanResponse sxem təsvirləri və `error.TOO_MANY_ATTEMPTS` (az/en) rəqəmsiz yazıldı. `10000` saxlanıldı (kod sabitidir).

### L-6. SecurityConfig şərhi kodu izah etmir
- Agent: `code-reviewer`
- Fayl: `security/SecurityConfig.java:49-50`
- Sübut: şərh deyir ki, `X-Frame-Options DENY` artıq default-dur, növbəti sətir isə onu yenə qurur.
- Düzəliş: şərhi "DENY is the default; it is set explicitly so the rule is visible here" kimi dəyişmək.
- Status: Düzəldildi — SecurityConfig şərhi.

### L-7. Paralel author silinməsi kitab yaradılarkən səhv kod qaytarır
- Agent: `java-reviewer`, `database-reviewer`
- Fayl: `handler/GlobalExceptionHandler.java` — `"fk_book_author_author", ErrorCode.AUTHOR_HAS_BOOKS`
- Ssenari: `BookService.create/update` author-ları yükləyir, başqa sorğu həmin author-u o an silir. `book_author` insert-i
  FK-ya dəyir və client 404 AUTHOR_NOT_FOUND əvəzinə 409 AUTHOR_HAS_BOOKS alır.
- Status: Düzəldilmədi — çox dar yarış (millisaniyələr). Düzəliş servisə əlavə try/catch məntiqi tələb edir. Nəticə yenə də 4xx imtinadır, məlumat pozulmur.

### L-8. E-poçt Java-da kiçik hərfə çevrilir, nəticədə 254 simvoldan uzun ola bilər
- Agent: `java-reviewer`, `database-reviewer`
- Fayl: `service/MemberService.java` — `request.email().toLowerCase(Locale.ROOT)`
- Ssenari: `@Email` qeyri-ASCII simvola icazə verir. 254 simvolluq, içində "İ" olan e-poçt kiçik hərfə çevriləndə 255
  simvol olur ("İ" → "i̇"), PostgreSQL 22001 qaytarır, client isə 500 alır.
- Status: Qəbul edildi (sahibin cavabı), dəyişiklik yoxdur. Sübut edilməyib [unverified].

### L-9. Limiter-in təmizlənməsi yaddaşı və CPU-nu məhdudlaşdırmır
- Agent: `security-reviewer`
- Fayl: `security/LoginAttemptLimiter.java` — `if (failures.size() > MAX_TRACKED_KEYS) { failures.values().removeIf(this::expired); }`
- Ssenari: 15 dəqiqə ərzində müxtəlif username-lərlə 10 000-dən çox uğursuz giriş. Bundan sonra hər uğursuz giriş bütün
  map-i gəzir, amma heç nə silmir, map isə böyüməyə davam edir.
- Status: Qəbul edildi (sahibin cavabı), dəyişiklik yoxdur. Re-review: hücum zamanı hər login-də O(n) scan (~0.1–1 ms).

### L-10 … L-20. Kiçik məlumat xarakterli qeydlər
- L-10 (`security-reviewer`): `GET /api/loans/{id}` başqasının loan-u üçün 403, mövcud olmayan üçün 404 qaytarır. Üzv
  bununla başqalarının loan id-lərinin mövcudluğunu bilə bilər.
- L-11 (`java-reviewer`): üzv `POST /api/loans` ilə arxivlənmiş kitab üçün 409 BOOK_ARCHIVED alır, `GET /api/books/{id}`
  isə 404 qaytarır. Bu, "arxivlənmiş kitab üzv üçün mövcud deyil" qaydası ilə ziddiyyət təşkil edir.
- L-12 (`java-reviewer`, `security-reviewer`, `database-reviewer`): `q` içindəki `%` və `_` escape edilmir.
- L-13 (`security-reviewer`): `SPRING_DATASOURCE_PASSWORD` default olaraq `library`-dir. JWT secret yalnız uzunluğa görə yoxlanır.
- L-14 (`security-reviewer`): Swagger hər profildə açıqdır. `iss` claim-i yazılır, amma yoxlanmır. compose dev seed-i bilinən parollarla yaradır.
- L-15 (`database-reviewer`): raw `sql` changeset-lərinin (CHECK, unique index) və seed-in rollback bloku yoxdur.
- L-16 (`pr-test-analyzer`): Postman-da Authors qovluğu yoxdur.
- L-17 (`pr-test-analyzer`): 429 cavabında `Retry-After` header-i yoxdur.
- L-18 (`pr-test-analyzer`): seed-də loan tarixləri `CURRENT_DATE` (DB zonası) ilə hesablanır, biznes zonası ilə yox.
- L-19 (`code-reviewer`): "bu gün" iki yerdə hesablanır (`LoanService.today()`, `LoanMapper`).
- L-20 (`code-reviewer`): default dəyərlər həm `@DefaultValue`, həm yaml-da təkrarlanır. Parametrlər yenidən mənimsədilir
  (`archived = false`). `@Schema(name=...)` adları class adlarından fərqlənir. Paging qaydası `PageResponse`-dadır.
- Status:
  - L-10: Düzəldildi (sahibin cavabı) — üzv başqasının loan-u üçün də 404 LOAN_NOT_FOUND alır (GET və return), cavab mövcud olmayan id ilə eynidir.
  - L-11: Düzəldildi (sahibin cavabı) — üzv arxivlənmiş kitabı borrow edəndə 404 BOOK_NOT_FOUND alır (GET kimi),
    librarian 409 BOOK_ARCHIVED alır. Testlər: `LoanServiceTest.anArchivedBookIsNotFoundForAMemberButArchivedForALibrarian`,
    `AdminFeaturesIT.aMemberBorrowingAnArchivedBookGets404LikeOnGetButALibrarianGets409` (əvvəl 409 qaytarırdı).
    README, postman/README və Postman kolleksiyası yeniləndi (yeni sorğu "Member borrows an archived book -> 404";
    köhnə sorğunun adı "Librarian borrows an archived book -> 409" oldu).
  - L-12: Düzəldilmədi — qəbul edilmiş sadə LIKE axtarışı. Bound parametrdir, injection yoxdur.
  - L-13, L-14: Düzəldilmədi — dev default-larıdır, README və compose-da dev-only kimi göstərilib. Prod profili yoxdur.
  - L-15: Düzəldilmədi — layihə yalnız irəli gedən miqrasiya istifadə edir ("never edit, add a new changeset").
  - L-16: Düzəldilmədi — yeni Postman məzmunu bug düzəlişi deyil (scope xaricidir).
  - L-17: Düzəldilmədi — istəyə bağlıdır, bug deyil.
  - L-18: Düzəldilmədi — yalnız dev seed-dir; overdue loan (30 gün) hər halda overdue qalır.
  - L-19: Düzəldilmədi — işləyir. Testlər fərqli zonalı clock ilə yoxlayır, dəyişiklik zövq məsələsi olardı.
  - L-20: Düzəldilmədi — zövq refaktorudur (qadağan). `@Schema(name)` dəyişikliyi OpenAPI müqaviləsini dəyişərdi.

## Faza C: ikinci review (eyni 4 agent, yalnız dəyişmiş fayllar)
Yeni Critical və ya High yoxdur. Kiçik qeydlər bu keçiddə düzəldildi:
- `code-reviewer` (Medium): `SecurityProperties` javadoc-u hələ də "failed logins" deyirdi → "login attempts ... a successful login resets the count".
- `code-reviewer` (Medium): no-transaction testində positive control yox idi → `TransactionalProbe` əlavə edildi.
- `code-reviewer` (Low): sətir uzunluğu, controller import sırası, test javadoc-u, paralel test lambda-sı helper metoda çıxarıldı. 429 mətni "Too many login attempts" oldu.
- `java-reviewer` (Low): eyni anda 5-dən çox düzgün login 429 ala bilər → davranış saxlanıldı, `LoginAttemptLimiter` javadoc-unda yazıldı.
- `security-reviewer` (Low): hücum zamanı scan lock altında işləyir → L-9-a əlavə edildi (Sahibə sual).
- `database-reviewer`: tapıntı yoxdur (lock IT-nin həqiqətən lock-u sübut etdiyini və flaky olmadığını təsdiqlədi).

## Sahibin cavabları
1. **L-11:** üzv üçün arxivlənmiş kitabın borrow-u 404 BOOK_NOT_FOUND olmalıdır, librarian üçün 409 BOOK_ARCHIVED qalır → düzəldildi (yuxarıda).
2. **L-10:** 403 saxlanılır. **L-8, L-9 və Swagger-də error cavablarının olmaması:** qəbul edildi, dəyişiklik yoxdur.

## Sahibin bildirdiyi əlavə bug-lar (review-da tapılmamışdı)

### N-1. Eyni book/member/author-un eyni anda iki dəfə silinməsi 500 verirdi (High)
- Mənbə: sahib (double click ssenarisi). Review agentləri bunu tapmamışdı.
- Fayl: `service/BookService.java`, `service/MemberService.java`, `service/AuthorService.java` (`delete`)
- Sübut: `delete` sətri lock-suz `findById` ilə oxuyurdu. İki sorğu eyni sətri görürdü, birinci commit edəndən sonra
  ikincinin DELETE-i 0 sətrə toxunurdu, Hibernate bunu xəta sayırdı, nəticə 500 INTERNAL_ERROR idi.
- Sübut testi (düzəlişdən əvvəl hər üçü 500 ilə qırmızı idi): `ConcurrentDeleteIT.secondDeleteOfTheSameBookIs404`,
  `secondDeleteOfTheSameMemberIs404`, `secondDeleteOfTheSameAuthorIs404`. Birinci delete-i açıq qalan JDBC transaction
  oynayır, ikinci delete real HTTP sorğusudur. Test deterministikdir (ikinci sorğu lock gözləyənə qədər gözləyir).
- Düzəliş: delete əvvəlcə sətri `findByIdForUpdate` ilə lock edir (qəbul edilmiş pessimistic lock üsulu).
  Author üçün `AuthorRepository.findByIdForUpdate` əlavə edildi. İkinci sorğu birincini gözləyir, sonra sətri tapmır
  və 404 qaytarır. Unit testlərdə delete mock-ları `findByIdForUpdate`-ə keçirildi. `docs/design/transactions.md` və
  README yeniləndi.
- Status: Düzəldildi.

### N-2. Yalnız Unicode boşluqdan ibarət ad/başlıq (`"\u2003"`, `"\u3000"`)
- Mənbə: sahib.
- Yoxlama: əvvəlcə uğursuz olmalı test yazıldı:
  `AdminFeaturesIT.namesMadeOnlyOfUnicodeSpacesAre400` (author create/rename, book create/update, member
  create/update, stock-adjustment reason; `"\u2003"`, `"\u3000"`, `" \u3000\t"`). **Test kod dəyişikliyi olmadan
  yaşıl keçdi**: hər sorğu bir dənə "Boş ola bilməz" səhvi ilə 400 VALIDATION_FAILED aldı, heç nə yazılmadı.
- Səbəb: Hibernate Validator 9.1.5-in `NotBlankValidator`-u `String.isBlank()` çağırır (javap ilə yoxlanıb). Bu da
  `strip()` kimi `Character.isWhitespace` qaydasına əsaslanır. Ona görə `@NotBlank`-dan keçən ad `strip()`-dən sonra
  heç vaxt `""` olmur.
- Status: Bu versiyada təkrarlanmır, kod dəyişikliyi yoxdur. Test regressiya qoruyucusu kimi saxlanıldı (Hibernate
  Validator köhnə `trim()` davranışına qayıtsa və ya `@NotBlank` silinsə, qırmızı olacaq).

## Hazırkı test sayları
`gradlew clean test integrationTest` — test 426, integrationTest 88, hamısı yaşıl.

## Rədd edilmiş (yoxlamadan keçməyən) tapıntılar
- "Enum query parametri (`?status=FOO`) üçün test yoxdur" (`pr-test-analyzer`) — yanlışdır:
  `LoanControllerTest.unknownStatusIsInvalidParameterListingAllowedValues` (sətir 139) bunu yoxlayır.
