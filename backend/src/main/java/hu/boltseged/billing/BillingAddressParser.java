package hu.boltseged.billing;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class BillingAddressParser {
    private static final Pattern POSTAL_FIRST_COMMA = Pattern.compile("^(\\d{4})\\s*,?\\s*([^,\\n]+),\\s*(.+)$");
    private static final Pattern POSTAL_FIRST_LINES = Pattern.compile("^(\\d{4})\\s+([^\\n,]+)\\n(.+)$");
    private static final Pattern STREET_FIRST_LINES = Pattern.compile("^(.+)\\n([^\\n,]+?)\\s+(\\d{4})$");
    private static final Pattern POSTAL_FIRST_INLINE = Pattern.compile(
            "^(\\d{4})\\s+(.+?)\\s+([\\p{Lu}][\\p{L}.'-]*(?:\\s+[\\p{Lu}][\\p{L}.'-]*)?\\s+(?:utca|út|u\\.|tér|körút|köz|sétány|sor|rakpart)\\s+.+)$");

    private BillingAddressParser() {}

    static Address parse(String source) {
        String normalized = source.trim().replace("\r\n", "\n").replace('\r', '\n');
        Matcher match = POSTAL_FIRST_COMMA.matcher(normalized);
        if (match.matches()) return address(match.group(1), match.group(2), match.group(3));
        match = POSTAL_FIRST_LINES.matcher(normalized);
        if (match.matches()) return address(match.group(1), match.group(2), match.group(3));
        match = STREET_FIRST_LINES.matcher(normalized);
        if (match.matches()) return address(match.group(3), match.group(2), match.group(1));
        match = POSTAL_FIRST_INLINE.matcher(normalized);
        if (match.matches()) return address(match.group(1), match.group(2), match.group(3));
        return null;
    }

    private static Address address(String postal, String city, String street) {
        String cleanCity = city.trim();
        String cleanStreet = street.trim();
        return cleanCity.isEmpty() || cleanStreet.isEmpty() ? null : new Address(postal, cleanCity, cleanStreet);
    }

    record Address(String postalCode, String city, String street) {}
}
