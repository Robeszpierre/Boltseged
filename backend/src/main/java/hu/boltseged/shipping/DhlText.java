package hu.boltseged.shipping;

import org.springframework.http.HttpStatus;

import java.text.Normalizer;
import java.util.List;
import java.util.Map;

final class DhlText {
  static final String UNSUPPORTED_TEXT_MESSAGE = "A DHL csak latin, ékezet nélküli karaktereket fogad el ebben a mezőben.";

  private static final Map<Character, String> FALLBACKS = Map.ofEntries(
      Map.entry('ł', "l"), Map.entry('Ł', "L"), Map.entry('ø', "o"), Map.entry('Ø', "O"),
      Map.entry('ß', "ss"), Map.entry('æ', "ae"), Map.entry('Æ', "AE"), Map.entry('œ', "oe"),
      Map.entry('Œ', "OE"), Map.entry('đ', "d"), Map.entry('Đ', "D"), Map.entry('ð', "d"),
      Map.entry('Ð', "D"), Map.entry('þ', "th"), Map.entry('Þ', "TH"), Map.entry('ħ', "h"),
      Map.entry('Ħ', "H"), Map.entry('ı', "i"), Map.entry('İ', "I"), Map.entry('ŋ', "n"),
      Map.entry('Ŋ', "N"));

  private DhlText() {
  }

  static String safe(String value) {
    if (value == null) {
      return null;
    }
    String decomposed = Normalizer.normalize(value, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
    StringBuilder normalized = new StringBuilder(decomposed.length());
    for (int index = 0; index < decomposed.length(); index++) {
      char character = decomposed.charAt(index);
      normalized.append(FALLBACKS.getOrDefault(character, String.valueOf(character)));
    }
    if (!normalized.toString().chars().allMatch(character -> character <= 0x7f)) {
      throw new DhlApiException(HttpStatus.BAD_REQUEST, List.of(UNSUPPORTED_TEXT_MESSAGE));
    }
    return normalized.toString();
  }
}
