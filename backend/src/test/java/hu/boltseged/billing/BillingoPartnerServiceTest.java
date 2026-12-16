package hu.boltseged.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.account.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BillingoPartnerServiceTest {
    @Test
    void createsPartnerOnceThenReusesPersistedPartnerId() {
        AccountRepository accounts = mock(AccountRepository.class);
        BillingoClient client = mock(BillingoClient.class);
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        Account account = new Account("Minta Kft", "billing@example.com", "hash", "CUSTOMER");
        account.updateCompanyProfile("Minta Kft", "12345678-2-42", "Fő utca 1.", "Teszt Elek",
                "HU", "1051", "Budapest", "Fő utca 1.", null, null, "+3612345678",
                null, null, null, null, null, null, null, null, null, null);
        when(accounts.findByIdForBillingUpdate(account.getId())).thenReturn(Optional.of(account));
        when(accounts.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(client.createPartner(any())).thenReturn(new ObjectMapper().createObjectNode().put("id", 42));
        BillingoPartnerService service = new BillingoPartnerService(accounts, client, new ObjectMapper(), new TransactionTemplate(manager));

        assertEquals(42, service.synchronize(account.getId()).partnerId());
        assertEquals(42, service.synchronize(account.getId()).partnerId());
        verify(client, times(1)).createPartner(any());
        verify(client, never()).updatePartner(anyLong(), any());
    }
}
