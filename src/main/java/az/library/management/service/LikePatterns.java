package az.library.management.service;

import java.util.Locale;

/** Builds the lower-case "contains" pattern used by the search queries ({@code like :text escape '\'}). */
final class LikePatterns {

    private LikePatterns() {
    }

    /** {@code null} (no filter) for a missing or blank query; otherwise {@code %query%} with LIKE wildcards escaped. */
    static String contains(String query) {
        if (query == null || query.isBlank()) {
            return null;
        }
        String escaped = query.strip().toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\") // the escape character itself first
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }
}
