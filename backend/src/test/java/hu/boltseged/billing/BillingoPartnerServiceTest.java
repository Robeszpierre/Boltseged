package hu.boltseged.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.account.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;

import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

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
        account.updateCompanyProfile("Minta Kft", "12345678-2-42", "1051 Budapest, Fő utca 1.", "Teszt Elek",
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

    @ParameterizedTest
    @MethodSource("addresses")
    void previewAndPartnerPayloadUseParsedBillingAddress(String source, String postal, String city, String street) {
        AccountRepository accounts = mock(AccountRepository.class);
        BillingoClient client = mock(BillingoClient.class);
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        Account account = new Account("Minta Kft", "billing@example.com", "hash", "CUSTOMER");
        account.updateCompanyProfile("Minta Kft", "12345678-2-42", source, "Teszt Elek",
                "HU", "9999", "Másikváros", "Feladó utca 1.", null, null, "+3612345678",
                "Másik cég", null, "HU", "8888", "Pickupváros", "Pickup utca 2.", null, null, null, null);
        when(accounts.findByIdForBillingUpdate(account.getId())).thenReturn(Optional.of(account));
        when(accounts.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(client.createPartner(any())).thenReturn(new ObjectMapper().createObjectNode().put("id", 42));
        BillingoPartnerService service = new BillingoPartnerService(accounts, client, new ObjectMapper(), new TransactionTemplate(manager));

        BillingoPartnerService.PartnerSnapshot preview = service.validate(account);
        assertEquals(postal, preview.postalCode());
        assertEquals(city, preview.city());
        assertEquals(street, preview.address());
        service.synchronize(account.getId());
        ArgumentCaptor<com.fasterxml.jackson.databind.node.ObjectNode> payload = ArgumentCaptor.forClass(com.fasterxml.jackson.databind.node.ObjectNode.class);
        verify(client).createPartner(payload.capture());
        var address = payload.getValue().path("address");
        assertEquals("HU", address.path("country_code").asText());
        assertEquals(postal, address.path("post_code").asText());
        assertEquals(city, address.path("city").asText());
        assertEquals(street, address.path("address").asText());
        assertEquals("12345678-2-42", payload.getValue().path("taxcode").asText());
        assertFalse(payload.getValue().has("tax_type"));
    }

    static Stream<Arguments> addresses() {
        return Stream.of(
                Arguments.of("4232 Geszteréd, Kossuth utca 160. F ép.", "4232", "Geszteréd", "Kossuth utca 160. F ép."),
                Arguments.of("1135 Budapest, Szent László út 48-50 A 2/12", "1135", "Budapest", "Szent László út 48-50 A 2/12"),
                Arguments.of("2724, Újlengyel, Nyári Pál utca 15", "2724", "Újlengyel", "Nyári Pál utca 15"),
                Arguments.of("1039 Budapest\nKirályok útja 299.", "1039", "Budapest", "Királyok útja 299."),
                Arguments.of("Dorozsmai u. 43/b\nBudapest 1142", "1142", "Budapest", "Dorozsmai u. 43/b"),
                Arguments.of("1224 Budapest Barackos út 179.", "1224", "Budapest", "Barackos út 179."));
    }

    @Test
    void invalidBillingAddressBlocksInsteadOfUsingSenderAddress() {
        BillingoPartnerService service = new BillingoPartnerService(mock(AccountRepository.class), mock(BillingoClient.class),
                new ObjectMapper(), mock(TransactionTemplate.class));
        Account account = new Account("Minta Kft", "billing@example.com", "hash", "CUSTOMER");
        account.updateCompanyProfile("Minta Kft", "12345678-2-42", "értelmezhetetlen cím", "Teszt Elek",
                "HU", "1051", "Budapest", "Feladó utca 1.", null, null, "+3612345678",
                null, null, null, null, null, null, null, null, null, null);
        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> service.validate(account));
        assertTrue(error.getReason().contains("számlázási cím nem bontható"));
    }

    @Test
    void privatePersonWithoutTaxNumberCanSynchronizeWithoutTaxcode() {
        AccountRepository accounts = mock(AccountRepository.class);
        BillingoClient client = mock(BillingoClient.class);
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        Account account = new Account("Gerlits Péterné", "person@example.com", "hash", "CUSTOMER");
        account.setCustomerType("PRIVATE_PERSON");
        account.updateCompanyProfile("Gerlits Péterné", null, "1029 Budapest, Gyöngyvér utca 48.", null,
                "HU", "1029", "Budapest", "Másik utca 1.", null, null, null,
                null, null, null, null, null, null, null, null, null, null);
        when(accounts.findByIdForBillingUpdate(account.getId())).thenReturn(Optional.of(account));
        when(accounts.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(client.createPartner(any())).thenReturn(new ObjectMapper().createObjectNode().put("id", 42));
        BillingoPartnerService service = new BillingoPartnerService(accounts, client, new ObjectMapper(), new TransactionTemplate(manager));

        assertTrue(service.validate(account).privatePerson());
        service.synchronize(account.getId());
        ArgumentCaptor<com.fasterxml.jackson.databind.node.ObjectNode> payload = ArgumentCaptor.forClass(com.fasterxml.jackson.databind.node.ObjectNode.class);
        verify(client).createPartner(payload.capture());
        assertEquals("NO_TAX_NUMBER", payload.getValue().path("tax_type").asText());
        assertFalse(payload.getValue().has("taxcode"));
        assertEquals("Gyöngyvér utca 48.", payload.getValue().path("address").path("address").asText());
    }

    @Test
    void businessWithoutTaxNumberIsStillBlocked() {
        BillingoPartnerService service = new BillingoPartnerService(mock(AccountRepository.class), mock(BillingoClient.class),
                new ObjectMapper(), mock(TransactionTemplate.class));
        Account account = new Account("Minta Kft", "billing@example.com", "hash", "CUSTOMER");
        account.updateCompanyProfile("Minta Kft", null, "1029 Budapest, Gyöngyvér utca 48.", null,
                "HU", "1029", "Budapest", "Másik utca 1.", null, null, null,
                null, null, null, null, null, null, null, null, null, null);
        assertEquals("BUSINESS", account.getCustomerType());
        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> service.validate(account));
        assertTrue(error.getReason().contains("adószám kötelező"));
    }

    @Test
    void existingPartnerReceivesPrivatePersonUpdateWithoutTaxcode() {
        AccountRepository accounts = mock(AccountRepository.class);
        BillingoClient client = mock(BillingoClient.class);
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        Account account = new Account("Minta Név", "person@example.com", "hash", "CUSTOMER");
        account.completeBillingoPartnerSync(42L, "former-business-fingerprint");
        account.setCustomerType("PRIVATE_PERSON");
        account.updateCompanyProfile("Minta Név", null, "1029 Budapest, Gyöngyvér utca 48.", null,
                "HU", "1029", "Budapest", "Másik utca 1.", null, null, null,
                null, null, null, null, null, null, null, null, null, null);
        when(accounts.findByIdForBillingUpdate(account.getId())).thenReturn(Optional.of(account));
        when(accounts.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(client.updatePartner(eq(42L), any())).thenReturn(new ObjectMapper().createObjectNode().put("id", 42));
        BillingoPartnerService service = new BillingoPartnerService(accounts, client, new ObjectMapper(), new TransactionTemplate(manager));

        assertEquals(42, service.synchronize(account.getId()).partnerId());
        ArgumentCaptor<com.fasterxml.jackson.databind.node.ObjectNode> payload = ArgumentCaptor.forClass(com.fasterxml.jackson.databind.node.ObjectNode.class);
        verify(client).updatePartner(eq(42L), payload.capture());
        assertEquals("NO_TAX_NUMBER", payload.getValue().path("tax_type").asText());
        assertFalse(payload.getValue().has("taxcode"));
    }

    @Test
    void privatePersonSyncStopsIfBillingoStillReturnsOldTaxcode() {
        AccountRepository accounts = mock(AccountRepository.class);
        BillingoClient client = mock(BillingoClient.class);
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        Account account = new Account("Minta Név", "person@example.com", "hash", "CUSTOMER");
        account.setCustomerType("PRIVATE_PERSON");
        account.updateCompanyProfile("Minta Név", null, "1029 Budapest, Gyöngyvér utca 48.", null,
                "HU", "1029", "Budapest", "Másik utca 1.", null, null, null,
                null, null, null, null, null, null, null, null, null, null);
        when(accounts.findByIdForBillingUpdate(account.getId())).thenReturn(Optional.of(account));
        when(accounts.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(client.createPartner(any())).thenReturn(new ObjectMapper().createObjectNode()
                .put("id", 42).put("taxcode", "12345678-2-42"));
        BillingoPartnerService service = new BillingoPartnerService(accounts, client, new ObjectMapper(), new TransactionTemplate(manager));

        assertThrows(ResponseStatusException.class, () -> service.synchronize(account.getId()));
        assertEquals("REVIEW_REQUIRED", account.getBillingoPartnerSyncStatus());
    }
}
