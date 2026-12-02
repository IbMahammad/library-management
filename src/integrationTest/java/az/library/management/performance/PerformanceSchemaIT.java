package az.library.management.performance;

import az.library.management.support.AbstractAcceptanceIT;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The changeset 008-performance-indexes.yaml ran: the pg_trgm extension and its four indexes exist as intended. */
class PerformanceSchemaIT extends AbstractAcceptanceIT {

    private String indexDefinition(String indexName) {
        return db.queryStrings("SELECT indexdef FROM pg_indexes WHERE indexname = ?", indexName).getFirst();
    }

    @Test
    void trigramExtensionAndPerformanceIndexesExist() {
        assertThat(db.queryLong("SELECT count(*) FROM pg_extension WHERE extname = 'pg_trgm'")).isOne();

        assertThat(indexDefinition("ix_loan_status_id")).contains("ON public.loan USING btree (status, id)");
        assertThat(indexDefinition("ix_author_full_name_trgm"))
                .contains("ON public.author USING gin", "lower((full_name)::text) gin_trgm_ops");
        assertThat(indexDefinition("ix_member_full_name_trgm"))
                .contains("ON public.member USING gin", "lower((full_name)::text) gin_trgm_ops");
        assertThat(indexDefinition("ix_member_email_trgm"))
                .contains("ON public.member USING gin", "lower((email)::text) gin_trgm_ops");
    }
}
