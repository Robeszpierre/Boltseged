package hu.boltseged.billing;

import hu.boltseged.account.Account;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CustomerBillingControllerTest {
    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void customerPdfHidesInternalBillingoConfigurationErrors() {
        Account account = new Account(null, "customer@example.com", "hash", "CUSTOMER");
        CustomerInvoiceService invoices = mock(CustomerInvoiceService.class);
        UUID invoiceId = UUID.randomUUID();
        when(invoices.downloadPdf(invoiceId, account.getId(), false))
                .thenThrow(new BillingoClient.BillingoException("A Billingo API-kulcs nincs beállítva.", false));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(account, null));

        ResponseStatusException exception = assertThrows(ResponseStatusException.class,
                () -> new CustomerBillingController(mock(CustomerBillingPortalService.class), invoices).pdf(invoiceId));

        assertEquals(HttpStatus.BAD_GATEWAY, exception.getStatusCode());
        assertEquals("A számla jelenleg nem tölthető le. Kérjük, próbáld meg később.", exception.getReason());
        assertFalse(exception.getReason().contains("API"));
    }

    @Test
    void customerPdfPreservesCrossAccountDenial() {
        Account account = new Account(null, "customer@example.com", "hash", "CUSTOMER");
        CustomerInvoiceService invoices = mock(CustomerInvoiceService.class);
        UUID invoiceId = UUID.randomUUID();
        ResponseStatusException denied = new ResponseStatusException(HttpStatus.NOT_FOUND, "Számla nem található.");
        when(invoices.downloadPdf(invoiceId, account.getId(), false)).thenThrow(denied);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(account, null));

        ResponseStatusException result = assertThrows(ResponseStatusException.class,
                () -> new CustomerBillingController(mock(CustomerBillingPortalService.class), invoices).pdf(invoiceId));

        assertSame(denied, result);
    }
}
