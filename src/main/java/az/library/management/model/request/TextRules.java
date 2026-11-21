package az.library.management.model.request;

/** Shared input rules for free-text request fields. */
public final class TextRules {

    /**
     * No ASCII control characters (PostgreSQL rejects NUL with SQLSTATE 22021, which would otherwise be a 500) and no
     * unpaired UTF-16 surrogates (the JDBC driver would silently store them as '?'). Java regex works on code points,
     * so a valid surrogate pair (e.g. an emoji) is one code point and is not matched by {@code \p{Cs}}.
     */
    public static final String SAFE_TEXT = "^[^\\p{Cntrl}\\p{Cs}]*$";

    /**
     * Printable ASCII without whitespace, exactly one '@' (the classes {@code !-?} and {@code A-~} skip 0x40) and a dot
     * in the domain. ASCII-only keeps Java and PostgreSQL lower-casing identical and the length stable.
     */
    public static final String ASCII_EMAIL = "^[!-?A-~]+@[!-?A-~]+\\.[!-?A-~]+$";

    private TextRules() {
    }
}
