package hu.boltseged.billing;

import hu.boltseged.account.Account;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.UUID;

@RestController
@RequestMapping("/api/admin/billing/customer-invoice-batches")
public class BillingBatchController {
    private final BillingBatchService service;
    private final BillingBatchWorker worker;
    public BillingBatchController(BillingBatchService service, BillingBatchWorker worker) { this.service = service; this.worker = worker; }

    @PostMapping("/preview")
    BillingBatchService.BatchView preview(@RequestBody PreviewRequest request) { return service.preview(current(), request.fulfillmentDate()); }
    @PostMapping("/{id}/confirm")
    BillingBatchService.BatchView confirm(@PathVariable UUID id) { BillingBatchService.BatchView view = service.confirm(id); worker.start(id); return view; }
    @GetMapping("/{id}") BillingBatchService.BatchView get(@PathVariable UUID id) { return service.get(id); }
    @GetMapping("/latest") java.util.Optional<BillingBatchService.BatchView> latest() { return service.latest(); }
    @PostMapping("/items/{itemId}/retry")
    BillingBatchService.BatchView retry(@PathVariable UUID itemId) { UUID batchId = service.retry(itemId); worker.start(batchId); return service.get(batchId); }
    private Account current() { return (Account) SecurityContextHolder.getContext().getAuthentication().getPrincipal(); }
    public record PreviewRequest(LocalDate fulfillmentDate) {}
}
