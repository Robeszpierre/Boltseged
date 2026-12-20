package hu.boltseged.account;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AccountIdentificationTest {
    @Test
    void registeredCompanyNameIsTheBillingNameAndPrimaryDisplayName() {
        Account account = new Account("  Teszt Kft  ", "customer@example.com", "hash", "CUSTOMER");
        account.updateCompanyProfile("  Teszt Kft  ", "12345678-1-42", null, "Kiss Péter");

        assertEquals("Teszt Kft", account.getBillingName());
        assertEquals("Teszt Kft", account.getDisplayName());
    }

    @Test
    void individualCustomerFallsBackToContactNameAndThenEmail() {
        Account individual = new Account(null, "individual@example.com", "hash", "CUSTOMER");
        individual.updateCompanyProfile(null, null, null, "  Nagy Anna Mária  ");
        Account emailOnly = new Account(null, "email-only@example.com", "hash", "CUSTOMER");

        assertNull(individual.getBillingName());
        assertEquals("Nagy Anna Mária", individual.getDisplayName());
        assertEquals("email-only@example.com", emailOnly.getDisplayName());
    }
}
