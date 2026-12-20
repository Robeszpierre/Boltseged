package hu.boltseged.billing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hu.boltseged.account.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

@Service
public class BillingoPartnerService {
    private final AccountRepository accounts;
    private final BillingoClient client;
    private final ObjectMapper json;
    private final TransactionTemplate transactions;

    public BillingoPartnerService(AccountRepository accounts, BillingoClient client, ObjectMapper json,
                                  TransactionTemplate transactions) {
        this.accounts = accounts; this.client = client; this.json = json; this.transactions = transactions;
    }

    public PartnerResult synchronize(UUID accountId) {
        Plan plan = transactions.execute(status -> plan(accountId));
        if (plan == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (!plan.needsRemoteCall()) return new PartnerResult(plan.partnerId(), plan.snapshot());
        try {
            JsonNode response = plan.partnerId() == null ? client.createPartner(plan.payload())
                    : client.updatePartner(plan.partnerId(), plan.payload());
            if (plan.snapshot().privatePerson() && response.hasNonNull("taxcode")
                    && !response.path("taxcode").asText().isBlank())
                throw new BillingoClient.BillingoException(
                        "A Billingo partnernél adószám maradt; számlázás előtt ellenőrzés szükséges.", true);
            long partnerId = response.path("id").asLong(0);
            if (partnerId <= 0) throw new BillingoClient.BillingoException("A Billingo nem adott vissza partnerazonosítót.", true);
            transactions.executeWithoutResult(status -> accounts.findByIdForBillingUpdate(accountId).ifPresent(account -> {
                account.completeBillingoPartnerSync(partnerId, plan.fingerprint()); accounts.save(account);
            }));
            return new PartnerResult(partnerId, plan.snapshot());
        } catch (BillingoClient.BillingoException e) {
            transactions.executeWithoutResult(status -> accounts.findByIdForBillingUpdate(accountId).ifPresent(account -> {
                account.failBillingoPartnerSync(e.isUncertain()); accounts.save(account);
            }));
            throw new ResponseStatusException(e.isUncertain() ? HttpStatus.CONFLICT : HttpStatus.BAD_GATEWAY, e.getMessage());
        }
    }

    private Plan plan(UUID accountId) {
        Account account = accounts.findByIdForBillingUpdate(accountId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        PartnerSnapshot snapshot = validate(account);
        ObjectNode payload = json.createObjectNode();
        payload.put("name", snapshot.companyName());
        ObjectNode address = payload.putObject("address");
        address.put("country_code", snapshot.countryCode()); address.put("post_code", snapshot.postalCode());
        address.put("city", snapshot.city()); address.put("address", snapshot.address());
        payload.putArray("emails").add(snapshot.email());
        if (snapshot.taxNumber() != null) payload.put("taxcode", snapshot.taxNumber());
        if (snapshot.privatePerson()) payload.put("tax_type", "NO_TAX_NUMBER");
        String fingerprint = sha256(snapshot.toString());
        if (account.getBillingoPartnerId() != null && fingerprint.equals(account.getBillingoPartnerFingerprint()))
            return new Plan(account.getBillingoPartnerId(), fingerprint, snapshot, payload, false);
        if (account.getBillingoPartnerId() == null && ("CREATING".equals(account.getBillingoPartnerSyncStatus())
                || "REVIEW_REQUIRED".equals(account.getBillingoPartnerSyncStatus())))
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A Billingo partner létrehozásának eredménye bizonytalan; adminisztrátori egyeztetés szükséges.");
        account.startBillingoPartnerSync(fingerprint); accounts.save(account);
        return new Plan(account.getBillingoPartnerId(), fingerprint, snapshot, payload, true);
    }

    public PartnerSnapshot validate(Account account) {
        boolean privatePerson = "PRIVATE_PERSON".equals(account.getCustomerType());
        String billingName = privatePerson && !nonblank(account.getCompanyName())
                ? account.getContactName() : account.getCompanyName();
        require(billingName, privatePerson ? "A számlázási név hiányzik." : "A cégnév hiányzik.");
        require(account.getEmail(), "A számlázási e-mail-cím hiányzik.");
        require(account.getSenderCountryCode(), "A számlázási ország hiányzik.");
        BillingAddressParser.Address billing = nonblank(account.getBillingAddress())
                ? BillingAddressParser.parse(account.getBillingAddress()) : null;
        if (nonblank(account.getBillingAddress()) && billing == null)
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A számlázási cím nem bontható irányítószámra, városra és utcacímre. Ellenőrizd a cégadatokat.");
        if (billing == null) {
            require(account.getSenderPostalCode(), "A számlázási irányítószám hiányzik.");
            require(account.getSenderCityName(), "A számlázási város hiányzik.");
        }
        String address = billing == null ? join(account.getSenderAddressLine1(), account.getSenderAddressLine2()) : billing.street();
        require(address, "A számlázási cím hiányzik.");
        if (privatePerson && nonblank(account.getTaxNumber()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Magánszemélynél ne adj meg adószámot.");
        if (!privatePerson && "HU".equalsIgnoreCase(account.getSenderCountryCode()))
            require(account.getTaxNumber(), "Magyar céges ügyfélnél az adószám kötelező.");
        return new PartnerSnapshot(billingName.trim(), blank(account.getTaxNumber()), account.getEmail().trim(),
                account.getSenderCountryCode().trim().toUpperCase(),
                billing == null ? account.getSenderPostalCode().trim() : billing.postalCode(),
                billing == null ? account.getSenderCityName().trim() : billing.city(), address, privatePerson);
    }
    private static void require(String value, String message) { if (!nonblank(value)) throw new ResponseStatusException(HttpStatus.CONFLICT, message); }
    private static boolean nonblank(String value) { return value != null && !value.isBlank(); }
    private static String blank(String value) { return nonblank(value) ? value.trim() : null; }
    private static String join(String first, String second) { return (blank(first) == null ? "" : blank(first)) + (blank(second) == null ? "" : " " + blank(second)); }
    private static String sha256(String value) { try {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) { throw new IllegalStateException(e); } }

    private record Plan(Long partnerId, String fingerprint, PartnerSnapshot snapshot, ObjectNode payload, boolean needsRemoteCall) {}
    public record PartnerResult(long partnerId, PartnerSnapshot snapshot) {}
    public record PartnerSnapshot(String companyName, String taxNumber, String email, String countryCode,
                                  String postalCode, String city, String address, boolean privatePerson) {
        public PartnerSnapshot(String companyName, String taxNumber, String email, String countryCode,
                               String postalCode, String city, String address) {
            this(companyName, taxNumber, email, countryCode, postalCode, city, address, false);
        }
    }
}
