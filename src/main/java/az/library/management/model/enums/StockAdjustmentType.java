package az.library.management.model.enums;

/** Kind of stock change made by the librarian. Stored as text; the database CHECK constraint mirrors these values. */
public enum StockAdjustmentType {
    /** New copies put on the shelf: total and available copies both go up. */
    ADD,
    /** Copies on the shelf taken out of the collection (damaged, lost on the shelf, discarded): both go down. */
    WITHDRAW
}
