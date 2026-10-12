package hu.boltseged.shipping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DhlShipmentPayloadTest {
  private final DhlExpressShippingProvider provider = provider();

  @Test
  void addsPaperlessTradeExactlyOnceForEveryCustomsShipment() {
    JsonNode withoutDocuments = provider.shipmentPayload(customsRequest(List.of()));
    JsonNode withDocuments = provider.shipmentPayload(customsRequest(
        List.of(new ShippingProvider.CustomsDocument("CIN", "PDF", "base64-content"))));
    JsonNode nonCustoms = provider.shipmentPayload(nonCustomsRequest());

    assertEquals(1, withoutDocuments.path("valueAddedServices").size());
    assertEquals("WY", withoutDocuments.path("valueAddedServices").get(0).path("serviceCode").asText());
    assertEquals(1, withDocuments.path("valueAddedServices").size());
    assertEquals("WY", withDocuments.path("valueAddedServices").get(0).path("serviceCode").asText());
    assertTrue(withDocuments.has("documentImages"));
    assertFalse(nonCustoms.has("valueAddedServices"));
  }

  @Test
  void keepsLineItemWeightsWithoutUnsupportedShipmentTotals() {
    JsonNode declaration = provider.shipmentPayload(customsRequest(List.of()))
        .path("content").path("exportDeclaration");

    assertEquals(2, declaration.path("lineItems").size());
    assertFalse(declaration.has("totalNetWeight"));
    assertFalse(declaration.has("totalGrossWeight"));
    assertEquals(0, new BigDecimal("0.8").compareTo(declaration.path("lineItems").get(0).path("weight").path("netValue").decimalValue()));
    assertEquals(0, BigDecimal.ONE.compareTo(declaration.path("lineItems").get(0).path("weight").path("grossValue").decimalValue()));
    assertEquals(0, new BigDecimal("1.2").compareTo(declaration.path("lineItems").get(1).path("weight").path("netValue").decimalValue()));
    assertEquals(0, new BigDecimal("1.5").compareTo(declaration.path("lineItems").get(1).path("weight").path("grossValue").decimalValue()));
  }

  @Test
  void sendsUsRecipientStateInReceiverPostalAddress() {
    ShippingProvider.Address usRecipient = new ShippingProvider.Address("Recipient", "Recipient", "US", "94703", "BERKELEY", "Shattuck Ave 1", null, "CA", "+15105550123", "recipient@example.com");

    JsonNode postalAddress = provider.shipmentPayload(new ShippingProvider.CreateRequest("P", address(), usRecipient,
        LocalDateTime.of(2026, 9, 21, 10, 0), false, "Shipment", null, null, null, null, List.of(parcel()), List.of()))
        .path("customerDetails").path("receiverDetails").path("postalAddress");

    assertEquals("CA", postalAddress.path("provinceCode").asText());
  }

  @Test
  void mapsTheSuppliedDescriptionVerbatim() {
    String description = "Personalised engraved items made on finished wood";

    JsonNode content = provider.shipmentPayload(new ShippingProvider.CreateRequest("P", address(), address(),
        LocalDateTime.of(2026, 9, 21, 10, 0), true, description, new BigDecimal("50"), "USD", "DAP", declaration(), List.of(parcel()), List.of()))
        .path("content");

    assertEquals(description, content.path("description").asText());
    assertTrue(description.length() <= 70);
  }

  @Test
  void normalizesAllUserEnteredShipmentTextBeforeSendingItToDhl() {
    ShippingProvider.Address shipper = new ShippingProvider.Address("Őrség Kft.", "Kovács Áron", "HU", "8200", "Veszprém", "Fő utca 1", "Épület A", "Őr", "+36201234567", "shipper@example.com");
    ShippingProvider.Address receiver = new ShippingProvider.Address("Łódź Sp. z o.o.", "Zoë Øster", "PL", "90-001", "Łódź", "Świętojańska 2", "Ærø 3", "ŁD", "+48123456789", "receiver@example.com");
    ShippingProvider.ExportDeclaration declaration = new ShippingProvider.ExportDeclaration(List.of(
        new ShippingProvider.ExportLineItem(1, "Kézzel készült őrző", new BigDecimal("50"), 1, "PCS", "HU", new BigDecimal("0.8"), BigDecimal.ONE, "COMMERCIAL_PURPOSE_OR_SALE", "442019")),
        "BS-550e8400e29b41d4a716446655440000", LocalDate.of(2026, 9, 21));

    JsonNode payload = provider.shipmentPayload(new ShippingProvider.CreateRequest("P", shipper, receiver,
        LocalDateTime.of(2026, 9, 21, 10, 0), true, "Különleges ajándék", new BigDecimal("50"), "USD", "DAP", declaration, List.of(parcel()), List.of()));

    JsonNode sender = payload.path("customerDetails").path("shipperDetails");
    JsonNode recipient = payload.path("customerDetails").path("receiverDetails");
    assertEquals("Orseg Kft.", sender.path("contactInformation").path("companyName").asText());
    assertEquals("Kovacs Aron", sender.path("contactInformation").path("fullName").asText());
    assertEquals("Veszprem", sender.path("postalAddress").path("cityName").asText());
    assertEquals("Lodz Sp. z o.o.", recipient.path("contactInformation").path("companyName").asText());
    assertEquals("Zoe Oster", recipient.path("contactInformation").path("fullName").asText());
    assertEquals("Lodz", recipient.path("postalAddress").path("cityName").asText());
    assertEquals("Swietojanska 2", recipient.path("postalAddress").path("addressLine1").asText());
    assertEquals("AEro 3", recipient.path("postalAddress").path("addressLine2").asText());
    assertEquals("LD", recipient.path("postalAddress").path("provinceCode").asText());
    assertEquals("Kulonleges ajandek", payload.path("content").path("description").asText());
    assertEquals("Kezzel keszult orzo", payload.path("content").path("exportDeclaration").path("lineItems").get(0).path("description").asText());
  }

  @Test
  void addsDutiesTaxesAccountAndDdServiceOnlyForDdpCustomsShipments() {
    JsonNode ddp = provider.shipmentPayload(customsRequest("DDP", List.of()));
    JsonNode dap = provider.shipmentPayload(customsRequest("DAP", List.of()));

    assertEquals("DDP", ddp.path("content").path("incoterm").asText());
    assertEquals(2, ddp.path("accounts").size());
    assertEquals("shipper", ddp.path("accounts").get(0).path("typeCode").asText());
    assertEquals("123456789", ddp.path("accounts").get(0).path("number").asText());
    assertEquals("duties-taxes", ddp.path("accounts").get(1).path("typeCode").asText());
    assertEquals("123456789", ddp.path("accounts").get(1).path("number").asText());
    assertEquals("DD", ddp.path("valueAddedServices").get(0).path("serviceCode").asText());
    assertEquals("WY", ddp.path("valueAddedServices").get(1).path("serviceCode").asText());
    assertEquals(2, ddp.path("valueAddedServices").size());
    assertEquals(1, dap.path("accounts").size());
    assertEquals(1, dap.path("valueAddedServices").size());
    assertEquals("WY", dap.path("valueAddedServices").get(0).path("serviceCode").asText());
    assertFalse(ddp.toString().contains("GGP"));
  }

  private DhlExpressShippingProvider provider() {
    DhlExpressShippingProvider.DhlProperties properties = new DhlExpressShippingProvider.DhlProperties();
    properties.setApiBaseUrl("http://localhost");
    properties.setUsername("user");
    properties.setPassword("secret");
    properties.setAccountNumber("123456789");
    return new DhlExpressShippingProvider(properties, new ObjectMapper());
  }

  private ShippingProvider.CreateRequest customsRequest(List<ShippingProvider.CustomsDocument> documents) {
    return customsRequest("DAP", documents);
  }

  private ShippingProvider.CreateRequest customsRequest(String incoterm, List<ShippingProvider.CustomsDocument> documents) {
    return new ShippingProvider.CreateRequest("P", address(), address(), LocalDateTime.of(2026, 9, 21, 10, 0), true, "Wooden gift", new BigDecimal("50"), "USD", incoterm, declaration(), List.of(parcel()), documents);
  }

  private ShippingProvider.CreateRequest nonCustomsRequest() {
    return new ShippingProvider.CreateRequest("P", address(), address(), LocalDateTime.of(2026, 9, 21, 10, 0), false, "Shipment", null, null, null, null, List.of(parcel()), List.of());
  }

  private ShippingProvider.Address address() {
    return new ShippingProvider.Address("Example Kft.", "Example User", "HU", "8200", "Veszprem", "Example street 1", null, null, "+36201234567", "example@example.com");
  }

  private ShippingProvider.Package parcel() {
    return new ShippingProvider.Package(BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN);
  }

  private ShippingProvider.ExportDeclaration declaration() {
    return new ShippingProvider.ExportDeclaration(List.of(
        new ShippingProvider.ExportLineItem(1, "Wooden gift", new BigDecimal("50"), 1, "PCS", "HU", new BigDecimal("0.8"), BigDecimal.ONE, "COMMERCIAL_PURPOSE_OR_SALE", "442019"),
        new ShippingProvider.ExportLineItem(2, "Wooden ornament", new BigDecimal("25"), 1, "PCS", "HU", new BigDecimal("1.2"), new BigDecimal("1.5"), "COMMERCIAL_PURPOSE_OR_SALE", "442019")), "BS-550e8400e29b41d4a716446655440000", LocalDate.of(2026, 9, 21));
  }
}
