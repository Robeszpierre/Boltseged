package hu.boltseged.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.account.Account;
import hu.boltseged.billing.reconciliation.*;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/admin/billing/dhl-invoices")
public class DhlInvoiceAdminController {
    private final DhlInvoiceImportService importService;
    private final DhlInvoiceImportJobRepository jobs;
    private final DhlInvoiceImportRepository imports;
    private final DhlInvoiceShipmentLineRepository lines;
    private final BillingReconciliationService reconciliation;
    private final ObjectMapper json;

    public DhlInvoiceAdminController(DhlInvoiceImportService importService, DhlInvoiceImportJobRepository jobs,
                                     DhlInvoiceImportRepository imports, DhlInvoiceShipmentLineRepository lines,
                                     BillingReconciliationService reconciliation, ObjectMapper json) {
        this.importService = importService; this.jobs = jobs; this.imports = imports; this.lines = lines;
        this.reconciliation = reconciliation; this.json = json;
    }

    @PostMapping("/imports")
    @ResponseStatus(HttpStatus.ACCEPTED)
    JobAccepted upload(@RequestParam("files") List<MultipartFile> files) {
        DhlInvoiceImportJob job = importService.submit(files, current().getId());
        return new JobAccepted(job.getId(), job.getStatus());
    }

    @GetMapping("/imports/{jobId}")
    JobView job(@PathVariable UUID jobId) {
        DhlInvoiceImportJob job = jobs.findById(jobId).orElseThrow();
        return JobView.from(job, json);
    }

    @GetMapping
    Page<InvoiceView> list(@RequestParam(required = false) String invoiceNumber,
                           @RequestParam(required = false) String invoiceType,
                           @RequestParam(required = false) String shipmentNumber,
                           @RequestParam(required = false) String matchingStatus,
                           @RequestParam(required = false) LocalDate from,
                           @RequestParam(required = false) LocalDate to,
                           Pageable pageable) {
        Page<DhlInvoiceImport> page = imports.search(invoicePattern(invoiceNumber), blank(invoiceType), blank(shipmentNumber),
                blank(matchingStatus), from, to, pageable);
        Map<UUID, List<DhlInvoiceShipmentLine>> grouped = lines.findByInvoiceImportIdIn(page.getContent().stream().map(DhlInvoiceImport::getId).toList())
                .stream().collect(Collectors.groupingBy(line -> line.getInvoiceImport().getId()));
        return page.map(invoice -> InvoiceView.from(invoice, grouped.getOrDefault(invoice.getId(), List.of())));
    }

    @GetMapping("/{invoiceId}")
    InvoiceDetail invoice(@PathVariable UUID invoiceId) {
        DhlInvoiceImport invoice = imports.findById(invoiceId).orElseThrow();
        List<DhlInvoiceShipmentLine> source = lines.findByInvoiceImportIdOrderByShipmentNumberAsc(invoiceId);
        return new InvoiceDetail(InvoiceView.from(invoice, source), source.stream().map(LineView::from).toList());
    }

    @GetMapping("/unmatched")
    Page<UnmatchedLineView> unmatched(@RequestParam(required = false) String trackingNumber,
                                      @RequestParam(required = false) String invoiceNumber,
                                      @PageableDefault(size = 20) Pageable pageable) {
        return lines.searchUnmatched(invoicePattern(trackingNumber), invoicePattern(invoiceNumber), pageable)
                .map(UnmatchedLineView::from);
    }

    @PostMapping("/rematch")
    BillingReconciliationService.RematchResult rematch() { return reconciliation.rematch(); }

