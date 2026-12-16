package hu.boltseged.account;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class AccountBillingExclusionPostgresTest {
    private static final EmbeddedPostgres POSTGRES = postgres();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "");
    }

    @Autowired MockMvc mvc;
    @Autowired AccountRepository accounts;
    @Autowired EntityManager entityManager;

    @Test
    void patchAndAdminEditUpdateExclusionThroughRealPessimisticLock() throws Exception {
        Account customer = accounts.saveAndFlush(new Account("Teszt Kft", "exclude-test@example.com", "hash", "CUSTOMER"));
        Account admin = new Account("Admin", "admin-exclusion@example.com", "hash", "ADMIN");
        var authentication = new UsernamePasswordAuthenticationToken(admin, null,
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));

        mvc.perform(patch("/api/admin/accounts/{id}/billing-excluded", customer.getId())
                        .param("value", "true").with(authentication(authentication)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerBillingExcluded").value(true));
        entityManager.clear();
        assertTrue(accounts.findById(customer.getId()).orElseThrow().isCustomerBillingExcluded());

        mvc.perform(patch("/api/admin/accounts/{id}/billing-excluded", customer.getId())
                        .param("value", "false").with(authentication(authentication)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerBillingExcluded").value(false));
        entityManager.clear();
        assertFalse(accounts.findById(customer.getId()).orElseThrow().isCustomerBillingExcluded());

        String update = """
                {"companyName":"Teszt Kft","taxNumber":null,"billingAddress":null,"contactName":"Kapcsolattartó",
                 "email":"exclude-test@example.com","password":"","pricingType":"FIXED","pricingValue":1000,
                 "customerBillingExcluded":true}
                """;
        mvc.perform(put("/api/admin/accounts/{id}", customer.getId())
                        .contentType(MediaType.APPLICATION_JSON).content(update).with(authentication(authentication)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customerBillingExcluded").value(true))
                .andExpect(jsonPath("$.pricingValue").value(new BigDecimal("1000")));
        entityManager.clear();
        assertTrue(accounts.findById(customer.getId()).orElseThrow().isCustomerBillingExcluded());
    }

    @AfterAll
    static void stopDatabase() throws IOException {
        POSTGRES.close();
    }

    private static EmbeddedPostgres postgres() {
        try {
            return EmbeddedPostgres.start();
        } catch (IOException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }
}
