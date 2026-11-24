package az.library.management.schema;

import az.library.management.model.entity.BooksEntity;
import az.library.management.model.entity.LoansEntity;
import az.library.management.model.enums.LoanStatus;
import az.library.management.model.entity.MembersEntity;
import az.library.management.model.entity.StockAdjustmentsEntity;
import az.library.management.model.enums.StockAdjustmentType;
import az.library.management.repository.BooksRepository;
import az.library.management.model.projection.BookLockView;
import az.library.management.model.projection.LoanLockView;
import az.library.management.repository.LoansRepository;
import az.library.management.repository.MembersRepository;
import az.library.management.repository.StockAdjustmentsRepository;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import liquibase.Scope;
import liquibase.command.CommandScope;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.hibernate.Hibernate;
import org.hibernate.SessionFactory;
import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * Throwaway schema/mapping verification owned by the database work stream. Runs against an EMBEDDED NATIVE
 * PostgreSQL 18 process (zonky), no Docker. Self-contained on purpose: no shared test base classes.
 *
 * <p>Proves: Liquibase applies (and rolls back) cleanly, {@code ddl-auto=validate} passes, column types/lengths/
 * nullability match the entities, every constraint and index is explicitly named, every repository method works and
 * maps PostgreSQL types correctly, and every CHECK / FK / unique backstop rejects what it must.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SchemaMappingIT {

    private static final String CHANGELOG = "db/changelog/db.changelog-master.yaml";
    private static final Instant NOW = Instant.parse("2026-11-16T08:00:00Z");
    private static final LocalDate TODAY = LocalDate.parse("2026-11-16");
    private static final AtomicInteger SEQ = new AtomicInteger();

    private static EmbeddedPostgres postgres;

    @Autowired
    private BooksRepository bookRepository;
    @Autowired
    private MembersRepository memberRepository;
    @Autowired
    private LoansRepository loanRepository;
    @Autowired
    private StockAdjustmentsRepository adjustmentRepository;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private EntityManagerFactory entityManagerFactory;
    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeAll
    static void startPostgres() throws Exception {
        System.setProperty("liquibase.analytics.enabled", "false");
        postgres = EmbeddedPostgres.builder().start();
    }

    @AfterAll
    static void stopPostgres() throws Exception {
        if (postgres != null) {
            postgres.close();
        }
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> postgres.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "");
        registry.add("spring.jpa.properties.hibernate.generate_statistics", () -> "true");
        registry.add("logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener", () -> "WARN");
    }

    // ------------------------------------------------------------------------------------------------ schema shape

    @Test
    void liquibaseAppliedEveryChangesetInOrder() {
        List<String> ids = jdbc.queryForList(
                "SELECT author || ':' || id FROM databasechangelog ORDER BY orderexecuted", String.class);
        assertThat(ids).containsExactly(
                "library:001-create-table-book",
                "library:002-create-table-member",
                "library:003-create-table-loan",
                "library:004-create-index-loan-member-active-slot",
                "library:005-create-index-loan-member-id-id",
                "library:006-create-index-loan-book-id",
                "library:007-add-book-archived",
                "library:008-add-member-active",
                "library:009-allow-zero-total-copies",
                "library:010-create-table-book-stock-adjustment");
        assertThat(jdbc.queryForObject("SHOW server_version", String.class)).startsWith("18.");
    }

    /**
     * The V1-V4 files were renamed to the V&lt;n&gt;__ convention; each changeset pins logicalFilePath to its ORIGINAL path,
     * which is part of the identity already stored in existing databases. A changed filename here means an existing
     * database would re-run (and fail) these changesets.
     */
    @Test
    void changesetIdentityKeepsTheOriginalFilePaths() {
        List<String> identities = jdbc.queryForList(
                "SELECT filename || '::' || id FROM databasechangelog ORDER BY orderexecuted", String.class);
        assertThat(identities).containsExactly(
                "db/changelog/changes/001-book.sql::001-create-table-book",
                "db/changelog/changes/002-member.sql::002-create-table-member",
                "db/changelog/changes/003-loan.sql::003-create-table-loan",
                "db/changelog/changes/003-loan.sql::004-create-index-loan-member-active-slot",
                "db/changelog/changes/003-loan.sql::005-create-index-loan-member-id-id",
                "db/changelog/changes/003-loan.sql::006-create-index-loan-book-id",
                // V5+ use their physical path (no logicalFilePath).
                "db/changelog/changes/V5__add_admin_features.yaml::007-add-book-archived",
                "db/changelog/changes/V5__add_admin_features.yaml::008-add-member-active",
                "db/changelog/changes/V5__add_admin_features.yaml::009-allow-zero-total-copies",
                "db/changelog/changes/V5__add_admin_features.yaml::010-create-table-book-stock-adjustment");
    }

    @Test
    void columnsMatchEntityMappingsExactly() {
        // ddl-auto=validate checks tables/columns/types only, not lengths or nullability, so assert those here.
        List<String> columns = jdbc.queryForList("""
                SELECT table_name || '.' || column_name || ' ' || data_type
                       || coalesce('(' || character_maximum_length || ')', '')
                       || CASE WHEN is_nullable = 'NO' THEN ' not null' ELSE ' null' END
                       || coalesce(' identity ' || identity_generation, '')
                FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name IN ('book', 'member', 'loan', 'book_stock_adjustment')
                ORDER BY table_name, ordinal_position
                """, String.class);
        assertThat(columns).containsExactly(
                "book.id bigint not null identity ALWAYS",
                "book.title character varying(255) not null",
                "book.author character varying(255) not null",
                "book.isbn character varying(17) null",
                "book.total_copies integer not null",
                "book.available_copies integer not null",
                "book.created_at timestamp with time zone not null",
                "book.archived boolean not null",
                "book_stock_adjustment.id bigint not null identity ALWAYS",
                "book_stock_adjustment.book_id bigint not null",
                "book_stock_adjustment.type character varying(16) not null",
                "book_stock_adjustment.copies integer not null",
                "book_stock_adjustment.reason character varying(500) not null",
                "book_stock_adjustment.total_copies_after integer not null",
                "book_stock_adjustment.available_copies_after integer not null",
                "book_stock_adjustment.created_at timestamp with time zone not null",
                "loan.id bigint not null identity ALWAYS",
                "loan.book_id bigint not null",
                "loan.member_id bigint not null",
                "loan.status character varying(16) not null",
                "loan.active_slot smallint not null",
                "loan.borrow_date date not null",
                "loan.return_date date null",
                "loan.created_at timestamp with time zone not null",
                "member.id bigint not null identity ALWAYS",
                "member.full_name character varying(255) not null",
                "member.email character varying(254) not null",
                "member.created_at timestamp with time zone not null",
                "member.active boolean not null");
    }

    @Test
    void newFlagsHaveDefaultsSoExistingRowsAndPlainInsertsStayValid() {
        assertThat(jdbc.queryForList("""
                SELECT table_name || '.' || column_name || ' default ' || column_default
                FROM information_schema.columns
                WHERE table_schema = 'public' AND column_name IN ('archived', 'active')
                ORDER BY table_name
                """, String.class)).containsExactly("book.archived default false", "member.active default true");
        long bookId = newBook(1, 1);
        long memberId = newMember();
        assertThat(jdbc.queryForObject("SELECT archived FROM book WHERE id = ?", Boolean.class, bookId)).isFalse();
        assertThat(jdbc.queryForObject("SELECT active FROM member WHERE id = ?", Boolean.class, memberId)).isTrue();
    }

    @Test
    void everyConstraintAndIndexIsExplicitlyNamed() {
        // contype 'n' = NOT NULL constraints, catalogued since PostgreSQL 18 with generated names; excluded here.
        List<String> constraints = jdbc.queryForList("""
                SELECT conrelid::regclass || ' ' || contype::text || ' ' || conname
                FROM pg_constraint
                WHERE conrelid IN ('book'::regclass, 'member'::regclass, 'loan'::regclass,
                                   'book_stock_adjustment'::regclass) AND contype <> 'n'
                ORDER BY 1
                """, String.class);
        assertThat(constraints).containsExactlyInAnyOrder(
                "book p pk_book",
                "book u uq_book_isbn",
                "book c ck_book_total_copies_non_negative",
                "book c ck_book_available_copies_non_negative",
                "book c ck_book_available_copies_le_total",
                "member p pk_member",
                "member u uq_member_email",
                "member c ck_member_email_lower_case",
                "loan p pk_loan",
                "loan f fk_loan_book",
                "loan f fk_loan_member",
                "loan c ck_loan_status",
                "loan c ck_loan_active_slot_range",
                "loan c ck_loan_status_return_date",
                "book_stock_adjustment p pk_book_stock_adjustment",
                "book_stock_adjustment f fk_book_stock_adjustment_book",
                "book_stock_adjustment c ck_book_stock_adjustment_type",
                "book_stock_adjustment c ck_book_stock_adjustment_copies",
                "book_stock_adjustment c ck_book_stock_adjustment_after");

        List<String> indexes = jdbc.queryForList("""
                SELECT tablename || ' ' || indexdef FROM pg_indexes
                WHERE schemaname = 'public' AND tablename IN ('book', 'member', 'loan', 'book_stock_adjustment')
                """, String.class);
        assertThat(indexes).containsExactlyInAnyOrder(
                "book CREATE UNIQUE INDEX pk_book ON public.book USING btree (id)",
                "book CREATE UNIQUE INDEX uq_book_isbn ON public.book USING btree (isbn)",
                "member CREATE UNIQUE INDEX pk_member ON public.member USING btree (id)",
                "member CREATE UNIQUE INDEX uq_member_email ON public.member USING btree (email)",
                "loan CREATE UNIQUE INDEX pk_loan ON public.loan USING btree (id)",
                "loan CREATE UNIQUE INDEX uq_loan_member_active_slot ON public.loan USING btree (member_id, active_slot)"
                        + " WHERE ((status)::text = 'ACTIVE'::text)",
                "loan CREATE INDEX ix_loan_member_id_id ON public.loan USING btree (member_id, id)",
                "loan CREATE INDEX ix_loan_book_id ON public.loan USING btree (book_id)",
                "book_stock_adjustment CREATE UNIQUE INDEX pk_book_stock_adjustment ON public.book_stock_adjustment"
                        + " USING btree (id)",
                "book_stock_adjustment CREATE INDEX ix_book_stock_adjustment_book_id_id ON public.book_stock_adjustment"
                        + " USING btree (book_id, id)");

        Map<String, Object> fkActions = jdbc.queryForMap("""
                SELECT string_agg(DISTINCT confupdtype::text, ',') AS upd, string_agg(DISTINCT confdeltype::text, ',') AS del
                FROM pg_constraint
                WHERE conrelid IN ('loan'::regclass, 'book_stock_adjustment'::regclass) AND contype = 'f'
                """);
        assertThat(fkActions).containsEntry("upd", "r").containsEntry("del", "r"); // r = RESTRICT
    }

    @Test
    void everyForeignKeyColumnLeadsAnIndex() {
        List<String> unindexed = jdbc.queryForList("""
                SELECT c.conname FROM pg_constraint c
                WHERE c.contype = 'f' AND c.conrelid IN ('book'::regclass, 'member'::regclass, 'loan'::regclass,
                                                         'book_stock_adjustment'::regclass)
                  AND NOT EXISTS (SELECT 1 FROM pg_index i
                                  WHERE i.indrelid = c.conrelid AND i.indpred IS NULL AND i.indkey[0] = c.conkey[1])
                """, String.class);
        assertThat(unindexed).isEmpty();
    }

    @Test
    void indexesServeTheirQueries() {
        assertThat(plan("""
                SELECT CAST(active_slot AS integer) FROM loan
                WHERE member_id = 42 AND status = 'ACTIVE'""")).contains("uq_loan_member_active_slot");
        assertThat(plan("SELECT id FROM loan WHERE member_id = 42 ORDER BY id LIMIT 20"))
                .contains("ix_loan_member_id_id").doesNotContain("Sort");
        assertThat(plan("SELECT id FROM loan WHERE member_id = 42 AND status = 'ACTIVE' ORDER BY id LIMIT 20"))
                .containsAnyOf("uq_loan_member_active_slot", "ix_loan_member_id_id");
        assertThat(plan("SELECT 1 FROM loan WHERE book_id = 42")).contains("ix_loan_book_id");
        assertThat(plan("SELECT 1 FROM book WHERE isbn = 'X' LIMIT 1")).contains("uq_book_isbn");
        assertThat(plan("SELECT 1 FROM member WHERE email = 'x@y.z' LIMIT 1")).contains("uq_member_email");
        // GET /books/{id}/stock-adjustments (book_id = ? ORDER BY id, paged): ordered index scan, no sort.
        assertThat(plan("SELECT id FROM book_stock_adjustment WHERE book_id = 42 ORDER BY id LIMIT 20"))
                .contains("ix_book_stock_adjustment_book_id_id").doesNotContain("Sort");
        // existsByBookId and the FK RESTRICT check on DELETE FROM book.
        assertThat(plan("SELECT 1 FROM book_stock_adjustment WHERE book_id = 42 LIMIT 1"))
                .contains("ix_book_stock_adjustment_book_id_id");
    }

    @Test
    void liquibaseRollbackStatementsUndoEverythingAndUpdateReapplies() throws Exception {
        try (Connection admin = postgres.getPostgresDatabase().getConnection()) {
            admin.createStatement().execute("CREATE DATABASE rollback_check");
        }
        DataSource scratch = postgres.getDatabase("postgres", "rollback_check");
        try (Connection connection = scratch.getConnection()) {
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            Scope.child(Scope.Attr.resourceAccessor.name(), new ClassLoaderResourceAccessor(), () -> {
                liquibase("update", database, Map.of());
                assertThat(tableCount(connection)).isEqualTo(4);
                assertThat(columnExists(connection, "book", "archived")).isTrue();
                // Rolling back only V5 restores the V1-V4 shape (including the old total_copies >= 1 rule).
                liquibase("rollbackCount", database, Map.of("count", 4));
                assertThat(tableCount(connection)).isEqualTo(3);
                assertThat(columnExists(connection, "book", "archived")).isFalse();
                assertThat(columnExists(connection, "member", "active")).isFalse();
                assertThat(constraintNames(connection, "book")).contains("ck_book_total_copies_positive")
                        .doesNotContain("ck_book_total_copies_non_negative");
                liquibase("update", database, Map.of());
                assertThat(tableCount(connection)).isEqualTo(4);
                liquibase("rollbackCount", database, Map.of("count", 10));
                assertThat(tableCount(connection)).isZero();
                liquibase("update", database, Map.of());
                assertThat(tableCount(connection)).isEqualTo(4);
                assertThat(constraintNames(connection, "book")).contains("ck_book_total_copies_non_negative")
                        .doesNotContain("ck_book_total_copies_positive");
            });
        }
    }

    // ------------------------------------------------------------------------------------------ BooksRepository

    @Test
    void bookRepositoryMethods() {
        String isbn = "978-" + SEQ.incrementAndGet();
        BooksEntity saved = tx(() -> bookRepository.saveAndFlush(new BooksEntity("Title", "Author", isbn, 5, NOW)));
        long id = saved.getId();
        assertThat(saved.getAvailableCopies()).isEqualTo(5);
        assertThat(tx(() -> bookRepository.existsByIsbn(isbn))).isTrue();
        assertThat(tx(() -> bookRepository.existsByIsbn(isbn + "-nope"))).isFalse();

        BooksEntity reloaded = tx(() -> bookRepository.findById(id)).orElseThrow();
        assertThat(reloaded.getCreatedAt()).isEqualTo(NOW);
        assertThat(reloaded.getTitle()).isEqualTo("Title");
        assertThat(reloaded.getIsbn()).isEqualTo(isbn);

        jdbc.update("UPDATE book SET available_copies = 2 WHERE id = ?", id); // available != total
        BookLockView locked = tx(() -> bookRepository.lockById(id)).orElseThrow();
        assertThat(locked.getAvailableCopies()).isEqualTo(2);
        assertThat(locked.getTotalCopies()).isEqualTo(5);
        assertThat(locked.isArchived()).isFalse();
        assertThat(tx(() -> bookRepository.lockById(Long.MAX_VALUE))).isEmpty();
        jdbc.update("UPDATE book SET archived = true WHERE id = ?", id);
        BookLockView archived = tx(() -> bookRepository.lockById(id)).orElseThrow();
        assertThat(archived.isArchived()).as("projection maps archived").isTrue();
        assertThat(archived.getAvailableCopies()).isEqualTo(2);
        assertThat(archived.getTotalCopies()).isEqualTo(5);
        jdbc.update("UPDATE book SET archived = false WHERE id = ?", id);
        assertThat(tx(() -> bookRepository.existsByIsbnAndIdNot(isbn, id))).as("own row excluded").isFalse();
        assertThat(tx(() -> bookRepository.existsByIsbnAndIdNot(isbn, id + 1_000_000))).isTrue();

        assertThat(tx(() -> bookRepository.decrementAvailableCopies(id))).isEqualTo(1);
        assertThat(tx(() -> bookRepository.decrementAvailableCopies(id))).isEqualTo(1);
        assertThat(tx(() -> bookRepository.decrementAvailableCopies(id))).as("guard at 0").isZero();
        assertThat(available(id)).isZero();
        for (int i = 0; i < 5; i++) {
            assertThat(tx(() -> bookRepository.incrementAvailableCopies(id))).isEqualTo(1);
        }
        assertThat(tx(() -> bookRepository.incrementAvailableCopies(id))).as("guard at total").isZero();
        assertThat(available(id)).isEqualTo(5);
        assertThat(tx(() -> bookRepository.decrementAvailableCopies(Long.MAX_VALUE))).isZero();
        assertThat(tx(() -> bookRepository.incrementAvailableCopies(Long.MAX_VALUE))).isZero();

        Page<BooksEntity> page = tx(() -> bookRepository.findAll(PageRequest.of(0, 1, Sort.by("id"))));
        assertThat(page.getTotalElements()).isPositive();
    }

    @Test
    void lockQueriesLeaveNoStaleManagedEntity() {
        long id = tx(() -> bookRepository.saveAndFlush(new BooksEntity("T", "A", null, 3, NOW)).getId());
        int availableAfter = tx(() -> {
            BooksEntity managed = bookRepository.findById(id).orElseThrow(); // managed instance says 3
            bookRepository.decrementAvailableCopies(id);              // clearAutomatically detaches it
            assertThat(entityManager.contains(managed)).isFalse();
            return bookRepository.findById(id).orElseThrow().getAvailableCopies();
        });
        assertThat(availableAfter).isEqualTo(2);
    }

    @Test
    void dirtyCheckingNeverWritesStockOrLoanState() {
        long bookId = tx(() -> bookRepository.saveAndFlush(new BooksEntity("Before", "A", null, 5, NOW)).getId());
        long memberId = newMember();
        long loanId = insertLoan(bookId, memberId, "ACTIVE", 1, TODAY, null);
        tx(() -> {
            BooksEntity book = bookRepository.findById(bookId).orElseThrow();
            ReflectionTestUtils.setField(book, "title", "After"); // control: updatable column IS written
            ReflectionTestUtils.setField(book, "availableCopies", 0);
            ReflectionTestUtils.setField(book, "totalCopies", 99);
            ReflectionTestUtils.setField(book, "archived", true);
            LoansEntity loan = loanRepository.findById(loanId).orElseThrow();
            ReflectionTestUtils.setField(loan, "status", LoanStatus.RETURNED);
            ReflectionTestUtils.setField(loan, "returnDate", TODAY);
            ReflectionTestUtils.setField(loan, "activeSlot", (short) 2);
            entityManager.flush();
            return null;
        });
        assertThat(jdbc.queryForMap("SELECT title, total_copies, available_copies, archived FROM book WHERE id = ?", bookId))
                .containsEntry("title", "After").containsEntry("total_copies", 5).containsEntry("available_copies", 5)
                .containsEntry("archived", false);
        assertThat(jdbc.queryForMap("SELECT status, return_date, active_slot FROM loan WHERE id = ?", loanId))
                .containsEntry("status", "ACTIVE").containsEntry("return_date", null)
                .containsEntry("active_slot", 1); // pgjdbc returns int2 as Integer
    }

    @Test
    void duplicateIsbnIsReportedAsUqBookIsbnAndNullIsbnsMayRepeat() {
        String isbn = "ISBN-" + SEQ.incrementAndGet();
        tx(() -> bookRepository.saveAndFlush(new BooksEntity("A", "B", isbn, 1, NOW)));
        Throwable thrown = catchThrowable(() -> tx(() -> bookRepository.saveAndFlush(new BooksEntity("C", "D", isbn, 1, NOW))));
        assertHibernateConstraint(thrown, "uq_book_isbn");

        tx(() -> bookRepository.saveAndFlush(new BooksEntity("N1", "B", null, 1, NOW)));
        tx(() -> bookRepository.saveAndFlush(new BooksEntity("N2", "B", null, 1, NOW)));
    }

    @Test
    void changeDetailsWritesOnlyMetadataAndCanRemoveTheIsbn() {
        String isbn = "111-" + SEQ.incrementAndGet();
        long id = tx(() -> bookRepository.saveAndFlush(new BooksEntity("Old", "Old A", isbn, 4, NOW)).getId());
        jdbc.update("UPDATE book SET available_copies = 1, archived = true WHERE id = ?", id);
        tx(() -> {
            BooksEntity book = bookRepository.findById(id).orElseThrow();
            book.changeDetails("New", "New A", null);
            return bookRepository.saveAndFlush(book);
        });
        assertThat(jdbc.queryForMap("SELECT title, author, isbn, total_copies, available_copies, archived "
                + "FROM book WHERE id = ?", id))
                .containsEntry("title", "New").containsEntry("author", "New A").containsEntry("isbn", null)
                .containsEntry("total_copies", 4).containsEntry("available_copies", 1).containsEntry("archived", true);
    }

    @Test
    void setArchivedReportsRowCountsAndIsIdempotent() {
        long id = newBook(2, 2);
        assertThat(tx(() -> bookRepository.setArchived(id, true))).isEqualTo(1);
        assertThat(tx(() -> bookRepository.setArchived(id, true))).as("repeat still matches the row").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT archived FROM book WHERE id = ?", Boolean.class, id)).isTrue();
        assertThat(tx(() -> bookRepository.lockById(id)).orElseThrow().isArchived()).isTrue();
        assertThat(tx(() -> bookRepository.setArchived(id, false))).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT archived FROM book WHERE id = ?", Boolean.class, id)).isFalse();
        assertThat(tx(() -> bookRepository.setArchived(Long.MAX_VALUE, true))).isZero();
    }

    @Test
    void addAndWithdrawCopiesChangeBothColumnsUnderTheirGuards() {
        long id = newBook(5, 3); // 2 copies on loan
        assertThat(tx(() -> bookRepository.addCopies(id, 4, 10))).isEqualTo(1);
        assertThat(stock(id)).containsExactly(9, 7);
        assertThat(tx(() -> bookRepository.addCopies(id, 2, 10))).as("total would be 11 > 10").isZero();
        assertThat(tx(() -> bookRepository.addCopies(id, 1, 10))).as("exactly the cap").isEqualTo(1);
        assertThat(stock(id)).containsExactly(10, 8);

        assertThat(tx(() -> bookRepository.withdrawCopies(id, 9))).as("only 8 on the shelf").isZero();
        assertThat(stock(id)).containsExactly(10, 8);
        assertThat(tx(() -> bookRepository.withdrawCopies(id, 8))).isEqualTo(1);
        assertThat(stock(id)).as("borrowed copies stay").containsExactly(2, 0);
        assertThat(tx(() -> bookRepository.withdrawCopies(id, 1))).isZero();

        long empty = newBook(1, 1);
        assertThat(tx(() -> bookRepository.withdrawCopies(empty, 1))).as("may reach zero copies").isEqualTo(1);
        assertThat(stock(empty)).containsExactly(0, 0);

        assertThat(tx(() -> bookRepository.addCopies(Long.MAX_VALUE, 1, 10))).isZero();
        assertThat(tx(() -> bookRepository.withdrawCopies(Long.MAX_VALUE, 1))).isZero();
    }

    @Test
    void deleteBookReportsRowCountsAndIsRestrictedByHistory() {
        long plain = newBook(1, 1);
        assertThat(tx(() -> bookRepository.deleteBook(plain))).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book WHERE id = ?", Long.class, plain)).isZero();
        assertThat(tx(() -> bookRepository.deleteBook(plain))).as("already gone").isZero();

        long withLoan = newBook(1, 1);
        insertLoan(withLoan, newMember(), "RETURNED", 1, TODAY, TODAY);
        assertRejected("fk_loan_book", "23001", () -> tx(() -> bookRepository.deleteBook(withLoan)));

        long withAdjustment = newBook(2, 2);
        insertAdjustment(withAdjustment, "ADD", 1, 3, 3);
        assertRejected("fk_book_stock_adjustment_book", "23001", () -> tx(() -> bookRepository.deleteBook(withAdjustment)));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM book WHERE id IN (?, ?)", Long.class, withLoan, withAdjustment))
                .isEqualTo(2);
    }

    /**
     * The services turn an FK RESTRICT violation on delete into 409 *_HAS_HISTORY by its SQLSTATE
     * ({@code ConstraintViolations.isReferencedRowViolation}): RESTRICT reports 23001, for which Hibernate 7.4 extracts no
     * constraint name, so matching by name would silently turn the backstop into a 500. This pins what the real
     * translated exception carries.
     */
    @Test
    void restrictViolationOnDeleteCarriesTheSqlStateTheServicesMatch() {
        long book = newBook(1, 1);
        long member = newMember();
        insertLoan(book, member, "RETURNED", 1, TODAY, TODAY);
        long bookWithAdjustment = newBook(2, 2);
        insertAdjustment(bookWithAdjustment, "ADD", 1, 3, 3);

        assertRestrictViolation(catchThrowable(() -> tx(() -> bookRepository.deleteBook(book))));
        assertRestrictViolation(catchThrowable(() -> tx(() -> bookRepository.deleteBook(bookWithAdjustment))));
        assertRestrictViolation(catchThrowable(() -> tx(() -> memberRepository.deleteMember(member))));
    }

    @Test
    void bookSearchMatchesTitleAuthorAndHyphenFreeIsbnWithEscapedWildcards() {
        String token = "zq" + SEQ.incrementAndGet() + "k";
        int n = SEQ.incrementAndGet();
        String isbn = "555-" + n + "-77";
        long percent = insertBook(token.toUpperCase() + " 50% off", "Writer", null, false);
        long noPercent = insertBook(token + " 500 off", "Writer", null, false);
        long underscore = insertBook(token + " a_b", "Writer", null, false);
        long noUnderscore = insertBook(token + " axb", "Writer", null, false);
        long byAuthor = insertBook("Untitled", token + "-author", null, false);
        long byIsbn = insertBook("Numbered", "Writer", isbn, false);
        long archived = insertBook(token + " archived", "Writer", null, true);

        assertThat(searchBooks(like(token + " 50%"), null, null)).containsExactly(percent);
        assertThat(searchBooks(like(token + " a_b"), null, null)).containsExactly(underscore);
        assertThat(searchBooks(like(token.toUpperCase()), null, null))
                .containsExactly(percent, noPercent, underscore, noUnderscore, byAuthor, archived);
        assertThat(searchBooks(like(token + "-AUTHOR"), null, null)).containsExactly(byAuthor);
        // ISBN: both the stored value and the query are compared without hyphens.
        assertThat(searchBooks(like("5-" + n + "-7"), like("5" + n + "7"), null)).containsExactly(byIsbn);
        assertThat(searchBooks(like("555" + n + "77"), like("555" + n + "77"), null)).containsExactly(byIsbn);
        // Archived filter, alone and combined with text.
        assertThat(searchBooks(like(token), like(token), true)).containsExactly(archived);
        assertThat(searchBooks(like(token), like(token), false))
                .containsExactly(percent, noPercent, underscore, noUnderscore, byAuthor);
        assertThat(searchBooks(null, null, true)).contains(archived).doesNotContain(percent, byIsbn);
        assertThat(searchBooks(null, null, null)).contains(archived, percent, byIsbn);
        assertThat(tx(() -> bookRepository.search(like(token), like(token), null, PageRequest.of(0, 2, Sort.by("id"))))
                .getTotalElements()).as("count query").isEqualTo(6);
    }

    // ---------------------------------------------------------------------------------------- MembersRepository

    @Test
    void memberRepositoryMethods() {
        String email = "member" + SEQ.incrementAndGet() + "@example.test";
        MembersEntity saved = tx(() -> memberRepository.saveAndFlush(new MembersEntity("Full Name", email, NOW)));
        long id = saved.getId();
        assertThat(tx(() -> memberRepository.existsByEmail(email))).isTrue();
        assertThat(tx(() -> memberRepository.existsByEmail("nobody@example.test"))).isFalse();

        Optional<Boolean> locked = tx(() -> memberRepository.lockById(id));
        assertThat(locked).contains(true);
        assertThat(tx(() -> memberRepository.lockById(Long.MAX_VALUE))).isEmpty();

        MembersEntity reloaded = tx(() -> memberRepository.findById(id)).orElseThrow();
        assertThat(reloaded.getFullName()).isEqualTo("Full Name");
        assertThat(reloaded.getCreatedAt()).isEqualTo(NOW);
        assertThat(reloaded.isActive()).isTrue();
        assertThat(tx(() -> memberRepository.existsByEmailAndIdNot(email, id))).as("own row excluded").isFalse();
        assertThat(tx(() -> memberRepository.existsByEmailAndIdNot(email, id + 1_000_000))).isTrue();
    }

    @Test
    void memberLockReturnsTheActiveFlagAndSetActiveReportsRowCounts() {
        long id = newMember();
        assertThat(tx(() -> memberRepository.setActive(id, false))).isEqualTo(1);
        assertThat(tx(() -> memberRepository.setActive(id, false))).as("repeat still matches the row").isEqualTo(1);
        assertThat(tx(() -> memberRepository.lockById(id))).as("inactive member").contains(false);
        assertThat(tx(() -> memberRepository.findById(id)).orElseThrow().isActive()).isFalse();
        assertThat(tx(() -> memberRepository.setActive(id, true))).isEqualTo(1);
        assertThat(tx(() -> memberRepository.lockById(id))).contains(true);
        assertThat(tx(() -> memberRepository.setActive(Long.MAX_VALUE, false))).isZero();
    }

    @Test
    void dirtyCheckingNeverWritesTheActiveFlag() {
        long id = newMember();
        tx(() -> {
            MembersEntity member = memberRepository.findById(id).orElseThrow();
            member.changeDetails("Renamed", "renamed" + SEQ.incrementAndGet() + "@example.test");
            ReflectionTestUtils.setField(member, "active", false);
            entityManager.flush();
            return null;
        });
        assertThat(jdbc.queryForMap("SELECT full_name, active FROM member WHERE id = ?", id))
                .containsEntry("full_name", "Renamed").containsEntry("active", true);
    }

    @Test
    void deleteMemberReportsRowCountsAndIsRestrictedByLoans() {
        long plain = newMember();
        assertThat(tx(() -> memberRepository.deleteMember(plain))).isEqualTo(1);
        assertThat(tx(() -> memberRepository.deleteMember(plain))).as("already gone").isZero();
        long withLoan = newMember();
        insertLoan(newBook(1, 1), withLoan, "RETURNED", 1, TODAY, TODAY);
        assertRejected("fk_loan_member", "23001", () -> tx(() -> memberRepository.deleteMember(withLoan)));
        assertThat(tx(() -> loanRepository.existsByMemberId(withLoan))).isTrue();
        assertThat(tx(() -> loanRepository.existsByMemberId(plain))).isFalse();
    }

    @Test
    void memberSearchMatchesNameAndEmailCaseInsensitivelyWithEscapedWildcards() {
        String token = "mq" + SEQ.incrementAndGet() + "k";
        long byName = insertMember(token.toUpperCase() + " 50% Name", "a" + token + "@example.test", true);
        long noPercent = insertMember(token + " 500 Name", "b" + token + "@example.test", true);
        long underscore = insertMember("Plain", "x_" + token + "@example.test", true);
        long noUnderscore = insertMember("Plain", "xy" + token + "@example.test", true);
        long inactive = insertMember(token + " gone", "c" + token + "@example.test", false);

        assertThat(searchMembers(like(token + " 50%"), null)).containsExactly(byName);
        assertThat(searchMembers(like("x_" + token), null)).containsExactly(underscore);
        assertThat(searchMembers(like(token), null))
                .containsExactly(byName, noPercent, underscore, noUnderscore, inactive);
        assertThat(searchMembers(like(token), false)).containsExactly(inactive);
        assertThat(searchMembers(like(token), true)).containsExactly(byName, noPercent, underscore, noUnderscore);
        assertThat(searchMembers(null, false)).contains(inactive).doesNotContain(byName);
    }

    // ------------------------------------------------------------------------------ StockAdjustmentsRepository

    /** The history page maps getBook().getId() only: the book proxy stays uninitialised (no N+1). */
    @Test
    void stockAdjustmentHistoryPageLoadsNoBooks() {
        long book = newBook(10, 10);
        for (int i = 0; i < 4; i++) {
            insertAdjustment(book, "ADD", 1, 11 + i, 11 + i);
        }
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        List<Long> bookIds = tx(() -> {
            Page<StockAdjustmentsEntity> page = adjustmentRepository.findByBookId(book, PageRequest.of(0, 3, Sort.by("id")));
            assertThat(page.getContent()).allSatisfy(a -> assertThat(Hibernate.isInitialized(a.getBook())).isFalse());
            return page.getContent().stream().map(a -> a.getBook().getId()).toList();
        });
        assertThat(bookIds).containsOnly(book).hasSize(3);
        assertThat(statistics.getPrepareStatementCount()).as("select + count only").isEqualTo(2);
        assertThat(statistics.getEntityLoadCount()).as("only the 3 adjustments are loaded").isEqualTo(3);
    }

    @Test
    void stockAdjustmentRepositoryMapsEveryColumnAndPagesByBookInIdOrder() {
        long book = newBook(5, 5);
        long other = newBook(5, 5);
        assertThat(tx(() -> adjustmentRepository.existsByBookId(book))).isFalse();
        StockAdjustmentsEntity first = tx(() -> adjustmentRepository.saveAndFlush(new StockAdjustmentsEntity(
                bookRepository.getReferenceById(book), StockAdjustmentType.WITHDRAW, 2, "Damaged", 3, 3, NOW)));
        long second = insertAdjustment(book, "ADD", 4, 7, 7);
        insertAdjustment(other, "ADD", 1, 6, 6);
        long third = insertAdjustment(book, "WITHDRAW", 1, 6, 6);

        assertThat(tx(() -> adjustmentRepository.existsByBookId(book))).isTrue();
        StockAdjustmentsEntity reloaded = tx(() -> adjustmentRepository.findById(first.getId())).orElseThrow();
        assertThat(reloaded.getType()).isEqualTo(StockAdjustmentType.WITHDRAW);
        assertThat(reloaded.getCopies()).isEqualTo(2);
        assertThat(reloaded.getReason()).isEqualTo("Damaged");
        assertThat(reloaded.getTotalCopiesAfter()).isEqualTo(3);
        assertThat(reloaded.getAvailableCopiesAfter()).isEqualTo(3);
        assertThat(reloaded.getCreatedAt()).isEqualTo(NOW);

        Page<StockAdjustmentsEntity> page = tx(() -> adjustmentRepository.findByBookId(book, PageRequest.of(0, 2, Sort.by("id"))));
        assertThat(page.getTotalElements()).isEqualTo(3);
        assertThat(page.getContent()).extracting(StockAdjustmentsEntity::getId).containsExactly(first.getId(), second);
        Page<StockAdjustmentsEntity> next = tx(() -> adjustmentRepository.findByBookId(book, PageRequest.of(1, 2, Sort.by("id"))));
        assertThat(next.getContent()).extracting(StockAdjustmentsEntity::getId).containsExactly(third);
        assertThat(tx(() -> adjustmentRepository.findByBookId(Long.MAX_VALUE, PageRequest.of(0, 2))).getTotalElements()).isZero();
    }

    @Test
    void duplicateEmailIsReportedAsUqMemberEmailAndUpperCaseIsRejected() {
        String email = "dup" + SEQ.incrementAndGet() + "@example.test";
        tx(() -> memberRepository.saveAndFlush(new MembersEntity("A", email, NOW)));
        Throwable thrown = catchThrowable(() -> tx(() -> memberRepository.saveAndFlush(new MembersEntity("B", email, NOW))));
        assertHibernateConstraint(thrown, "uq_member_email");

        assertRejected("ck_member_email_lower_case", "23514",
                () -> jdbc.update("INSERT INTO member (full_name, email) VALUES ('X', 'Upper@Example.test')"));
    }

    // ------------------------------------------------------------------------------------------------ row locks

    @Test
    void lockMethodsHoldNoKeyUpdateLocksUntilCommit() {
        long bookId = newBook(2, 2);
        long memberId = newMember();
        long loanId = insertLoan(bookId, memberId, "ACTIVE", 1, TODAY, null);
        DataSource otherSession = postgres.getPostgresDatabase();
        tx(() -> {
            memberRepository.lockById(memberId).orElseThrow();
            bookRepository.lockById(bookId).orElseThrow();
            loanRepository.lockById(loanId).orElseThrow();
            // A second session cannot take the same lock (55P03 = lock_not_available) ...
            assertThat(tryLock(otherSession, "member", memberId, "NO KEY UPDATE")).isEqualTo("55P03");
            assertThat(tryLock(otherSession, "book", bookId, "NO KEY UPDATE")).isEqualTo("55P03");
            assertThat(tryLock(otherSession, "loan", loanId, "NO KEY UPDATE")).isEqualTo("55P03");
            // ... but FOR KEY SHARE (what a referencing loan INSERT takes on book/member) is compatible.
            assertThat(tryLock(otherSession, "book", bookId, "KEY SHARE")).isEqualTo("OK");
            assertThat(tryLock(otherSession, "member", memberId, "KEY SHARE")).isEqualTo("OK");
            return null;
        });
        assertThat(tryLock(otherSession, "book", bookId, "NO KEY UPDATE")).as("released at commit").isEqualTo("OK");
    }

    // ------------------------------------------------------------------------------------------ LoansRepository

    @Test
    void loanRepositoryLockAndReturn() {
        long bookId = newBook(3, 3);
        long memberId = newMember();
        LoansEntity saved = tx(() -> loanRepository.saveAndFlush(new LoansEntity(bookRepository.getReferenceById(bookId),
                memberRepository.getReferenceById(memberId), 1, TODAY, NOW)));
        long loanId = saved.getId();
        assertThat(saved.getStatus()).isEqualTo(LoanStatus.ACTIVE);
        assertThat(saved.getActiveSlot()).isEqualTo(1);

        LoanLockView view = tx(() -> loanRepository.lockById(loanId)).orElseThrow();
        assertThat(view.getBookId()).isEqualTo(bookId);
        assertThat(view.getStatus()).isEqualTo(LoanStatus.ACTIVE);
        assertThat(tx(() -> loanRepository.lockById(Long.MAX_VALUE))).isEmpty();

        LocalDate returnDate = TODAY.plusDays(3);
        assertThat(tx(() -> loanRepository.markReturned(loanId, returnDate))).isEqualTo(1);
        assertThat(tx(() -> loanRepository.markReturned(loanId, returnDate.plusDays(1)))).as("already returned").isZero();
        assertThat(tx(() -> loanRepository.markReturned(Long.MAX_VALUE, returnDate))).isZero();

        assertThat(tx(() -> loanRepository.lockById(loanId)).orElseThrow().getStatus())
                .as("lockById ignores status").isEqualTo(LoanStatus.RETURNED);
        LoansEntity reloaded = tx(() -> loanRepository.findById(loanId)).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(LoanStatus.RETURNED);
        assertThat(reloaded.getReturnDate()).isEqualTo(returnDate);
        assertThat(reloaded.getBorrowDate()).isEqualTo(TODAY);
        assertThat(reloaded.getActiveSlot()).isEqualTo(1);
    }

    @Test
    void findActiveSlotsReturnsOnlyThisMembersActiveSlotsAsIntegers() {
        long bookId = newBook(10, 10);
        long memberId = newMember();
        assertThat(activeSlots(memberId)).isEmpty();

        long first = insertLoan(bookId, memberId, "ACTIVE", 1, TODAY, null);
        assertThat(activeSlots(memberId)).containsExactly(1);
        long second = insertLoan(bookId, memberId, "ACTIVE", 2, TODAY, null);
        insertLoan(bookId, memberId, "ACTIVE", 3, TODAY, null);
        assertThat(activeSlots(memberId)).as("3 ACTIVE loans").containsExactlyInAnyOrder(1, 2, 3);

        tx(() -> loanRepository.markReturned(second, TODAY));
        assertThat(activeSlots(memberId)).as("a RETURNED loan frees its slot").containsExactlyInAnyOrder(1, 3);
        tx(() -> loanRepository.markReturned(first, TODAY));
        assertThat(activeSlots(memberId)).containsExactly(3);
        long otherMember = newMember();
        insertLoan(bookId, otherMember, "ACTIVE", 2, TODAY, null);
        assertThat(activeSlots(memberId)).as("other members' loans are not counted").containsExactly(3);
    }

    @Test
    void searchFiltersPagesAndCountsWithoutNPlusOne() {
        long bookId = newBook(10, 10);
        long memberA = newMember();
        long memberB = newMember();
        long a1 = insertLoan(bookId, memberA, "ACTIVE", 1, TODAY, null);
        long a2 = insertLoan(bookId, memberA, "RETURNED", 2, TODAY, TODAY);
        long a3 = insertLoan(bookId, memberA, "ACTIVE", 2, TODAY, null);
        long b1 = insertLoan(bookId, memberB, "ACTIVE", 1, TODAY, null);

        assertSearch(memberA, null, List.of(a1, a2, a3));
        assertSearch(memberA, LoanStatus.ACTIVE, List.of(a1, a3));
        assertSearch(memberA, LoanStatus.RETURNED, List.of(a2));
        assertSearch(memberB, null, List.of(b1));

        long activeTotal = jdbc.queryForObject("SELECT count(*) FROM loan WHERE status = 'ACTIVE'", Long.class);
        Page<LoansEntity> activeOnly = tx(() -> loanRepository.search(null, LoanStatus.ACTIVE, PageRequest.of(0, 1, Sort.by("id"))));
        assertThat(activeOnly.getTotalElements()).isEqualTo(activeTotal);
        assertThat(activeOnly.getContent()).allMatch(l -> l.getStatus() == LoanStatus.ACTIVE);

        long allTotal = jdbc.queryForObject("SELECT count(*) FROM loan", Long.class);
        Page<LoansEntity> all = tx(() -> loanRepository.search(null, null, PageRequest.of(0, 1, Sort.by("id"))));
        assertThat(all.getTotalElements()).isEqualTo(allTotal);

        // N+1 check: page of 3 out of >= 4 rows -> exactly the select + the count; proxies stay uninitialised.
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        List<long[]> mapped = tx(() -> {
            Page<LoansEntity> page = loanRepository.search(null, null, PageRequest.of(0, 3, Sort.by("id")));
            List<long[]> rows = page.getContent().stream()
                    .map(l -> new long[]{l.getId(), l.getBook().getId(), l.getMember().getId()})
                    .toList();
            assertThat(page.getContent()).allSatisfy(l -> {
                assertThat(Hibernate.isInitialized(l.getBook())).isFalse();
                assertThat(Hibernate.isInitialized(l.getMember())).isFalse();
            });
            return rows;
        });
        assertThat(mapped).hasSize(3);
        assertThat(statistics.getPrepareStatementCount()).as("select + count only").isEqualTo(2);
        assertThat(statistics.getEntityLoadCount()).as("only the 3 loans are loaded").isEqualTo(3);
    }

    // --------------------------------------------------------------------------------------- database backstops

    @Test
    void activeSlotIndexRejectsSecondActiveLoanInSameSlotUntilReturned() {
        long bookId = newBook(10, 10);
        long memberId = newMember();
        long first = insertLoan(bookId, memberId, "ACTIVE", 1, TODAY, null);
        assertRejected("uq_loan_member_active_slot", "23505",
                () -> insertLoan(bookId, memberId, "ACTIVE", 1, TODAY, null));

        insertLoan(bookId, newMember(), "ACTIVE", 1, TODAY, null); // same slot, other member: fine
        insertLoan(bookId, memberId, "RETURNED", 1, TODAY, TODAY); // RETURNED rows never occupy a slot

        assertThat(tx(() -> loanRepository.markReturned(first, TODAY))).isEqualTo(1);
        insertLoan(bookId, memberId, "ACTIVE", 1, TODAY, null); // slot 1 is free again
    }

    @Test
    void bookChecksRejectInvalidStock() {
        assertRejected("ck_book_available_copies_le_total", "23514",
                () -> jdbc.update("INSERT INTO book (title, author, total_copies, available_copies) VALUES ('t', 'a', 2, 3)"));
        assertRejected("ck_book_available_copies_non_negative", "23514",
                () -> jdbc.update("INSERT INTO book (title, author, total_copies, available_copies) VALUES ('t', 'a', 2, -1)"));
        // V5: zero copies is allowed (the last copy was withdrawn) ...
        long zero = jdbc.queryForObject(
                "INSERT INTO book (title, author, total_copies, available_copies) VALUES ('t', 'a', 0, 0) RETURNING id",
                Long.class);
        assertThat(stock(zero)).containsExactly(0, 0);
        long one = newBook(1, 1);
        jdbc.update("UPDATE book SET total_copies = 0, available_copies = 0 WHERE id = ?", one);
        assertThat(stock(one)).containsExactly(0, 0);
        // ... a negative total is not. Any row with total -1 also breaks one of the available_copies rules, which
        // PostgreSQL reports first, so ck_book_total_copies_non_negative is checked alone on a copy of the table.
        assertThat(jdbc.queryForObject("SELECT pg_get_constraintdef(oid) FROM pg_constraint "
                + "WHERE conname = 'ck_book_total_copies_non_negative'", String.class))
                .isEqualTo("CHECK ((total_copies >= 0))");
        Throwable negative = new TransactionTemplate(transactionManager).execute(status -> {
            status.setRollbackOnly();
            jdbc.execute("CREATE TEMP TABLE book_check (LIKE book INCLUDING CONSTRAINTS) ON COMMIT DROP");
            jdbc.execute("ALTER TABLE book_check DROP CONSTRAINT ck_book_available_copies_le_total, "
                    + "DROP CONSTRAINT ck_book_available_copies_non_negative");
            return catchThrowable(() -> jdbc.update(
                    "INSERT INTO book_check (id, title, author, total_copies, available_copies, archived, created_at) "
                            + "VALUES (1, 't', 'a', -1, 0, false, now())"));
        });
        assertRejected("ck_book_total_copies_non_negative", "23514", () -> {
            throw negative;
        });
        long id = newBook(1, 1);
        assertRejected("ck_book_available_copies_le_total", "23514",
                () -> jdbc.update("UPDATE book SET available_copies = available_copies + 1 WHERE id = ?", id));
    }

    @Test
    void stockAdjustmentChecksAndForeignKeyRejectInvalidRows() {
        long book = newBook(3, 3);
        assertRejected("ck_book_stock_adjustment_type", "23514", () -> insertAdjustment(book, "LOST", 1, 3, 3));
        assertRejected("ck_book_stock_adjustment_copies", "23514", () -> insertAdjustment(book, "ADD", 0, 3, 3));
        assertRejected("ck_book_stock_adjustment_copies", "23514", () -> insertAdjustment(book, "ADD", 10_001, 3, 3));
        assertRejected("ck_book_stock_adjustment_after", "23514", () -> insertAdjustment(book, "WITHDRAW", 1, -1, 0));
        assertRejected("ck_book_stock_adjustment_after", "23514", () -> insertAdjustment(book, "WITHDRAW", 1, 2, -1));
        assertRejected("ck_book_stock_adjustment_after", "23514", () -> insertAdjustment(book, "WITHDRAW", 1, 2, 3));
        insertAdjustment(book, "ADD", 10_000, 0, 0); // bounds are inclusive; zero stock after is valid
        insertAdjustment(book, "WITHDRAW", 1, 0, 0);
        assertRejected("fk_book_stock_adjustment_book", "23503",
                () -> insertAdjustment(Long.MAX_VALUE, "ADD", 1, 3, 3));
        // ON DELETE RESTRICT on the book (ON UPDATE is moot: book.id is GENERATED ALWAYS).
        assertRejected("fk_book_stock_adjustment_book", "23001", () -> jdbc.update("DELETE FROM book WHERE id = ?", book));
    }

    @Test
    void loanChecksRejectInconsistentStatusAndDates() {
        long bookId = newBook(10, 10);
        long memberId = newMember();
        assertRejected("ck_loan_status_return_date", "23514",
                () -> insertLoan(bookId, memberId, "ACTIVE", 1, TODAY, TODAY));
        assertRejected("ck_loan_status_return_date", "23514",
                () -> insertLoan(bookId, memberId, "RETURNED", 1, TODAY, null));
        assertRejected("ck_loan_status_return_date", "23514",
                () -> insertLoan(bookId, memberId, "RETURNED", 1, TODAY, TODAY.minusDays(1)));
        assertRejected("ck_loan_status", "23514",
                () -> insertLoan(bookId, memberId, "LOST", 1, TODAY, null));
        assertRejected("ck_loan_active_slot_range", "23514",
                () -> insertLoan(bookId, memberId, "ACTIVE", 0, TODAY, null));
        assertRejected("ck_loan_active_slot_range", "23514",
                () -> insertLoan(bookId, memberId, "ACTIVE", 4, TODAY, null));
    }

    @Test
    void foreignKeysRejectMissingParentsAndDeletingReferencedRows() {
        long bookId = newBook(1, 1);
        long memberId = newMember();
        assertRejected("fk_loan_book", "23503",
                () -> insertLoan(Long.MAX_VALUE, memberId, "ACTIVE", 1, TODAY, null));
        assertRejected("fk_loan_member", "23503",
                () -> insertLoan(bookId, Long.MAX_VALUE, "ACTIVE", 1, TODAY, null));

        insertLoan(bookId, memberId, "ACTIVE", 1, TODAY, null);
        // ON DELETE RESTRICT reports SQLSTATE 23001 restrict_violation (NO ACTION would report 23503).
        assertRejected("fk_loan_book", "23001", () -> jdbc.update("DELETE FROM book WHERE id = ?", bookId));
        assertRejected("fk_loan_member", "23001", () -> jdbc.update("DELETE FROM member WHERE id = ?", memberId));
    }

    // ----------------------------------------------------------------------------------------------- helpers

    private <T> T tx(Supplier<T> work) {
        return new TransactionTemplate(transactionManager).execute(status -> work.get());
    }

    /** Also checks the element type: a Short here would make {@code List.contains(int)} silently false. */
    private List<Integer> activeSlots(long memberId) {
        List<Integer> slots = tx(() -> loanRepository.findActiveSlots(memberId));
        slots.forEach(value -> assertThat((Object) value).isInstanceOf(Integer.class));
        return slots;
    }

    private void assertSearch(long memberId, LoanStatus status, List<Long> expectedIds) {
        Page<LoansEntity> firstPage = tx(() -> loanRepository.search(memberId, status, PageRequest.of(0, 1, Sort.by("id"))));
        assertThat(firstPage.getTotalElements()).as("count query for %s/%s", memberId, status)
                .isEqualTo(expectedIds.size());
        Page<LoansEntity> everything = tx(() -> loanRepository.search(memberId, status, PageRequest.of(0, 50, Sort.by("id"))));
        assertThat(everything.getContent()).extracting(LoansEntity::getId).containsExactlyElementsOf(expectedIds);
    }

    private String plan(String sql) {
        return tx(() -> {
            // Empty tables have no statistics; disable the alternatives to prove the index CAN serve the query.
            jdbc.execute("SET LOCAL enable_seqscan = off");
            jdbc.execute("SET LOCAL enable_bitmapscan = off");
            return String.join("\n", jdbc.queryForList("EXPLAIN " + sql, String.class));
        });
    }

    private long newBook(int total, int available) {
        return jdbc.queryForObject(
                "INSERT INTO book (title, author, total_copies, available_copies) VALUES ('t', 'a', ?, ?) RETURNING id",
                Long.class, total, available);
    }

    private long newMember() {
        return jdbc.queryForObject("INSERT INTO member (full_name, email) VALUES ('m', ?) RETURNING id",
                Long.class, "m" + SEQ.incrementAndGet() + "@example.test");
    }

    private long insertLoan(long bookId, long memberId, String status, int slot, LocalDate borrow, LocalDate returned) {
        return jdbc.queryForObject("""
                INSERT INTO loan (book_id, member_id, status, active_slot, borrow_date, return_date)
                VALUES (?, ?, ?, ?, ?, CAST(? AS date)) RETURNING id
                """, Long.class, bookId, memberId, status, slot, borrow, returned);
    }

    /** Tries a row lock with NOWAIT from an independent autocommit session; returns "OK" or the SQLSTATE. */
    private static String tryLock(DataSource dataSource, String table, long id, String strength) {
        try (Connection connection = dataSource.getConnection();
             var statement = connection.createStatement()) {
            statement.executeQuery("SELECT id FROM " + table + " WHERE id = " + id + " FOR " + strength + " NOWAIT").close();
            return "OK";
        } catch (java.sql.SQLException e) {
            return e.getSQLState();
        }
    }

    private List<Integer> stock(long bookId) {
        Map<String, Object> row = jdbc.queryForMap("SELECT total_copies, available_copies FROM book WHERE id = ?", bookId);
        return List.of((Integer) row.get("total_copies"), (Integer) row.get("available_copies"));
    }

    private long insertAdjustment(long bookId, String type, int copies, int totalAfter, int availableAfter) {
        return jdbc.queryForObject("""
                INSERT INTO book_stock_adjustment (book_id, type, copies, reason, total_copies_after, available_copies_after)
                VALUES (?, ?, ?, 'test', ?, ?) RETURNING id
                """, Long.class, bookId, type, copies, totalAfter, availableAfter);
    }

    private long insertBook(String title, String author, String isbn, boolean archived) {
        return jdbc.queryForObject("INSERT INTO book (title, author, isbn, total_copies, available_copies, archived) "
                + "VALUES (?, ?, ?, 1, 1, ?) RETURNING id", Long.class, title, author, isbn, archived);
    }

    private long insertMember(String fullName, String email, boolean active) {
        return jdbc.queryForObject("INSERT INTO member (full_name, email, active) VALUES (?, ?, ?) RETURNING id",
                Long.class, fullName, email, active);
    }

    /** Same pattern the services build (LikePatterns.contains): lower-case, LIKE wildcards escaped, wrapped in %. */
    private static String like(String query) {
        return "%" + query.toLowerCase(java.util.Locale.ROOT)
                .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    private List<Long> searchBooks(String text, String isbnText, Boolean archived) {
        return tx(() -> bookRepository.search(text, isbnText, archived, PageRequest.of(0, 100, Sort.by("id"))))
                .getContent().stream().map(BooksEntity::getId).toList();
    }

    private List<Long> searchMembers(String text, Boolean active) {
        return tx(() -> memberRepository.search(text, active, PageRequest.of(0, 100, Sort.by("id"))))
                .getContent().stream().map(MembersEntity::getId).toList();
    }

    private int available(long bookId) {
        return jdbc.queryForObject("SELECT available_copies FROM book WHERE id = ?", Integer.class, bookId);
    }

    private static int tableCount(Connection connection) throws Exception {
        try (var rs = connection.createStatement().executeQuery(
                "SELECT count(*) FROM pg_tables WHERE schemaname = 'public' "
                        + "AND tablename IN ('book', 'member', 'loan', 'book_stock_adjustment')")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static boolean columnExists(Connection connection, String table, String column) throws Exception {
        try (var ps = connection.prepareStatement("SELECT count(*) FROM information_schema.columns "
                + "WHERE table_schema = 'public' AND table_name = ? AND column_name = ?")) {
            ps.setString(1, table);
            ps.setString(2, column);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1) == 1;
            }
        }
    }

    private static List<String> constraintNames(Connection connection, String table) throws Exception {
        try (var ps = connection.prepareStatement("SELECT conname FROM pg_constraint WHERE conrelid = ?::regclass")) {
            ps.setString(1, table);
            List<String> names = new ArrayList<>();
            try (var rs = ps.executeQuery()) {
                while (rs.next()) {
                    names.add(rs.getString(1));
                }
            }
            return names;
        }
    }

    private static void liquibase(String command, Database database, Map<String, Object> extra) throws Exception {
        CommandScope scope = new CommandScope(command)
                .addArgumentValue("database", database)
                .addArgumentValue("changelogFile", CHANGELOG);
        extra.forEach(scope::addArgumentValue);
        scope.execute();
    }

    /** The row must be rejected by exactly the named constraint (so an unrelated failure cannot pass the test). */
    private static void assertRejected(String constraint, String sqlState, ThrowingCallable call) {
        Throwable thrown = catchThrowable(call);
        assertThat(thrown).as("expected violation of %s", constraint).isInstanceOf(DataIntegrityViolationException.class);
        PSQLException psql = cause(thrown, PSQLException.class);
        assertThat((Object) psql).as("PSQLException cause").isNotNull();
        assertThat(psql.getSQLState()).isEqualTo(sqlState);
        assertThat(psql.getServerErrorMessage()).isNotNull();
        assertThat(psql.getServerErrorMessage().getConstraint()).isEqualTo(constraint);
    }

    /** Mirrors the service's ConstraintViolations lookup: Hibernate's constraint name must be the bare name. */
    private static void assertHibernateConstraint(Throwable thrown, String constraint) {
        assertThat(thrown).isInstanceOf(DataIntegrityViolationException.class);
        ConstraintViolationException cve = cause(thrown, ConstraintViolationException.class);
        assertThat(cve).as("Hibernate ConstraintViolationException cause").isNotNull();
        assertThat(cve.getConstraintName()).isEqualTo(constraint);
    }

    private static void assertRestrictViolation(Throwable thrown) {
        assertThat(thrown).isInstanceOf(DataIntegrityViolationException.class);
        java.sql.SQLException sql = cause(thrown, java.sql.SQLException.class);
        assertThat((Throwable) sql).as("SQLException in the cause chain").isNotNull();
        assertThat(sql.getSQLState()).isEqualTo("23001");
    }

    private static <T extends Throwable> T cause(Throwable thrown, Class<T> type) {
        for (Throwable t = thrown; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (type.isInstance(t)) {
                return type.cast(t);
            }
        }
        return null;
    }
}
