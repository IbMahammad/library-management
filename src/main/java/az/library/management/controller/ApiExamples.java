package az.library.management.controller;

/**
 * OpenAPI example payloads, kept as compile-time constants so annotations can reference them. Error examples use
 * the default language (Azerbaijani). The exact strings are part of the documented contract.
 */
public final class ApiExamples {

    private ApiExamples() {
    }

    public static final String PROBLEM_JSON = "application/problem+json";

    // ------------------------------------------------------------------ success
    public static final String BOOK = """
            {"id":1,"title":"Əli və Nino","author":"Qurban Səid","isbn":"978-9952-34-123-4",
             "totalCopies":5,"availableCopies":5,"createdAt":"2026-11-16T08:30:00Z"}""";
    public static final String BOOK_PAGE = """
            {"content":[{"id":1,"title":"Əli və Nino","author":"Qurban Səid","isbn":"978-9952-34-123-4",
             "totalCopies":5,"availableCopies":4,"createdAt":"2026-11-16T08:30:00Z"}],
             "page":0,"size":20,"totalElements":1,"totalPages":1}""";
    public static final String MEMBER = """
            {"id":1,"fullName":"Aysel Məmmədova","email":"aysel@example.az","createdAt":"2026-11-16T08:30:00Z"}""";
    public static final String MEMBER_PAGE = """
            {"content":[{"id":1,"fullName":"Aysel Məmmədova","email":"aysel@example.az",
             "createdAt":"2026-11-16T08:30:00Z"}],"page":0,"size":20,"totalElements":1,"totalPages":1}""";
    public static final String LOAN_ACTIVE = """
            {"id":10,"bookId":1,"memberId":1,"status":"ACTIVE","borrowDate":"2026-11-16","returnDate":null}""";
    public static final String LOAN_RETURNED = """
            {"id":10,"bookId":1,"memberId":1,"status":"RETURNED","borrowDate":"2026-11-16","returnDate":"2026-11-20"}""";
    public static final String LOAN_PAGE = """
            {"content":[{"id":10,"bookId":1,"memberId":1,"status":"ACTIVE","borrowDate":"2026-11-16",
             "returnDate":null}],"page":0,"size":20,"totalElements":1,"totalPages":1}""";

    // ------------------------------------------------------------------ 400
    public static final String BOOK_VALIDATION_FAILED = """
            {"type":"urn:library:error:VALIDATION_FAILED","title":"Bad Request","status":400,
             "detail":"Sorğunun məlumatları yoxlamadan keçmədi","instance":"/api/v1/books","code":"VALIDATION_FAILED",
             "timestamp":"2026-11-16T08:30:00Z",
             "errors":[{"field":"title","message":"Boş ola bilməz"},{"field":"totalCopies","message":"Ən azı 1 olmalıdır"}]}""";
    public static final String MEMBER_VALIDATION_FAILED = """
            {"type":"urn:library:error:VALIDATION_FAILED","title":"Bad Request","status":400,
             "detail":"Sorğunun məlumatları yoxlamadan keçmədi","instance":"/api/v1/members","code":"VALIDATION_FAILED",
             "timestamp":"2026-11-16T08:30:00Z",
             "errors":[{"field":"email","message":"Düzgün e-poçt ünvanı olmalıdır (yalnız ASCII simvolları)"}]}""";
    public static final String LOAN_VALIDATION_FAILED = """
            {"type":"urn:library:error:VALIDATION_FAILED","title":"Bad Request","status":400,
             "detail":"Sorğunun məlumatları yoxlamadan keçmədi","instance":"/api/v1/loans","code":"VALIDATION_FAILED",
             "timestamp":"2026-11-16T08:30:00Z",
             "errors":[{"field":"bookId","message":"Bu sahə mütləqdir"},{"field":"memberId","message":"Müsbət tam ədəd olmalıdır"}]}""";
    public static final String MALFORMED_REQUEST = """
            {"type":"urn:library:error:MALFORMED_REQUEST","title":"Bad Request","status":400,
             "detail":"Sorğunun gövdəsi oxuna bilmədi: JSON formatı səhvdir, naməlum sahə və ya yanlış tipli dəyər var",
             "instance":"/api/v1/books","code":"MALFORMED_REQUEST","timestamp":"2026-11-16T08:30:00Z",
             "errors":[{"field":"availableCopies","message":"Naməlum və ya server tərəfindən təyin olunan sahədir; sorğuda göndərilə bilməz"}]}""";
    public static final String INVALID_PARAMETER = """
            {"type":"urn:library:error:INVALID_PARAMETER","title":"Bad Request","status":400,
             "detail":"Yol və ya sorğu parametri yanlışdır","instance":"/api/v1/books/-1","code":"INVALID_PARAMETER",
             "timestamp":"2026-11-16T08:30:00Z","errors":[{"field":"id","message":"Müsbət tam ədəd olmalıdır"}]}""";
    public static final String INVALID_PAGE_PARAMETER = """
            {"type":"urn:library:error:INVALID_PARAMETER","title":"Bad Request","status":400,
             "detail":"Yol və ya sorğu parametri yanlışdır","instance":"/api/v1/loans","code":"INVALID_PARAMETER",
             "timestamp":"2026-11-16T08:30:00Z","errors":[{"field":"status","message":"İcazə verilən dəyərlər: ACTIVE, RETURNED"}]}""";

