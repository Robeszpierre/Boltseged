package hu.boltseged.billing.reconciliation;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.account.Account;
import hu.boltseged.shipment.Shipment;
import hu.boltseged.shipment.ShipmentRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DhlInvoiceFileImporterTest {
    @Test
    void importsAndMatchesTrackingThenRejectsExactDuplicate() {
        DhlInvoiceImportRepository imports = mock(DhlInvoiceImportRepository.class);
        DhlInvoiceShipmentLineRepository lines = mock(DhlInvoiceShipmentLineRepository.class);
        ShipmentRepository shipments = mock(ShipmentRepository.class);
        Shipment shipment = shipment();
        AtomicReference<DhlInvoiceImport> saved = new AtomicReference<>();
        when(imports.findByFileSha256(anyString())).thenAnswer(invocation -> Optional.ofNullable(saved.get())
                .filter(value -> value.getFileSha256().equals(invocation.getArgument(0))));
        when(imports.findByInvoiceIdentifier(anyString())).thenReturn(Optional.empty());
        when(imports.save(any())).thenAnswer(invocation -> { DhlInvoiceImport value=invocation.getArgument(0); saved.set(value); return value; });
        when(shipments.findAllByMasterTrackingNumberIn(anyCollection())).thenReturn(List.of(shipment));
        when(lines.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        DhlInvoiceFileImporter importer = new DhlInvoiceFileImporter(new DhlInvoiceCsvParser(), imports, lines, shipments, new ObjectMapper());
        byte[] source = csv("8353").getBytes(StandardCharsets.UTF_8);

        var first = importer.importCsv("first.csv", source, UUID.randomUUID());
        var duplicate = importer.importCsv("copy.csv", source, UUID.randomUUID());

        assertEquals("IMPORTED", first.status());
        assertEquals(1, first.matchedLines());
        assertEquals("DUPLICATE", duplicate.status());
        verify(lines, times(1)).save(any());
    }

    @Test
    void sameInvoiceWithDifferentFinancialContentIsConflictAndNotAppended() {
        DhlInvoiceImportRepository imports = mock(DhlInvoiceImportRepository.class);
        DhlInvoiceShipmentLineRepository lines = mock(DhlInvoiceShipmentLineRepository.class);
        ShipmentRepository shipments = mock(ShipmentRepository.class);
        DhlInvoiceCsvParser parser = new DhlInvoiceCsvParser();
        var originalParsed = parser.parse(csv("8353").getBytes(StandardCharsets.UTF_8));
        DhlInvoiceImport existing = new DhlInvoiceImport(originalParsed.invoiceNumber(), null,
                originalParsed.invoiceIdentifier(), originalParsed.contentFingerprint(), "INVOICE", LocalDate.now(),
                LocalDate.now(), "HUF", "123", "old.csv", "a".repeat(64), null, null, null, null);
        when(imports.findByFileSha256(anyString())).thenReturn(Optional.empty());
        when(imports.findByInvoiceIdentifier(originalParsed.invoiceIdentifier())).thenReturn(Optional.of(existing));
        when(imports.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        DhlInvoiceFileImporter importer = new DhlInvoiceFileImporter(parser, imports, lines, shipments, new ObjectMapper());

        var result = importer.importCsv("changed.csv", csv("9000").getBytes(StandardCharsets.UTF_8), UUID.randomUUID());

        assertEquals("CONFLICT", result.status());
        assertEquals("CONFLICT", existing.getStatus());
        verifyNoInteractions(lines);
    }

    private static Shipment shipment() {
        Account account = new Account("A","a@example.com","hash","CUSTOMER");
        Shipment shipment = new Shipment(account,"key","P",LocalDate.now(),"{}","{}",
                List.of(new Shipment.PackageInput(BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ONE)));
        shipment.complete("8528284391","dhl",List.of("piece"),new BigDecimal("8000"),"HUF");
        return shipment;
    }
    private static String csv(String amount) {
        return "\"Line Type\",\"Invoice Number\",\"Invoice Date\",\"Due Date\",\"Currency\",\"Billing Account\",\"Shipment Number\",\"Shipment Date\",\"Product\",\"Product Name\",\"Pieces\",\"Total amount (excl. VAT)\",\"Total amount (incl. VAT)\",\"Total Tax\"\n" +
                "\"I\",\"BUDR0001\",\"2026-11-01\",\"2026-11-30\",\"HUF\",\"123\",\"\",\"\",\"\",\"\",\"\",\""+amount+"\",\""+amount+"\",\"0\"\n" +
                "\"S\",\"BUDR0001\",\"2026-11-01\",\"2026-11-30\",\"HUF\",\"123\",\"8528284391\",\"2026-10-28\",\"P\",\"EXPRESS WORLDWIDE\",\"1\",\""+amount+"\",\""+amount+"\",\"0\"\n";
    }
}
