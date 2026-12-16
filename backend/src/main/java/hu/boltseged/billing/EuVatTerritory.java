package hu.boltseged.billing;

import java.util.Locale;
import java.util.Set;

final class EuVatTerritory {
    enum Result { EU, NON_EU, REVIEW_REQUIRED }

    private static final Set<String> EU_COUNTRIES = Set.of(
            "AT", "BE", "BG", "HR", "CY", "CZ", "DK", "EE", "FI", "FR", "DE", "GR", "HU",
            "IE", "IT", "LV", "LT", "LU", "MT", "NL", "PL", "PT", "RO", "SK", "SI", "ES", "SE");
    private static final Set<String> SPECIAL_TERRITORY_CODES = Set.of(
            "AX", "BL", "GF", "GP", "MF", "MQ", "NC", "PF", "PM", "RE", "TF", "YT", "GI",
            "GG", "IM", "JE", "FO", "GL");

    private EuVatTerritory() {}

    static Result resolve(String countryCode, String postalCode) {
        if (countryCode == null || countryCode.isBlank()) return Result.REVIEW_REQUIRED;
        String country = countryCode.trim().toUpperCase(Locale.ROOT);
        String postal = postalCode == null ? "" : postalCode.replace(" ", "").toUpperCase(Locale.ROOT);
        if (SPECIAL_TERRITORY_CODES.contains(country)) return Result.REVIEW_REQUIRED;
        if ("ES".equals(country) && (postal.startsWith("35") || postal.startsWith("38"))) return Result.REVIEW_REQUIRED;
        if ("FI".equals(country) && postal.startsWith("22")) return Result.REVIEW_REQUIRED;
        if ("FR".equals(country) && (postal.startsWith("97") || postal.startsWith("98"))) return Result.REVIEW_REQUIRED;
        if ("DE".equals(country) && ("78266".equals(postal) || "27498".equals(postal))) return Result.REVIEW_REQUIRED;
        if ("IT".equals(country) && ("23041".equals(postal) || "22061".equals(postal))) return Result.REVIEW_REQUIRED;
        return EU_COUNTRIES.contains(country) ? Result.EU : Result.NON_EU;
    }
}
