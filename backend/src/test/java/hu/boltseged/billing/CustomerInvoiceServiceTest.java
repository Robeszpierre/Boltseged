package hu.boltseged.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.account.*;
import hu.boltseged.billing.reconciliation.*;
import hu.boltseged.shipment.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import org.mockito.ArgumentCaptor;

class CustomerInvoiceServiceTest {
    @Test
    void successfulIssuanceMarksShipmentBilledAndRepeatedClickCannotCreateDuplicate() throws Exception {
        Fixture fixture = new Fixture();
        when(fixture.client.createDocument(any())).thenReturn(fixture.documentResponse());

        CustomerInvoiceService.InvoiceView result = fixture.service.issue(fixture.invoice.getId(), UUID.randomUUID());

        assertEquals("ISSUED", result.status());
        assertEquals("INVOICED", fixture.shipment.getBillingStatus());
        verify(fixture.snapshot).billed(any());
        ArgumentCaptor<com.fasterxml.jackson.databind.node.ObjectNode> request = ArgumentCaptor.forClass(com.fasterxml.jackson.databind.node.ObjectNode.class);
        verify(fixture.client).createDocument(request.capture());
        assertEquals("invoice", request.getValue().path("type").asText());
        assertEquals("31035", request.getValue().path("items").get(0).path("unit_price").asText());
        assertEquals(CustomerInvoiceCalculator.EXPORT_EXEMPTION_COMMENT + "\n"
                + CustomerInvoiceCalculator.PORTAL_DETAILS_COMMENT, request.getValue().path("comment").asText());
        assertFalse(request.getValue().path("items").get(0).has("comment"));
        assertFalse(request.getValue().toString().contains("dhlEstimatedCost"));
        assertFalse(request.getValue().toString().contains("markup"));
        assertThrows(ResponseStatusException.class, () -> fixture.service.issue(fixture.invoice.getId(), UUID.randomUUID()));
        verify(fixture.client, times(1)).createDocument(any());
    }

    @Test
    void deterministicFailureDoesNotMarkShipmentBilled() throws Exception {
        Fixture fixture = new Fixture();
        when(fixture.client.createDocument(any())).thenThrow(new BillingoClient.BillingoException("A Billingo elutasította.", false));

        assertThrows(ResponseStatusException.class, () -> fixture.service.issue(fixture.invoice.getId(), UUID.randomUUID()));

        assertEquals("UNBILLED", fixture.shipment.getBillingStatus());
        assertEquals("FAILED", fixture.invoice.getStatus());
        verify(fixture.snapshot, never()).billed(any());
    }

    @Test
    void uncertainCreateIsRecoveredByStableVendorIdLookupWithoutSecondCreate() throws Exception {
        Fixture fixture = new Fixture();
        when(fixture.client.createDocument(any())).thenThrow(new BillingoClient.BillingoException("Bizonytalan válasz.", true));
        when(fixture.client.findDocumentByVendorId(fixture.invoice.getVendorId())).thenReturn(fixture.documentResponse());

        CustomerInvoiceService.InvoiceView result = fixture.service.issue(fixture.invoice.getId(), UUID.randomUUID());

        assertEquals("ISSUED", result.status());
        verify(fixture.client, times(1)).createDocument(any());
        verify(fixture.client, times(1)).findDocumentByVendorId(fixture.invoice.getVendorId());
    }

    @Test
    void incompleteProviderSuccessRemainsReconciliationRequiredAndCannotBeReissued() throws Exception {
        Fixture fixture = new Fixture();
        when(fixture.client.createDocument(any())).thenReturn(fixture.json.createObjectNode());

        assertThrows(ResponseStatusException.class,
                () -> fixture.service.issue(fixture.invoice.getId(), UUID.randomUUID()));

        assertEquals("RECONCILIATION_REQUIRED", fixture.invoice.getStatus());
        assertThrows(ResponseStatusException.class,
                () -> fixture.service.issue(fixture.invoice.getId(), UUID.randomUUID()));
        verify(fixture.client, times(1)).createDocument(any());
    }

