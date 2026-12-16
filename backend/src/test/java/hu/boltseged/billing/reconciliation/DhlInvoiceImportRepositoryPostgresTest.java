package hu.boltseged.billing.reconciliation;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
class DhlInvoiceImportRepositoryPostgresTest {
    private static final EmbeddedPostgres POSTGRES = postgres();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "");
    }

    @Autowired DhlInvoiceImportRepository imports;
    @Autowired DhlInvoiceShipmentLineRepository lines;

    @BeforeEach
    void clearDatabase() {
        lines.deleteAll();
        imports.deleteAll();
    }

    @Test
    void optionalFiltersWorkWithPostgresIndependentlyAndTogether() {
        var page = PageRequest.of(0, 20);
        assertTrue(imports.search(null, null, null, null, null, null, page).isEmpty());

        DhlInvoiceImport older = invoice("BUDIR-OLD-001", "DUTIES", LocalDate.of(2026, 1, 10), "1");
        DhlInvoiceImport newer = invoice("BUDIR-NEW-002", "FREIGHT", LocalDate.of(2026, 2, 20), "2");
        imports.save(older);
        imports.save(newer);
        lines.save(line(older, "WAYBILL-OLD", "UNMATCHED", "3"));
        lines.save(line(newer, "WAYBILL-NEW", "MATCHED", "4"));
        lines.save(line(newer, "WAYBILL-OTHER", "UNMATCHED", "5"));

        var all = imports.search(null, null, null, null, null, null, PageRequest.of(0, 1));
        assertEquals(2, all.getTotalElements());
        assertEquals(2, all.getTotalPages());
        assertEquals("BUDIR-NEW-002", all.getContent().getFirst().getInvoiceNumber());

        assertEquals("BUDIR-NEW-002", only(imports.search("%new%", null, null, null, null, null, page)));
        assertEquals("BUDIR-NEW-002", only(imports.search(null, "FREIGHT", null, null, null, null, page)));
        assertEquals("BUDIR-OLD-001", only(imports.search(null, null, "WAYBILL-OLD", null, null, null, page)));
        assertEquals("BUDIR-NEW-002", only(imports.search(null, null, null, "MATCHED", null, null, page)));
        assertEquals("BUDIR-NEW-002", only(imports.search(null, null, null, null, LocalDate.of(2026, 2, 1), null, page)));
        assertEquals("BUDIR-OLD-001", only(imports.search(null, null, null, null, null, LocalDate.of(2026, 1, 31), page)));
        assertEquals("BUDIR-OLD-001", only(imports.search("%old%", "DUTIES", "WAYBILL-OLD", "UNMATCHED",
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31), page)));

        var firstUnmatchedPage = lines.searchUnmatched(null, null, PageRequest.of(0, 1));
        var secondUnmatchedPage = lines.searchUnmatched(null, null, PageRequest.of(1, 1));
        assertEquals(2, firstUnmatchedPage.getTotalElements());
        assertEquals(2, firstUnmatchedPage.getTotalPages());
        assertEquals(1, secondUnmatchedPage.getNumberOfElements());
        assertTrue(!firstUnmatchedPage.getContent().getFirst().getId()
                .equals(secondUnmatchedPage.getContent().getFirst().getId()));
        assertEquals("WAYBILL-OLD", lines.searchUnmatched("%old%", null, page).getContent().getFirst().getShipmentNumber());
        assertEquals("BUDIR-NEW-002", lines.searchUnmatched(null, "%new%", page).getContent().getFirst()
                .getInvoiceImport().getInvoiceNumber());
        assertEquals("WAYBILL-OTHER", lines.searchUnmatched("%other%", "%new%", page).getContent().getFirst()
                .getShipmentNumber());
    }

    private static String only(org.springframework.data.domain.Page<DhlInvoiceImport> page) {
        assertEquals(1, page.getTotalElements());
        return page.getContent().getFirst().getInvoiceNumber();
    }

    private static DhlInvoiceImport invoice(String number, String type, LocalDate date, String identity) {
        return new DhlInvoiceImport(number, null, "invoice-" + identity, identity.repeat(64), type, date,
                date.plusDays(8), "HUF", "ACCOUNT", number + ".csv", ("f" + identity).repeat(32),
                new BigDecimal("100"), new BigDecimal("127"), new BigDecimal("27"), null);
    }

    private static DhlInvoiceShipmentLine line(DhlInvoiceImport invoice, String shipmentNumber,
                                                String matchingStatus, String identity) {
        return new DhlInvoiceShipmentLine(invoice, null, shipmentNumber, invoice.getInvoiceDate(), "P",
                "EXPRESS WORLDWIDE", 1, "HUF", new BigDecimal("100"), new BigDecimal("127"),
                new BigDecimal("27"), new BigDecimal("100"), BigDecimal.ZERO, "FREIGHT", matchingStatus,
                identity.repeat(64), "{}");
    }

    @AfterAll
    static void stopDatabase() throws IOException {
        POSTGRES.close();
    }

    private static EmbeddedPostgres postgres() {
        try {
            return EmbeddedPostgres.start();
        } catch (IOException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }
}
