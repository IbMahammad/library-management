package az.library.management.model.enums;

/** Server-owned loan lifecycle. Stored as text; the database CHECK constraint mirrors these values. */
public enum LoanStatus {
    ACTIVE,
    RETURNED
}