    @Test
    void localPersistenceFailureAfterProviderSuccessRequiresReconciliation() throws Exception {
        Fixture fixture = new Fixture();
        when(fixture.client.createDocument(any())).thenReturn(fixture.documentResponse());
        when(fixture.lineReservations.findByInvoiceId(fixture.invoice.getId()))
                .thenReturn(List.of())
                .thenThrow(new IllegalStateException("database write failed"));

        assertThrows(ResponseStatusException.class,
                () -> fixture.service.issue(fixture.invoice.getId(), UUID.randomUUID()));

        assertEquals("RECONCILIATION_REQUIRED", fixture.invoice.getStatus());
        assertThrows(ResponseStatusException.class,
                () -> fixture.service.issue(fixture.invoice.getId(), UUID.randomUUID()));
        verify(fixture.client, times(1)).createDocument(any());
    }

    @Test
    void cancellingPreparedOperationReleasesOnlyReservedDhlLines() throws Exception {
        Fixture fixture = new Fixture();
        CustomerInvoiceDhlLine reservation = mock(CustomerInvoiceDhlLine.class);
        when(reservation.getStatus()).thenReturn("RESERVED");
        when(fixture.lineReservations.findByInvoiceId(fixture.invoice.getId())).thenReturn(List.of(reservation));

        CustomerInvoiceService.InvoiceView result = fixture.service.cancel(fixture.invoice.getId());

        assertEquals("CANCELLED", result.status());
        verify(fixture.lineReservations).deleteAll(List.of(reservation));
        verify(fixture.lineReservations).flush();
        assertThrows(ResponseStatusException.class,
                () -> fixture.service.issue(fixture.invoice.getId(), UUID.randomUUID()));
        verify(fixture.client, never()).createDocument(any());
    }

    @Test
    void uncertainOperationCannotReleaseReservations() throws Exception {
        Fixture fixture = new Fixture();
        fixture.invoice.uncertain("Ellenőrzés szükséges.");

        assertThrows(ResponseStatusException.class, () -> fixture.service.cancel(fixture.invoice.getId()));

        verify(fixture.lineReservations, never()).deleteAll(anyCollection());
    }

    @Test
    void crossAccountPdfAccessIsDeniedBeforeBillingoDownload() throws Exception {
        Fixture fixture = new Fixture();
        when(fixture.invoices.findDetailedById(fixture.invoice.getId())).thenReturn(Optional.of(fixture.invoice));
        assertThrows(ResponseStatusException.class,
                () -> fixture.service.downloadPdf(fixture.invoice.getId(), UUID.randomUUID(), false));
        verify(fixture.client, never()).downloadDocument(anyLong());
    }

    @Test
    void emailFailureCanBeRetriedWithoutCreatingAnotherInvoice() throws Exception {
        Fixture fixture = new Fixture();
        when(fixture.client.createDocument(any())).thenReturn(fixture.documentResponse());
        fixture.service.issue(fixture.invoice.getId(), UUID.randomUUID());
        when(fixture.client.sendDocument(eq(999L), anyList())).thenThrow(new BillingoClient.BillingoException("Küldési hiba.", false));

        assertThrows(ResponseStatusException.class, () -> fixture.service.sendEmail(fixture.invoice.getId()));

        assertEquals("ISSUED", fixture.invoice.getStatus());
        assertEquals("FAILED", fixture.invoice.getEmailStatus());
        verify(fixture.client, times(1)).createDocument(any());
    }

    @Test
    void restartMovesInterruptedDispatchToReconciliationRequired() throws Exception {
        Fixture fixture = new Fixture();
        fixture.invoice.dispatching();
        when(fixture.invoices.findByStatus("DISPATCHING")).thenReturn(List.of(fixture.invoice));

        fixture.service.recoverInterruptedOperations();

        assertEquals("RECONCILIATION_REQUIRED", fixture.invoice.getStatus());
    }

