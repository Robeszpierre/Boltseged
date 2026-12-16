package hu.boltseged.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.account.*;
import hu.boltseged.billing.reconciliation.*;
import hu.boltseged.shipment.*;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class IncrementalBillingPostgresTest {
    private static final EmbeddedPostgres POSTGRES = postgres();
    private static final BigDecimal ZERO = new BigDecimal("0.00");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "");
    }

    @Autowired AccountRepository accounts;
    @Autowired ShipmentRepository shipments;
    @Autowired DhlInvoiceImportRepository imports;
    @Autowired DhlInvoiceShipmentLineRepository lines;
    @Autowired BillingoSettingsRepository settings;
    @Autowired CustomerInvoiceRepository invoices;
    @Autowired CustomerInvoiceShipmentRepository invoiceShipments;
    @Autowired CustomerInvoiceDhlLineRepository invoiceLines;
    @Autowired IncrementalBillingService incremental;
    @Autowired CustomerInvoiceService invoiceService;
    @Autowired TransactionTemplate transactions;
    @Autowired ObjectMapper json;

    @BeforeEach
    void configureBilling() {
        BillingoSettings value = settings.findById((short) 1).orElseThrow();
        value.update(true, 1L, 1L, "wire_transfer", 8, "hu", false, "net",
                new BillingoSettings.Tax(null, null),
                new BillingoSettings.Tax("TAM", ZERO),
                new BillingoSettings.Tax("TAM", ZERO),
                new BillingoSettings.Tax("27%", new BigDecimal("27")),
                new BillingoSettings.Tax("27%", new BigDecimal("27")));
        settings.saveAndFlush(value);
    }

    @Test
    void freightOnlyDapAndDdpAreBillableWithoutWaitingForCustomsInvoice() {
        Shipment dap = shipment("DAP");
        Shipment ddp = shipment("DDP");
        freight(dap, "F-DAP", "6329", "1709", "8038");
        freight(ddp, "F-DDP", "8353", "2255", "10608");

        Map<UUID, IncrementalBillingService.Selection> selected = incremental.selectAll(List.of(dap, ddp));

        assertEquals("UNBILLED", selected.get(dap.getId()).state());
        assertEquals(new BigDecimal("7329.00"), selected.get(dap.getId()).netTotal());
        assertEquals("UNBILLED", selected.get(ddp.getId()).state());
        assertEquals(new BigDecimal("9353.00"), selected.get(ddp.getId()).netTotal());
    }

    @Test
    void shipmentWithoutReceivedDhlCostIsNotBillable() {
        Shipment shipment = shipment("DAP");

        IncrementalBillingService.Selection selected = incremental.selectAll(List.of(shipment)).get(shipment.getId());

        assertEquals("WAITING_FOR_DHL_COST", selected.state());
        assertFalse(selected.billable());
        assertEquals(ZERO, selected.netTotal());
    }

    @Test
    void freightCanBeBilledFirstAndLaterDutiesAndDdBecomeNextInvoiceWithoutDuplicateMarkup() {
        Shipment shipment = shipment("DDP");
        freight(shipment, "F-FIRST", "8353", "2255", "10608");

        CustomerInvoiceService.Preview first = invoiceService.prepare(List.of(shipment.getId()), LocalDate.of(2026, 12, 1));
        assertEquals(new BigDecimal("9353.00"), first.netTotal());
        markIssued(first.invoiceId());

        duties(shipment, "D-LATER", "20682", "0", "20682", true);
        IncrementalBillingService.Selection later = incremental.selectAll(List.of(shipment)).get(shipment.getId());

        assertEquals("NEW_UNBILLED_COSTS", later.state());
        assertEquals(new BigDecimal("21682.00"), later.netTotal());
        assertEquals(new BigDecimal("3000.00"), amount(later, "DD_HANDLING"));
        assertEquals(ZERO, amount(later, "FREIGHT"));

        CustomerInvoiceService.Preview second = invoiceService.prepare(List.of(shipment.getId()), LocalDate.of(2026, 12, 10));
        assertEquals(new BigDecimal("21682.00"), second.netTotal());
        assertThrows(ResponseStatusException.class,
                () -> invoiceService.prepare(List.of(shipment.getId()), LocalDate.of(2026, 12, 10)));
        markIssued(second.invoiceId());
        assertEquals("ALL_RECEIVED_BILLED", incremental.selectAll(List.of(shipment)).get(shipment.getId()).state());
        assertEquals(2, invoiceShipments.findAllByShipmentId(shipment.getId()).size());
    }

    @Test
    void dutiesCanBeBilledBeforeFreightAndEachMarkupIsStillAppliedExactlyOnce() {
        Shipment shipment = shipment("DDP");
        duties(shipment, "D-FIRST", "20682", "0", "20682", true);

        CustomerInvoiceService.Preview dutiesInvoice = invoiceService.prepare(List.of(shipment.getId()), LocalDate.of(2026, 12, 1));
        assertEquals(new BigDecimal("21682.00"), dutiesInvoice.netTotal());
        markIssued(dutiesInvoice.invoiceId());

        freight(shipment, "F-LATER", "8353", "2255", "10608");
        IncrementalBillingService.Selection freight = incremental.selectAll(List.of(shipment)).get(shipment.getId());
        assertEquals(new BigDecimal("9353.00"), freight.netTotal());
        assertEquals(new BigDecimal("9353.00"), amount(freight, "FREIGHT"));
        assertEquals(ZERO, amount(freight, "DD_HANDLING"));
    }

    @Test
    void freightAndDutiesReceivedTogetherAreGroupedIntoOneInvoice() {
        Shipment shipment = shipment("DDP");
        freight(shipment, "F-TOGETHER", "8353", "2255", "10608");
        duties(shipment, "D-TOGETHER", "20682", "0", "20682", true);

        CustomerInvoiceService.Preview preview = invoiceService.prepare(List.of(shipment.getId()), LocalDate.of(2026, 12, 1));

        assertEquals(new BigDecimal("31035.00"), preview.netTotal());
        assertEquals(2, invoiceLines.findByInvoiceId(preview.invoiceId()).size());
    }

    @Test
    void incrementalTotalsUseActualNetCostsAndEachMarkupExactlyOnce() {
        Shipment first = shipment("DAP");
        Shipment second = shipment("DDP");
        Shipment third = shipment("DAP");
        freight(first, "F-9159", "8159", "2203", "10362");
        freight(second, "F-8353", "8353", "2255", "10608");
        duties(second, "D-20682", "20682", "0", "20682", true);
        freight(third, "F-6329", "6329", "1709", "8038");

        Collection<IncrementalBillingService.Selection> selections = incremental
                .selectAll(List.of(first, second, third)).values();

        assertEquals(new BigDecimal("9159.00"), incremental.selectAll(List.of(first)).get(first.getId()).netTotal());
        assertEquals(new BigDecimal("1000.00"), incremental.selectAll(List.of(first)).get(first.getId()).freightMarkup());
        assertEquals(new BigDecimal("43523.00"), sum(selections, IncrementalBillingService.Selection::dhlNetCost));
        assertEquals(new BigDecimal("3000.00"), sum(selections, IncrementalBillingService.Selection::freightMarkup));
        assertEquals(new BigDecimal("1000.00"), sum(selections, IncrementalBillingService.Selection::ddMarkup));
        assertEquals(new BigDecimal("47523.00"), sum(selections, IncrementalBillingService.Selection::netTotal));
    }

    @Test
    void negativeAdjustmentAndLegacyInvoiceWithoutExactEvidenceRequireReview() {
        Shipment negativeShipment = shipment("DAP");
        freight(negativeShipment, "CREDIT", "-100", "-27", "-127");
        IncrementalBillingService.Selection negative = incremental.selectAll(List.of(negativeShipment)).get(negativeShipment.getId());
        assertEquals("REVIEW_REQUIRED", negative.state());

        Shipment historical = shipment("DAP");
        freight(historical, "HIST", "5000", "1350", "6350");
        CustomerInvoice legacy = legacyIssuedInvoice(historical);
        BigDecimal frozenNet = legacy.getNetTotal();

        IncrementalBillingService.Selection historicalState = incremental.selectAll(List.of(historical)).get(historical.getId());
        assertEquals("REVIEW_REQUIRED", historicalState.state());
        assertEquals(0, frozenNet.compareTo(invoices.findById(legacy.getId()).orElseThrow().getNetTotal()));
    }

    @Test
    void dhlInvoiceCurrencyDifferentFromShipmentCurrencyRequiresReview() {
        Shipment shipment = shipment("DAP");
        line(shipment, "EUR-FREIGHT", "P", "EXPRESS WORLDWIDE", "100", "27", "127", "FREIGHT", "EUR");

        IncrementalBillingService.Selection selected = incremental.selectAll(List.of(shipment)).get(shipment.getId());

        assertEquals("REVIEW_REQUIRED", selected.state());
        assertTrue(selected.errors().stream().anyMatch(value -> value.contains("pénzneme nem egyezik")));
    }

    @Test
    void concurrentPrepareReservesEachDhlLineOnlyOnce() throws Exception {
        Shipment shipment = shipment("DAP");
        freight(shipment, "CONCURRENT", "6329", "1709", "8038");
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        Callable<Boolean> attempt = () -> {
            start.await();
            try {
                invoiceService.prepare(List.of(shipment.getId()), LocalDate.of(2026, 12, 1));
                return true;
            } catch (ResponseStatusException ex) {
                return false;
            }
        };
        Future<Boolean> first = executor.submit(attempt);
        Future<Boolean> second = executor.submit(attempt);
        start.countDown();
        int successes = (first.get(20, TimeUnit.SECONDS) ? 1 : 0) + (second.get(20, TimeUnit.SECONDS) ? 1 : 0);
        executor.shutdownNow();

        assertEquals(1, successes);
        assertEquals(1, invoiceLines.findByShipmentIdIn(List.of(shipment.getId())).size());
    }

    @Test
    void cancelledPreparedInvoiceReleasesCostsForANewOperation() {
        Shipment shipment = shipment("DAP");
        freight(shipment, "CANCEL", "6329", "1709", "8038");
        CustomerInvoiceService.Preview first = invoiceService.prepare(List.of(shipment.getId()), LocalDate.of(2026, 12, 1));

        invoiceService.cancel(first.invoiceId());
        CustomerInvoiceService.Preview replacement = invoiceService.prepare(
                List.of(shipment.getId()), LocalDate.of(2026, 12, 1));

        assertNotEquals(first.invoiceId(), replacement.invoiceId());
        assertEquals("CANCELLED", invoices.findById(first.invoiceId()).orElseThrow().getStatus());
        assertEquals(1, invoiceLines.findByShipmentIdIn(List.of(shipment.getId())).size());
    }

    @Test
    void pagedInvoiceListKeepsDatabasePaginationWithShipmentReferences() {
        Shipment firstShipment = shipment("DAP");
        Shipment secondShipment = shipment("DAP");
        legacyIssuedInvoice(firstShipment);
        legacyIssuedInvoice(secondShipment);

        org.springframework.data.domain.Page<CustomerInvoiceService.InvoiceView> page = invoiceService.listAdmin(
                org.springframework.data.domain.PageRequest.of(0, 1));

        assertEquals(1, page.getContent().size());
        assertTrue(page.getTotalElements() >= 2);
        assertEquals(1, page.getContent().getFirst().shipmentCount());
    }

    private Shipment shipment(String incoterm) {
        String suffix = UUID.randomUUID().toString();
        Account account = new Account("Teszt Kft", "billing-" + suffix + "@example.com", "hash", "CUSTOMER");
        account.update("Teszt Kft", "12345678-2-42", "Fő utca 1.", "Teszt Elek", account.getEmail(),
                "FIXED", new BigDecimal("1000"));
        account.updateCompanyProfile("Teszt Kft", "12345678-2-42", "Fő utca 1.", "Teszt Elek",
                "HU", "1051", "Budapest", "Fő utca 1.", null, null, "+3612345678",
                null, null, null, null, null, null, null, null, null, null);
        accounts.saveAndFlush(account);
        Shipment shipment = new Shipment(account, "key-" + suffix, "P", LocalDate.of(2026, 11, 1),
                "{\"countryCode\":\"HU\"}", "{\"countryCode\":\"US\",\"postalCode\":\"94703\"}",
                List.of(new Shipment.PackageInput(BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN)));
        shipment.complete("TRK-" + suffix.substring(0, 8), "DHL-" + suffix, List.of("piece"), new BigDecimal("8470"), "HUF");
        shipment.setCustoms("{\"customsDeclarable\":true,\"incoterm\":\"" + incoterm + "\"}");
        return shipments.saveAndFlush(shipment);
    }

    private DhlInvoiceShipmentLine freight(Shipment shipment, String invoiceNumber, String net, String tax, String gross) {
        return line(shipment, invoiceNumber, "P", "EXPRESS WORLDWIDE", net, tax, gross, "FREIGHT");
    }

    private DhlInvoiceShipmentLine duties(Shipment shipment, String invoiceNumber, String net, String tax,
                                           String gross, boolean dd) {
        DhlInvoiceShipmentLine line = line(shipment, invoiceNumber, "Z", "DUTIES & TAXES", net, tax, gross, "DUTIES_TAXES");
        if (dd) {
            line.addCharge(new DhlInvoiceCharge(line, 1, "XB", "IMPORT VAT", new BigDecimal("18682"), "Z", ZERO, ZERO, new BigDecimal("18682")));
            line.addCharge(new DhlInvoiceCharge(line, 2, "DD", "DUTY TAX PAID", new BigDecimal("2000"), "B", ZERO, ZERO, new BigDecimal("2000")));
            return lines.saveAndFlush(line);
        }
        return line;
    }

    private DhlInvoiceShipmentLine line(Shipment shipment, String invoiceNumber, String productCode, String productName,
                                        String net, String tax, String gross, String classification) {
        return line(shipment, invoiceNumber, productCode, productName, net, tax, gross, classification, "HUF");
    }

    private DhlInvoiceShipmentLine line(Shipment shipment, String invoiceNumber, String productCode, String productName,
                                        String net, String tax, String gross, String classification, String currency) {
        String unique = invoiceNumber + "-" + UUID.randomUUID();
        DhlInvoiceImport imported = imports.saveAndFlush(new DhlInvoiceImport(unique, null, unique, unique, "INVOICE",
                LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 8), currency, "A", unique + ".csv",
                hex(UUID.randomUUID()), null, null, null, null));
        return lines.saveAndFlush(new DhlInvoiceShipmentLine(imported, shipment, shipment.getMasterTrackingNumber(),
                shipment.getShipDate(), productCode, productName, 1, currency, new BigDecimal(net),
                new BigDecimal(gross), new BigDecimal(tax), null, null, classification, "MATCHED",
                hex(UUID.randomUUID()), "{}"));
    }

    private void markIssued(UUID invoiceId) {
        transactions.executeWithoutResult(status -> {
            CustomerInvoice invoice = invoices.findByIdForUpdate(invoiceId).orElseThrow();
            invoice.issued(1L, Math.abs(invoiceId.getMostSignificantBits()), "TEST-" + invoiceId, LocalDate.of(2026, 12, 1));
            invoiceLines.findByInvoiceId(invoiceId).forEach(CustomerInvoiceDhlLine::billed);
        });
    }

    private CustomerInvoice legacyIssuedInvoice(Shipment shipment) {
        BillingoPartnerService.PartnerSnapshot partner = new BillingoPartnerService.PartnerSnapshot(
                "Teszt Kft", "12345678-2-42", shipment.getAccount().getEmail(), "HU", "1051", "Budapest", "Fő utca 1.");
        CustomerInvoice invoice = new CustomerInvoice(shipment.getAccount(), "HUF", "BS-" + UUID.randomUUID().toString().replace("-", ""),
                write(partner), "[]", "{}", new BigDecimal("6000"), ZERO, new BigDecimal("6000"),
                new BigDecimal("6000"), LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 8));
        invoice.addShipment(new CustomerInvoiceShipment(invoice, shipment, "[]"));
        invoice.issued(1L, Math.abs(UUID.randomUUID().getMostSignificantBits()), "LEGACY-" + UUID.randomUUID(), LocalDate.of(2026, 12, 1));
        return invoices.saveAndFlush(invoice);
    }

    private BigDecimal amount(IncrementalBillingService.Selection selection, String category) {
        return selection.items().stream().filter(item -> category.equals(item.category()))
                .map(CustomerBillingBreakdownService.Item::amount).findFirst().orElse(ZERO);
    }
    private static BigDecimal sum(Collection<IncrementalBillingService.Selection> selections,
                                  java.util.function.Function<IncrementalBillingService.Selection, BigDecimal> value) {
        return selections.stream().map(value).reduce(ZERO, BigDecimal::add);
    }
    private String write(Object value) { try { return json.writeValueAsString(value); } catch (Exception ex) { throw new IllegalStateException(ex); } }
    private static String hex(UUID value) { return value.toString().replace("-", "") + value.toString().replace("-", ""); }

    @AfterAll static void stopDatabase() throws IOException { POSTGRES.close(); }
    private static EmbeddedPostgres postgres() {
        try { return EmbeddedPostgres.start(); }
        catch (IOException ex) { throw new ExceptionInInitializerError(ex); }
    }
}
