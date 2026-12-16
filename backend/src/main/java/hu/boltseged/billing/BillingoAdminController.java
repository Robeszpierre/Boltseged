package hu.boltseged.billing;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;

@RestController
@RequestMapping("/api/admin/billing/billingo")
public class BillingoAdminController {
    private final BillingoSettingsRepository settingsRepository;
    private final BillingoProperties properties;
    private final BillingoClient client;

    public BillingoAdminController(BillingoSettingsRepository settingsRepository, BillingoProperties properties,
                                   BillingoClient client) {
        this.settingsRepository = settingsRepository; this.properties = properties; this.client = client;
    }

    @GetMapping("/settings")
    SettingsView settings() { return SettingsView.from(current(), properties.hasApiKey()); }

    @PutMapping("/settings")
    SettingsView update(@Valid @RequestBody SettingsRequest request) {
        BillingoSettings settings = current();
        if (request.enabled() && !properties.hasApiKey())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A Billingo API-kulcs nincs beállítva a szerveren.");
        settings.update(request.enabled(), request.documentBlockId(), request.bankAccountId(), request.paymentMethod(),
                request.paymentDeadlineDays(), request.language(), request.automaticEmail(), request.unitPriceType(),
                request.freight().tax(), request.customsDuty().tax(), request.importVat().tax(),
                request.ddHandling().tax(), request.other().tax());
        return SettingsView.from(settingsRepository.save(settings), properties.hasApiKey());
    }

    @PostMapping("/connection-test")
    BillingoClient.Options connectionTest() {
        if (!properties.hasApiKey()) throw new ResponseStatusException(HttpStatus.CONFLICT, "A Billingo API-kulcs nincs beállítva a szerveren.");
        return client.options();
    }

    private BillingoSettings current() {
        return settingsRepository.findById((short) 1).orElseThrow(() -> new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR));
    }

    public record TaxRequest(String code, @DecimalMin("0") BigDecimal percent) {
        BillingoSettings.Tax tax() { return new BillingoSettings.Tax(blank(code), percent); }
    }
    public record SettingsRequest(boolean enabled, Long documentBlockId, Long bankAccountId,
                                  @NotBlank String paymentMethod,
                                  @Min(0) @Max(365) int paymentDeadlineDays,
                                  @NotBlank String language, boolean automaticEmail,
                                  @Pattern(regexp = "net", flags = Pattern.Flag.CASE_INSENSITIVE) String unitPriceType,
                                  @Valid @NotNull TaxRequest freight, @Valid @NotNull TaxRequest customsDuty,
                                  @Valid @NotNull TaxRequest importVat, @Valid @NotNull TaxRequest ddHandling,
                                  @Valid @NotNull TaxRequest other) {}
    public record TaxView(String code, BigDecimal percent) {
        static TaxView from(BillingoSettings.Tax value) { return new TaxView(value.code(), value.percent()); }
    }
    public record SettingsView(boolean enabled, boolean apiKeyConfigured, Long documentBlockId, Long bankAccountId,
                               String paymentMethod, int paymentDeadlineDays, String language, boolean automaticEmail,
                               String unitPriceType, TaxView freight, TaxView customsDuty, TaxView importVat,
                               TaxView ddHandling, TaxView other) {
        static SettingsView from(BillingoSettings value, boolean apiKeyConfigured) {
            return new SettingsView(value.isEnabled(), apiKeyConfigured, value.getDocumentBlockId(), value.getBankAccountId(),
                    value.getPaymentMethod(), value.getPaymentDeadlineDays(), value.getLanguage(), value.isAutomaticEmail(),
                    value.getUnitPriceType(), TaxView.from(value.freightTax()), TaxView.from(value.customsDutyTax()),
                    TaxView.from(value.importVatTax()), TaxView.from(value.ddHandlingTax()), TaxView.from(value.otherTax()));
        }
    }
    private static String blank(String value) { return value == null || value.isBlank() ? null : value.trim(); }
}