    @Test
    void previewGroupsMultipleShipmentsIntoOneCustomerCurrencyInvoice() throws Exception {
        Fixture fixture = new Fixture();
        Shipment second = new Shipment(fixture.account, "key-2", "P", LocalDate.of(2026, 11, 2), "{}", "{}",
                List.of(new Shipment.PackageInput(BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN)));
        second.complete("8528284392", "dhl-2", List.of("piece-2"), new BigDecimal("8470"), "HUF");
        ShipmentBillingSnapshot secondSnapshot = mock(ShipmentBillingSnapshot.class);
        when(secondSnapshot.usesNetPricingBasis()).thenReturn(true);
        CustomerBillingBreakdown firstBreakdown = mock(CustomerBillingBreakdown.class);
        CustomerBillingBreakdown secondBreakdown = mock(CustomerBillingBreakdown.class);
        when(firstBreakdown.getShipment()).thenReturn(fixture.shipment); when(firstBreakdown.getCurrency()).thenReturn("HUF");
        when(firstBreakdown.getTotalAmount()).thenReturn(new BigDecimal("10000")); when(firstBreakdown.getItemsJson()).thenReturn("[]");
        when(secondBreakdown.getShipment()).thenReturn(second); when(secondBreakdown.getCurrency()).thenReturn("HUF");
        when(secondBreakdown.getTotalAmount()).thenReturn(new BigDecimal("21035")); when(secondBreakdown.getItemsJson()).thenReturn("[]");
        when(fixture.shipments.findAllById(anyCollection())).thenReturn(List.of(fixture.shipment, second));
        when(fixture.snapshots.findByShipmentId(fixture.shipment.getId())).thenReturn(Optional.of(fixture.snapshot));
        when(fixture.snapshots.findByShipmentId(second.getId())).thenReturn(Optional.of(secondSnapshot));
        when(fixture.breakdownService.ensure(fixture.snapshot)).thenReturn(firstBreakdown);
        when(fixture.breakdownService.ensure(secondSnapshot)).thenReturn(secondBreakdown);
        when(fixture.reconciliation.calculate(second)).thenReturn(fixture.reconciled(second.getId()));
        when(fixture.calculator.calculateSources(anyList(), eq(fixture.settings))).thenReturn(new CustomerInvoiceCalculator.Result(
                List.of(), new BigDecimal("31035"), new BigDecimal("24437.01"), new BigDecimal("6597.99"),
                new BigDecimal("31035"), null, List.of()));
        when(fixture.incremental.selectAll(anyCollection())).thenReturn(Map.of(
                fixture.shipment.getId(), fixture.selection(fixture.shipment, new BigDecimal("10000")),
                second.getId(), fixture.selection(second, new BigDecimal("21035"))));

        List<CustomerInvoiceService.Preview> previews = fixture.service.preview(
                List.of(fixture.shipment.getId(), second.getId()), LocalDate.of(2026, 11, 30));

        assertEquals(1, previews.size());
        assertEquals(2, previews.getFirst().shipments().size());
        assertEquals(new BigDecimal("31035"), previews.getFirst().agreedCustomerTotal());
    }

