package hu.boltseged.billing.reconciliation;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.shipment.Shipment;
import hu.boltseged.shipment.ShipmentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class DhlInvoiceFileImporter {
    private final DhlInvoiceCsvParser parser;
    private final DhlInvoiceImportRepository imports;
    private final DhlInvoiceShipmentLineRepository lines;
    private final ShipmentRepository shipments;
    private final ObjectMapper json;

    public DhlInvoiceFileImporter(DhlInvoiceCsvParser parser, DhlInvoiceImportRepository imports,
                                  DhlInvoiceShipmentLineRepository lines, ShipmentRepository shipments,
                                  ObjectMapper json) {
        this.parser = parser; this.imports = imports; this.lines = lines; this.shipments = shipments; this.json = json;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public FileResult importCsv(String filename, byte[] bytes, UUID adminId) {
        String fileHash = DhlInvoiceCsvParser.fileDigest(bytes);
        var exact = imports.findByFileSha256(fileHash);
        if (exact.isPresent()) return FileResult.duplicate(filename, exact.get().getInvoiceNumber());

        DhlInvoiceCsvParser.ParsedInvoice parsed = parser.parse(bytes);
        var existing = imports.findByInvoiceIdentifier(parsed.invoiceIdentifier());
        if (existing.isPresent()) {
            if (existing.get().getContentFingerprint().equals(parsed.contentFingerprint()))
                return FileResult.duplicate(filename, existing.get().getInvoiceNumber());
            existing.get().conflict();
            imports.save(existing.get());
            return FileResult.conflict(filename, parsed.invoiceNumber(),
                    "A számla már létezik, de a pénzügyi tartalma eltér a korábban importálttól.");
        }

        DhlInvoiceImport invoice = imports.save(new DhlInvoiceImport(parsed.invoiceNumber(),
                parsed.originalInvoiceNumber(), parsed.invoiceIdentifier(), parsed.contentFingerprint(),
                parsed.invoiceType(), parsed.invoiceDate(), parsed.dueDate(), parsed.currency(),
                parsed.billingAccount(), filename, fileHash, parsed.headerTotalExclVat(),
                parsed.headerTotalInclVat(), parsed.headerTax(), adminId));

        Set<String> trackingNumbers = parsed.lines().stream().map(DhlInvoiceCsvParser.ParsedLine::shipmentNumber)
                .map(String::trim).collect(Collectors.toSet());
        Map<String, List<Shipment>> matching = shipments.findAllByMasterTrackingNumberIn(trackingNumbers).stream()
                .collect(Collectors.groupingBy(s -> s.getMasterTrackingNumber().trim()));
        int matched = 0;
        int unmatched = 0;
        Map<String, BigDecimal> totals = new TreeMap<>();
        for (DhlInvoiceCsvParser.ParsedLine parsedLine : parsed.lines()) {
            List<Shipment> candidates = matching.getOrDefault(parsedLine.shipmentNumber().trim(), List.of());
            Shipment shipment = candidates.size() == 1 ? candidates.getFirst() : null;
            String matchStatus = candidates.isEmpty() ? "UNMATCHED" : candidates.size() == 1 ? "MATCHED" : "REVIEW_REQUIRED";
            if (shipment == null) unmatched++; else matched++;
            DhlInvoiceShipmentLine line = new DhlInvoiceShipmentLine(invoice, shipment,
                    parsedLine.shipmentNumber().trim(), parsedLine.shipmentDate(), parsedLine.productCode(),
                    parsedLine.productName(), parsedLine.pieces(), parsedLine.currency(), parsedLine.amountExclVat(),
                    parsedLine.amountInclVat(), parsedLine.totalTax(), parsedLine.weightCharge(),
                    parsedLine.totalExtraCharges(), parsedLine.classification(), matchStatus,
                    parsedLine.stableRowIdentity(), writeJson(parsedLine.rawRow()));
            parsedLine.charges().forEach(charge -> line.addCharge(new DhlInvoiceCharge(line, charge.position(),
                    charge.code(), charge.name(), charge.charge(), charge.taxCode(), charge.tax(),
                    charge.discount(), charge.total())));
            lines.save(line);
            totals.merge(parsedLine.currency(), parsedLine.amountInclVat(), BigDecimal::add);
        }
        return FileResult.imported(filename, parsed.invoiceNumber(), parsed.lines().size(), matched, unmatched, totals);
    }

    private String writeJson(Map<String, String> value) {
        try { return json.writeValueAsString(value); }
        catch (Exception ex) { throw new IllegalArgumentException("A DHL CSV nyers soradata nem menthető.", ex); }
    }

    public record FileResult(String filename, String status, String invoiceNumber, int importedLines,
                             int matchedLines, int unmatchedLines, Map<String, BigDecimal> totals,
                             String error) {
        static FileResult imported(String file, String invoice, int lines, int matched, int unmatched,
                                   Map<String, BigDecimal> totals) {
            return new FileResult(file, "IMPORTED", invoice, lines, matched, unmatched, Map.copyOf(totals), null);
        }
        static FileResult duplicate(String file, String invoice) {
            return new FileResult(file, "DUPLICATE", invoice, 0, 0, 0, Map.of(), null);
        }
        static FileResult conflict(String file, String invoice, String error) {
            return new FileResult(file, "CONFLICT", invoice, 0, 0, 0, Map.of(), error);
        }
        static FileResult failed(String file, String error) {
            return new FileResult(file, "FAILED", null, 0, 0, 0, Map.of(), error);
        }
    }
}
