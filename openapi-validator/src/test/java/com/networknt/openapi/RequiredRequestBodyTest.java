package com.networknt.openapi;

import com.networknt.body.BodyHandler;
import io.undertow.Undertow;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class RequiredRequestBodyTest {
    private static OpenApiRouting previous;
    private static Undertow server;
    private static HttpClient client;
    private static URI base;

    @BeforeAll
    static void start() {
        previous = OpenApiHandler.routingSnapshot();
        var metadata = new OpenApiHandler("openapi-handler-bodies");
        var body = new BodyHandler();
        var validator = new ValidatorHandler();
        metadata.setNext(exchange -> {
            if (exchange.getQueryParameters().containsKey("unparsed")) validator.handleRequest(exchange);
            else body.handleRequest(exchange);
        });
        body.setNext(validator);
        validator.setNext(exchange -> exchange.getResponseSender().send("accepted"));
        server = Undertow.builder().addHttpListener(0, "127.0.0.1").setIoThreads(1).setWorkerThreads(2)
                .setHandler(metadata).build();
        server.start();
        int port = ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort();
        base = URI.create("http://127.0.0.1:" + port + "/api/");
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    }

    @AfterAll
    static void stop() {
        if (client != null) client.close();
        if (server != null) server.stop();
        OpenApiHandler.publishRouting(previous);
    }

    private static HttpResponse<String> post(String path, String type, String data) throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(5))
                .POST(HttpRequest.BodyPublishers.ofString(data));
        if (type != null) request.header("Content-Type", type);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"plain/text", "text/plain", "application/json"})
    void emptyBodyRespectsRequiredFlag(String type) throws Exception {
        assertEquals("accepted", post("optional", type, "").body());
        var response = post("required", type, "");
        assertEquals(400, response.statusCode(), response.body());
        assertTrue(response.body().contains("ERR11014"), response.body());
    }

    @Test
    void chunkedJsonDistinguishesEmptyFromUnread() throws Exception {
        var empty = HttpRequest.newBuilder(base.resolve("required")).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofInputStream(java.io.InputStream::nullInputStream)).build();
        var response = client.send(empty, HttpResponse.BodyHandlers.ofString());
        assertEquals(400, response.statusCode(), response.body());
        assertTrue(response.body().contains("ERR11014"), response.body());

        var unread = HttpRequest.newBuilder(base.resolve("required?unparsed")).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.fromPublisher(HttpRequest.BodyPublishers.ofString("{}"))).build();
        assertEquals("accepted", client.send(unread, HttpResponse.BodyHandlers.ofString()).body());
    }

    @Test
    void unparsedPayloadIsNotMissing() throws Exception {
        assertEquals("accepted", post("required?unparsed", "application/json", "{}").body());
        assertEquals("accepted", post("required", null, "data").body());
        assertEquals("accepted", post("required", "text/plain", "data").body());
    }

    @Test
    void parsedJsonStillUsesSchema() throws Exception {
        assertEquals("accepted", post("required", "application/json", "{\"id\":1}").body());
        assertTrue(post("required", "application/json", "{}").body().contains("ERR11004"));
    }

    @Test
    void skipBodyValidationAllowsMissingBody() throws Exception {
        var config = ValidatorConfig.load();
        boolean previousSkip = config.isSkipBodyValidation();
        try {
            config.setSkipBodyValidation(true);
            assertEquals("accepted", post("required", "application/json", "").body());
        } finally {
            config.setSkipBodyValidation(previousSkip);
        }
    }
}