    @Test
    void privatePersonWithoutTaxNumberIsEligibleInSharedInvoicePreview() throws Exception {
        Fixture fixture = new Fixture();
        fixture.account.setCustomerType("PRIVATE_PERSON");
        fixture.account.updateCompanyProfile("Gerlits Péterné", null, "1029 Budapest, Gyöngyvér utca 48.", null,
                "HU", "1029", "Budapest", "Másik utca 1.", null, null, null,
                null, null, null, null, null, null, null, null, null, null);
        BillingoPartnerService validator = new BillingoPartnerService(mock(AccountRepository.class), mock(BillingoClient.class),
                fixture.json, mock(TransactionTemplate.class));
        when(fixture.partners.validate(fixture.account)).thenAnswer(invocation -> validator.validate(fixture.account));
        when(fixture.shipments.findAllById(anyCollection())).thenReturn(List.of(fixture.shipment));
        when(fixture.incremental.selectAll(anyCollection())).thenReturn(Map.of(
                fixture.shipment.getId(), fixture.selection(fixture.shipment, new BigDecimal("10000"))));
        when(fixture.calculator.calculateSources(anyList(), eq(fixture.settings))).thenReturn(new CustomerInvoiceCalculator.Result(
                List.of(), new BigDecimal("10000"), new BigDecimal("10000"), BigDecimal.ZERO,
                new BigDecimal("10000"), null, List.of()));

        CustomerInvoiceService.Preview preview = fixture.service.preview(
                List.of(fixture.shipment.getId()), LocalDate.of(2026, 11, 30)).getFirst();
        assertTrue(preview.errors().isEmpty());
        assertTrue(preview.partner().privatePerson());
        assertNull(preview.partner().taxNumber());
    }

    private static class Fixture {
        final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        final ShipmentRepository shipments = mock(ShipmentRepository.class);
        final ShipmentBillingSnapshotRepository snapshots = mock(ShipmentBillingSnapshotRepository.class);
        final CustomerBillingBreakdownService breakdownService = mock(CustomerBillingBreakdownService.class);
        final CustomerBillingBreakdownRepository breakdowns = mock(CustomerBillingBreakdownRepository.class);
        final CustomerInvoiceRepository invoices = mock(CustomerInvoiceRepository.class);
        final CustomerInvoiceShipmentRepository reservations = mock(CustomerInvoiceShipmentRepository.class);
        final CustomerInvoiceDhlLineRepository lineReservations = mock(CustomerInvoiceDhlLineRepository.class);
        final IncrementalBillingService incremental = mock(IncrementalBillingService.class);
        final AccountRepository accounts = mock(AccountRepository.class);
        final BillingoSettingsRepository settingsRepository = mock(BillingoSettingsRepository.class);
        final BillingoPartnerService partners = mock(BillingoPartnerService.class);
        final BillingoClient client = mock(BillingoClient.class);
        final CustomerInvoiceCalculator calculator = mock(CustomerInvoiceCalculator.class);
        final BillingReconciliationService reconciliation = mock(BillingReconciliationService.class);
        final BillingoSettings settings = mock(BillingoSettings.class);
        final Account account = new Account("Minta Kft", "billing@example.com", "hash", "CUSTOMER");
        final Shipment shipment;
        final ShipmentBillingSnapshot snapshot = mock(ShipmentBillingSnapshot.class);
        final CustomerInvoice invoice;
        final CustomerInvoiceService service;

