package hu.boltseged.shipping;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DhlTextTest {
  @Test
  void normalizesAccentedAndCommonLatinFallbackCharacters() {
    assertEquals("Arvizturo tukorfurogep Lodz Strasse AEro oeuvre", DhlText.safe("Árvíztűrő tükörfúrógép Łódź Straße Ærø œuvre"));
  }

  @Test
  void rejectsTextThatRemainsNonAscii() {
    DhlApiException exception = assertThrows(DhlApiException.class, () -> DhlText.safe("東京"));

    assertEquals(DhlText.UNSUPPORTED_TEXT_MESSAGE, exception.getMessage());
  }
}
