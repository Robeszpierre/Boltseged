package hu.boltseged.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.*;
import org.junit.jupiter.api.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class BillingoClientHttpTest {
    private HttpServer server;
    private final AtomicReference<String> apiKey = new AtomicReference<>();
    private final AtomicReference<String> documentBody = new AtomicReference<>();

    @BeforeEach void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        json("/document-blocks", "{\"data\":[{\"id\":7,\"name\":\"Fő számlatömb\"}]}");
        json("/bank-accounts", "{\"data\":[{\"id\":8,\"name\":\"Fő bankszámla\"}]}");
        server.createContext("/documents", exchange -> {
            apiKey.set(exchange.getRequestHeaders().getFirst("X-API-KEY"));
            documentBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 201, "{\"id\":99,\"invoice_number\":\"2026-000001\"}", "application/json");
        });
        server.start();
    }
    @AfterEach void stop() { server.stop(0); }

    @Test
    void usesV3EndpointsAndApiKeyWithoutExposingItInPayload() {
        BillingoProperties properties = new BillingoProperties();
        properties.setApiBaseUrl("http://localhost:" + server.getAddress().getPort());
        properties.setApiKey("top-secret-key");
        BillingoClient client = new BillingoClient(properties);
        assertEquals(7, client.options().documentBlocks().path("data").get(0).path("id").asInt());
        var body = new ObjectMapper().createObjectNode().put("vendor_id", "BS-550e8400e29b41d4a716446655440000");

        assertEquals(99, client.createDocument(body).path("id").asInt());

        assertEquals("top-secret-key", apiKey.get());
        assertTrue(documentBody.get().contains("vendor_id"));
        assertFalse(documentBody.get().contains("top-secret-key"));
    }

    private void json(String path, String response) {
        server.createContext(path, exchange -> {
            apiKey.set(exchange.getRequestHeaders().getFirst("X-API-KEY"));
            respond(exchange, 200, response, "application/json");
        });
    }
    private static void respond(HttpExchange exchange, int status, String value, String contentType) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes); exchange.close();
    }
}