    private static Account current() { return (Account) SecurityContextHolder.getContext().getAuthentication().getPrincipal(); }
    private static String blank(String value) { return value == null || value.isBlank() ? null : value.trim(); }
    private static String invoicePattern(String value) {
        String normalized = blank(value);
        return normalized == null ? null : "%" + normalized.toLowerCase(Locale.ROOT) + "%";
    }
    private static BigDecimal sum(List<DhlInvoiceShipmentLine> source) {
        return source.stream().map(DhlInvoiceShipmentLine::getAmountInclVat).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public record JobAccepted(UUID jobId, String status) {}
    public record JobView(UUID id, String status, Instant submittedAt, Instant startedAt, Instant completedAt,
                          int processedFiles, int newInvoices, int duplicateInvoices, int importedLines,
                          int matchedLines, int unmatchedLines, int conflictingInvoices, int failedFiles,
                          JsonNode totalsByCurrency, JsonNode fileResults) {
        static JobView from(DhlInvoiceImportJob job, ObjectMapper json) {
            try { return new JobView(job.getId(), job.getStatus(), job.getSubmittedAt(), job.getStartedAt(), job.getCompletedAt(),
                    job.getProcessedFiles(), job.getNewInvoices(), job.getDuplicateInvoices(), job.getImportedLines(),
                    job.getMatchedLines(), job.getUnmatchedLines(), job.getConflictingInvoices(), job.getFailedFiles(),
                    json.readTree(job.getTotalsByCurrency()), json.readTree(job.getFileResults())); }
            catch (Exception ex) { throw new IllegalStateException("Az importeredmény nem olvasható.", ex); }
        }
    }
    public record InvoiceView(UUID id, String invoiceNumber, String originalInvoiceNumber, String invoiceType,
                              LocalDate invoiceDate, LocalDate dueDate, String currency, String billingAccount,
                              BigDecimal headerTotalExclVat, BigDecimal headerTotalInclVat, BigDecimal headerTax,
                              BigDecimal shipmentLineTotal, BigDecimal discrepancy, long matchedLines,
                              long unmatchedLines, String status, Instant importedAt, String originalFilename) {
        static InvoiceView from(DhlInvoiceImport invoice, List<DhlInvoiceShipmentLine> lines) {
            BigDecimal lineTotal = sum(lines);
            BigDecimal discrepancy = invoice.getHeaderTotalInclVat() == null ? null : invoice.getHeaderTotalInclVat().subtract(lineTotal);
            return new InvoiceView(invoice.getId(), invoice.getInvoiceNumber(), invoice.getOriginalInvoiceNumber(),
                    invoice.getInvoiceType(), invoice.getInvoiceDate(), invoice.getDueDate(), invoice.getCurrency(),
                    invoice.getBillingAccount(), invoice.getHeaderTotalExclVat(), invoice.getHeaderTotalInclVat(),
                    invoice.getHeaderTax(), lineTotal, discrepancy,
                    lines.stream().filter(line -> "MATCHED".equals(line.getMatchingStatus())).count(),
                    lines.stream().filter(line -> !"MATCHED".equals(line.getMatchingStatus())).count(),
                    invoice.getStatus(), invoice.getImportedAt(), invoice.getOriginalFilename());
        }
    }
    public record InvoiceDetail(InvoiceView invoice, List<LineView> lines) {}
    public record UnmatchedLineView(UUID id, String invoiceNumber, String shipmentNumber, String productCode,
                                    String productName, String currency, BigDecimal amountInclVat) {
        static UnmatchedLineView from(DhlInvoiceShipmentLine line) {
            return new UnmatchedLineView(line.getId(), line.getInvoiceImport().getInvoiceNumber(),
                    line.getShipmentNumber(), line.getProductCode(), line.getProductName(), line.getCurrency(),
                    line.getAmountInclVat());
        }
    }
    public record LineView(UUID id, UUID invoiceId, String invoiceNumber, String shipmentNumber, UUID shipmentId,
                           LocalDate shipmentDate, String productCode, String productName, String classification,
                           String matchingStatus, String currency, BigDecimal amountExclVat, BigDecimal totalTax,
                           BigDecimal amountInclVat, BigDecimal weightCharge, BigDecimal totalExtraCharges,
                           List<BillingReconciliationService.ChargeView> charges) {
        static LineView from(DhlInvoiceShipmentLine line) {
            return new LineView(line.getId(), line.getInvoiceImport().getId(), line.getInvoiceImport().getInvoiceNumber(),
                    line.getShipmentNumber(), line.getShipment() == null ? null : line.getShipment().getId(),
                    line.getShipmentDate(), line.getProductCode(), line.getProductName(), line.getLineClassification(),
                    line.getMatchingStatus(), line.getCurrency(), line.getAmountExclVat(), line.getTotalTax(),
                    line.getAmountInclVat(), line.getWeightCharge(), line.getTotalExtraCharges(),
                    line.getCharges().stream().map(charge -> new BillingReconciliationService.ChargeView(charge.getPosition(),
                            charge.getCode(), charge.getName(), charge.getCharge(), charge.getTaxCode(), charge.getTax(),
                            charge.getDiscount(), charge.getTotal())).toList());
        }
    }
}