    // ------------------------------------------------------------------ 404
    public static final String BOOK_NOT_FOUND = """
            {"type":"urn:library:error:BOOK_NOT_FOUND","title":"Not Found","status":404,"detail":"Kitab tapılmadı",
             "instance":"/api/v1/books/42","code":"BOOK_NOT_FOUND","timestamp":"2026-11-16T08:30:00Z"}""";
    public static final String MEMBER_NOT_FOUND = """
            {"type":"urn:library:error:MEMBER_NOT_FOUND","title":"Not Found","status":404,"detail":"Üzv tapılmadı",
             "instance":"/api/v1/members/42","code":"MEMBER_NOT_FOUND","timestamp":"2026-11-16T08:30:00Z"}""";
    public static final String LOAN_NOT_FOUND = """
            {"type":"urn:library:error:LOAN_NOT_FOUND","title":"Not Found","status":404,
             "detail":"Kitab götürmə qeydi tapılmadı","instance":"/api/v1/loans/42","code":"LOAN_NOT_FOUND",
             "timestamp":"2026-11-16T08:30:00Z"}""";
    public static final String BORROW_BOOK_NOT_FOUND = """
            {"type":"urn:library:error:BOOK_NOT_FOUND","title":"Not Found","status":404,"detail":"Kitab tapılmadı",
             "instance":"/api/v1/loans","code":"BOOK_NOT_FOUND","timestamp":"2026-11-16T08:30:00Z"}""";
    public static final String BORROW_MEMBER_NOT_FOUND = """
            {"type":"urn:library:error:MEMBER_NOT_FOUND","title":"Not Found","status":404,"detail":"Üzv tapılmadı",
             "instance":"/api/v1/loans","code":"MEMBER_NOT_FOUND","timestamp":"2026-11-16T08:30:00Z"}""";

    // ------------------------------------------------------------------ 409
    public static final String BOOK_UNAVAILABLE = """
            {"type":"urn:library:error:BOOK_UNAVAILABLE","title":"Conflict","status":409,
             "detail":"Kitab hal-hazırda mövcud deyil","instance":"/api/v1/loans","code":"BOOK_UNAVAILABLE",
             "timestamp":"2026-11-16T08:30:00Z"}""";
    public static final String LOAN_LIMIT_REACHED = """
            {"type":"urn:library:error:LOAN_LIMIT_REACHED","title":"Conflict","status":409,
             "detail":"Maksimum götürmə limitinə çatmısınız","instance":"/api/v1/loans","code":"LOAN_LIMIT_REACHED",
             "timestamp":"2026-11-16T08:30:00Z"}""";
    public static final String LOAN_ALREADY_RETURNED = """
            {"type":"urn:library:error:LOAN_ALREADY_RETURNED","title":"Conflict","status":409,
             "detail":"Bu kitab artıq qaytarılıb","instance":"/api/v1/loans/10/return","code":"LOAN_ALREADY_RETURNED",
             "timestamp":"2026-11-16T08:30:00Z"}""";
    public static final String MEMBER_EMAIL_ALREADY_EXISTS = """
            {"type":"urn:library:error:MEMBER_EMAIL_ALREADY_EXISTS","title":"Conflict","status":409,
             "detail":"Bu e-poçt ünvanı ilə üzv artıq mövcuddur","instance":"/api/v1/members",
             "code":"MEMBER_EMAIL_ALREADY_EXISTS","timestamp":"2026-11-16T08:30:00Z"}""";
    public static final String BOOK_ISBN_ALREADY_EXISTS = """
            {"type":"urn:library:error:BOOK_ISBN_ALREADY_EXISTS","title":"Conflict","status":409,
             "detail":"Bu ISBN ilə kitab artıq mövcuddur","instance":"/api/v1/books",
             "code":"BOOK_ISBN_ALREADY_EXISTS","timestamp":"2026-11-16T08:30:00Z"}""";

    // ------------------------------------------------------------------ 5xx
    public static final String CONCURRENCY_TIMEOUT = """
            {"type":"urn:library:error:CONCURRENCY_TIMEOUT","title":"Service Unavailable","status":503,
             "detail":"Resurs hazırda başqa əməliyyatla məşğuldur. Bir az sonra yenidən cəhd edin",
             "instance":"/api/v1/loans","code":"CONCURRENCY_TIMEOUT","timestamp":"2026-11-16T08:30:00Z"}""";
    public static final String DATABASE_UNAVAILABLE = """
            {"type":"urn:library:error:DATABASE_UNAVAILABLE","title":"Service Unavailable","status":503,
             "detail":"Verilənlər bazası müvəqqəti olaraq əlçatan deyil. Bir az sonra yenidən cəhd edin",
             "instance":"/api/v1/loans","code":"DATABASE_UNAVAILABLE","timestamp":"2026-11-16T08:30:00Z"}""";
    public static final String INTERNAL_ERROR = """
            {"type":"urn:library:error:INTERNAL_ERROR","title":"Internal Server Error","status":500,
             "detail":"Gözlənilməz server xətası baş verdi","instance":"/api/v1/loans","code":"INTERNAL_ERROR",
             "timestamp":"2026-11-16T08:30:00Z"}""";
}
