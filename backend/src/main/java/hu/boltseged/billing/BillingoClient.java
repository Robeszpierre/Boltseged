package hu.boltseged.billing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

@Component
public class BillingoClient {
    private final BillingoProperties properties;
    private final RestClient http;

    public BillingoClient(BillingoProperties properties) {
        this.properties = properties;
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        var requestFactory = new org.springframework.http.client.JdkClientHttpRequestFactory(client);
        requestFactory.setReadTimeout(Duration.ofSeconds(20));
        http = RestClient.builder().baseUrl(properties.getApiBaseUrl()).requestFactory(requestFactory).build();
    }

    public Options options() { return new Options(get("/document-blocks"), get("/bank-accounts")); }
    public JsonNode createPartner(ObjectNode body) { return post("/partners", body, true); }
    public JsonNode updatePartner(long id, ObjectNode body) { return put("/partners/{id}", id, body); }
    public JsonNode createDocument(ObjectNode body) { return post("/documents", body, true); }
    public JsonNode findDocumentByVendorId(String vendorId) { return getOrNull("/documents/vendor/{vendorId}", vendorId); }
    public JsonNode sendDocument(long id, List<String> emails) {
        ObjectNode body = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        body.putArray("emails").addAll(emails.stream().map(com.fasterxml.jackson.databind.node.TextNode::new).toList());
        return post("/documents/" + id + "/send", body, false);
    }
    public byte[] downloadDocument(long id) {
        configured();
        try {
            byte[] result = http.get().uri("/documents/{id}/download", id).header("X-API-KEY", properties.getApiKey())
                    .accept(MediaType.APPLICATION_PDF).retrieve().body(byte[].class);
            if (result == null || result.length == 0) throw new BillingoException("A Billingo számla PDF-je még nem érhető el.", false);
            return result;
        } catch (RestClientResponseException e) { throw responseError(e, false); }
        catch (ResourceAccessException e) { throw new BillingoException("A Billingo jelenleg nem érhető el.", true); }
    }

    private JsonNode get(String path) { configured(); try {
        return http.get().uri(path).header("X-API-KEY", properties.getApiKey()).retrieve().body(JsonNode.class);
    } catch (RestClientResponseException e) { throw responseError(e, false); }
      catch (ResourceAccessException e) { throw new BillingoException("A Billingo jelenleg nem érhető el.", false); } }
    private JsonNode getOrNull(String path, Object value) { configured(); try {
        return http.get().uri(path, value).header("X-API-KEY", properties.getApiKey()).retrieve().body(JsonNode.class);
    } catch (RestClientResponseException e) {
        if (e.getStatusCode().value() == 404) return null;
        throw responseError(e, false);
    } catch (ResourceAccessException e) { throw new BillingoException("A Billingo jelenleg nem érhető el.", true); } }
    private JsonNode post(String path, ObjectNode body, boolean uncertainOnTransport) { configured(); try {
        return http.post().uri(path).header("X-API-KEY", properties.getApiKey()).contentType(MediaType.APPLICATION_JSON)
                .body(body).retrieve().body(JsonNode.class);
    } catch (RestClientResponseException e) { throw responseError(e, false); }
      catch (ResourceAccessException e) { throw new BillingoException("A Billingo válasza bizonytalan; kézi egyeztetés szükséges.", uncertainOnTransport); } }
    private JsonNode put(String path, Object value, ObjectNode body) { configured(); try {
        return http.put().uri(path, value).header("X-API-KEY", properties.getApiKey()).contentType(MediaType.APPLICATION_JSON)
                .body(body).retrieve().body(JsonNode.class);
    } catch (RestClientResponseException e) { throw responseError(e, false); }
      catch (ResourceAccessException e) { throw new BillingoException("A Billingo jelenleg nem érhető el.", true); } }
    private BillingoException responseError(RestClientResponseException e, boolean uncertain) {
        String message = switch (e.getStatusCode().value()) {
            case 401, 403 -> "A Billingo API-hitelesítés vagy jogosultság hibás.";
            case 402 -> "A Billingo előfizetés nem engedélyezi ezt az API-műveletet.";
            case 422 -> "A Billingo elutasította a számla vagy partner adatait.";
            case 429 -> "A Billingo API-korlátját elértük; próbáld újra később.";
            default -> "A Billingo API nem tudta feldolgozni a kérést.";
        };
        return new BillingoException(message, uncertain || e.getStatusCode().is5xxServerError());
    }
    private void configured() {
        if (!properties.hasApiKey()) throw new BillingoException("A Billingo API-kulcs nincs beállítva.", false);
    }
    public record Options(JsonNode documentBlocks, JsonNode bankAccounts) {}
    public static class BillingoException extends RuntimeException {
        private final boolean uncertain;
        public BillingoException(String message, boolean uncertain) { super(message); this.uncertain = uncertain; }
        public boolean isUncertain() { return uncertain; }
    }
}