        Fixture() throws Exception {
            account.updateCompanyProfile("Minta Kft", "12345678-2-42", "Fő utca 1.", "Teszt Elek",
                    "HU", "1051", "Budapest", "Fő utca 1.", null, null, "+3612345678",
                    null, null, null, null, null, null, null, null, null, null);
            shipment = new Shipment(account, "key", "P", LocalDate.of(2026, 11, 1), "{}", "{}",
                    List.of(new Shipment.PackageInput(BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN)));
            shipment.complete("8528284391", "dhl", List.of("piece"), new BigDecimal("8470"), "HUF");
            BillingoPartnerService.PartnerSnapshot partner = new BillingoPartnerService.PartnerSnapshot("Minta Kft",
                    "12345678-2-42", "billing@example.com", "HU", "1051", "Budapest", "Fő utca 1.");
            List<CustomerInvoiceCalculator.InvoiceItem> items = List.of(new CustomerInvoiceCalculator.InvoiceItem(
                    "FREIGHT", "Nemzetközi csomagszállítás", new BigDecimal("31035"), "net", "27%",
                    new BigDecimal("27"), new BigDecimal("31035"), new BigDecimal("8379.45"),
                    new BigDecimal("39414.45"), List.of("8528284391")));
            invoice = new CustomerInvoice(account, "HUF", "BS-550e8400e29b41d4a716446655440000",
                    json.writeValueAsString(partner), json.writeValueAsString(items),
                    json.writeValueAsString(new CustomerInvoiceService.FrozenSettings(7L, 8L, "wire_transfer", "hu", false, "net")), new BigDecimal("31035"),
                    new BigDecimal("8379.45"), new BigDecimal("39414.45"), new BigDecimal("31035"),
                    CustomerInvoiceCalculator.EXPORT_EXEMPTION_COMMENT + "\n"
                            + CustomerInvoiceCalculator.PORTAL_DETAILS_COMMENT,
                    LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 8));
            CustomerBillingBreakdown breakdown = mock(CustomerBillingBreakdown.class);
            invoice.addShipment(new CustomerInvoiceShipment(invoice, shipment, snapshot, breakdown, "[]"));
            when(settings.isEnabled()).thenReturn(true); when(settings.getDocumentBlockId()).thenReturn(7L);
            when(snapshot.usesNetPricingBasis()).thenReturn(true);
            when(settings.getBankAccountId()).thenReturn(8L); when(settings.getPaymentMethod()).thenReturn("wire_transfer");
            when(settings.getLanguage()).thenReturn("hu"); when(settings.isAutomaticEmail()).thenReturn(false);
            when(settingsRepository.findById((short) 1)).thenReturn(Optional.of(settings));
            when(invoices.findByIdForUpdate(invoice.getId())).thenReturn(Optional.of(invoice));
            when(accounts.findByIdForBillingUpdate(account.getId())).thenReturn(Optional.of(account));
            when(partners.validate(account)).thenReturn(partner);
            when(partners.synchronize(account.getId())).thenReturn(new BillingoPartnerService.PartnerResult(42, partner));
            BillingReconciliationService.Calculation calculation = reconciled(shipment.getId());
            when(reconciliation.calculate(shipment)).thenReturn(calculation);
            when(lineReservations.findByInvoiceId(invoice.getId())).thenReturn(List.of());
            PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
            when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
            service = new CustomerInvoiceService(shipments, snapshots, breakdownService, breakdowns, invoices, reservations,
                    accounts, lineReservations, incremental, settingsRepository, partners, client, calculator,
                    reconciliation, json, new TransactionTemplate(manager));
        }
        IncrementalBillingService.Selection selection(Shipment value, BigDecimal total) {
            return new IncrementalBillingService.Selection(value, "HUF", List.of(mock(DhlInvoiceShipmentLine.class)),
                    List.of(new CustomerBillingBreakdownService.Item("FREIGHT", "Fuvar", total)),
                    new CustomerBillingBreakdownService.Parameters(value.getMasterTrackingNumber(), value.getShipDate(),
                            "HU", "1051", "P", null, 1, List.of(), null, null, null, List.of()),
                    total.subtract(new BigDecimal("1000")), new BigDecimal("1000"), BigDecimal.ZERO,
                    total, true, false, "UNBILLED", List.of());
        }
        BillingReconciliationService.Calculation reconciled(UUID shipmentId) {
            return new BillingReconciliationService.Calculation(
                    shipmentId, "HUF", Map.of("HUF", new BigDecimal("29035")), new BigDecimal("8353"),
                    new BigDecimal("20682"), BigDecimal.ZERO, new BigDecimal("29035"), new BigDecimal("29035"),
                    BigDecimal.ZERO, "FIXED", new BigDecimal("1000"), false, new BigDecimal("1000"),
                    new BigDecimal("2000"), new BigDecimal("1000"), new BigDecimal("31035"), new BigDecimal("2000"),
                    "RECONCILED", true, false, new BigDecimal("29035"), new BigDecimal("31035"), null, null,
                    null, List.of(), List.of("DHL-1"));
        }
        com.fasterxml.jackson.databind.JsonNode documentResponse() {
            return json.createObjectNode().put("id", 999).put("invoice_number", "2026-000001")
                    .put("invoice_date", "2026-11-30").set("partner", json.createObjectNode().put("id", 42));
        }
    }
}
