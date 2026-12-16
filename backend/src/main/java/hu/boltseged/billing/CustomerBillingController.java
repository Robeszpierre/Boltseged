package hu.boltseged.billing;

import hu.boltseged.account.Account;
import org.springframework.data.domain.*;
import org.springframework.http.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.UUID;

@RestController
@RequestMapping("/api/billing")
public class CustomerBillingController {
    private final CustomerBillingPortalService portal;
    private final CustomerInvoiceService invoices;
    public CustomerBillingController(CustomerBillingPortalService portal, CustomerInvoiceService invoices) {
        this.portal = portal; this.invoices = invoices;
    }

    @GetMapping("/shipments")
    Page<CustomerBillingPortalService.ShipmentBillingRow> shipments(@RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to, @RequestParam(required = false) String tracking,
            @RequestParam(required = false) String billingStatus, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return portal.shipmentPage(current(), from, to, tracking, billingStatus,
                PageRequest.of(page, Math.min(Math.max(size, 1), 100)));
    }
    @GetMapping("/shipments/{id}") CustomerBillingPortalService.ShipmentBillingDetail shipment(@PathVariable UUID id) { return portal.shipmentDetail(current(), id); }
    @GetMapping("/summary") CustomerBillingPortalService.Summary summary(@RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to) { return portal.summary(current(), from, to); }
    @GetMapping("/invoices") Page<CustomerInvoiceService.InvoiceView> invoiceList(@RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) { return portal.invoicePage(current(), PageRequest.of(page, Math.min(Math.max(size, 1), 100))); }
    @GetMapping("/invoices/{id}") CustomerBillingPortalService.InvoiceDetail invoice(@PathVariable UUID id) { return portal.invoiceDetail(current(), id); }
    @GetMapping("/invoices/{id}/pdf") ResponseEntity<byte[]> pdf(@PathVariable UUID id) {
        try {
            byte[] bytes = invoices.downloadPdf(id, current().getId(), false);
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=szamla-" + id + ".pdf").body(bytes);
        } catch (BillingoClient.BillingoException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "A számla jelenleg nem tölthető le. Kérjük, próbáld meg később.");
        }
    }
    @GetMapping(value = "/invoices/{id}/shipments.csv", produces = "text/csv") ResponseEntity<byte[]> csv(@PathVariable UUID id) {
        return ResponseEntity.ok().contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=szamla-kuldemenyek-" + id + ".csv")
                .body(portal.invoiceCsv(current(), id));
    }
    private Account current() { return (Account) SecurityContextHolder.getContext().getAuthentication().getPrincipal(); }
}
