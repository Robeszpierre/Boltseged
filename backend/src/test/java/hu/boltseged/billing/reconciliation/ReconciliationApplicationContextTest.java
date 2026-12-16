package hu.boltseged.billing.reconciliation;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import hu.boltseged.billing.BillingoSettingsRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;

@SpringBootTest
class ReconciliationApplicationContextTest {
    private static final EmbeddedPostgres POSTGRES = postgres();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "");
    }

    @Autowired BillingoSettingsRepository billingoSettings;

    @Test void migrationsRepositoriesServicesAndControllersStartTogether() {
        org.junit.jupiter.api.Assertions.assertFalse(billingoSettings.findById((short) 1).orElseThrow().isEnabled());
    }

    @AfterAll static void stopDatabase() throws IOException { POSTGRES.close(); }

    private static EmbeddedPostgres postgres() {
        try { return EmbeddedPostgres.start(); }
        catch (IOException ex) { throw new ExceptionInInitializerError(ex); }
    }
}
