package hu.boltseged.billing;

import hu.boltseged.account.Account;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import org.springframework.data.domain.*;
import org.springframework.http.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api/admin/billing/customer-invoices")
public class CustomerInvoiceAdminController {
    private final CustomerInvoiceService service;
    private final BillingBatchRepository batches;
    public CustomerInvoiceAdminController(CustomerInvoiceService service, BillingBatchRepository batches) {
        this.service = service; this.batches = batches;
    }

    @PostMapping("/preview")
    List<CustomerInvoiceService.Preview> preview(@Valid @RequestBody SelectionRequest request) {
        return service.preview(request.shipmentIds(), request.fulfillmentDate());
    }
    @PostMapping("/prepare")
    CustomerInvoiceService.Preview prepare(@Valid @RequestBody SelectionRequest request) {
        rejectWhileBatchActive();
        return service.prepare(request.shipmentIds(), request.fulfillmentDate());
    }
    @PostMapping("/{id}/issue")
    CustomerInvoiceService.InvoiceView issue(@PathVariable UUID id) { rejectWhileBatchActive(); return service.issue(id, current().getId()); }
    @PostMapping("/{id}/reconcile")
    CustomerInvoiceService.InvoiceView reconcile(@PathVariable UUID id) { return service.reconcile(id, current().getId()); }
    @PostMapping("/{id}/send")
    CustomerInvoiceService.InvoiceView send(@PathVariable UUID id) { return service.sendEmail(id); }
    @PostMapping("/{id}/cancel")
    CustomerInvoiceService.InvoiceView cancel(@PathVariable UUID id) { return service.cancel(id); }
    @GetMapping
    Page<CustomerInvoiceService.InvoiceView> list(@RequestParam(defaultValue = "0") int page,
                                                   @RequestParam(defaultValue = "20") int size) {
        return service.listAdmin(PageRequest.of(page, Math.min(Math.max(size, 1), 100)));
    }
    @GetMapping("/{id}/pdf")
    ResponseEntity<byte[]> pdf(@PathVariable UUID id) {
        byte[] bytes = service.downloadPdf(id, current().getId(), true);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=szamla-" + id + ".pdf").body(bytes);
    }
    private Account current() { return (Account) SecurityContextHolder.getContext().getAuthentication().getPrincipal(); }
    private void rejectWhileBatchActive() {
        if (batches.existsByStatusIn(List.of("QUEUED", "RUNNING")))
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.CONFLICT,
                    "Tömeges számlakiállítás folyamatban van; a kézi számlázás átmenetileg nem indítható.");
    }
    public record SelectionRequest(@NotEmpty List<UUID> shipmentIds, LocalDate fulfillmentDate) {}
}
