package hu.boltseged.billing;

import hu.boltseged.account.*;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class BillingBatchPostgresTest {
    private static final EmbeddedPostgres POSTGRES = postgres();
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "");
    }
    @Autowired AccountRepository accounts;
    @Autowired BillingBatchRepository batches;

    @Test
    void databaseAllowsOnlyOneQueuedOrRunningGlobalBatchAndPersistsItForRestartRecovery() {
        Account admin = accounts.saveAndFlush(new Account("Admin", "batch-admin@example.com", "hash", "ADMIN"));
        BillingBatch first = batch(admin, "first");
        first.queue();
        batches.saveAndFlush(first);

        assertTrue(batches.existsByStatusIn(List.of("QUEUED", "RUNNING")));
        assertEquals(first.getId(), batches.findByStatusIn(List.of("QUEUED", "RUNNING")).getFirst().getId());

        BillingBatch duplicate = batch(admin, "second");
        duplicate.queue();
        assertThrows(DataIntegrityViolationException.class, () -> batches.saveAndFlush(duplicate));
    }

    private static BillingBatch batch(Account admin, String fingerprint) {
        return new BillingBatch(admin, LocalDate.of(2026, 12, 19), false, fingerprint, "[]", "[]");
    }

    @AfterAll static void stopDatabase() throws IOException { POSTGRES.close(); }
    private static EmbeddedPostgres postgres() {
        try { return EmbeddedPostgres.start(); }
        catch (IOException ex) { throw new ExceptionInInitializerError(ex); }
    }
}
