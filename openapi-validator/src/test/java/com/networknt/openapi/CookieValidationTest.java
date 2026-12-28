package com.networknt.openapi;

import io.undertow.Undertow;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class CookieValidationTest {
    private static OpenApiRouting previous;
    private static Undertow server;
    private static HttpClient client;
    private static URI base;

    @BeforeAll
    static void start() {
        previous = OpenApiHandler.routingSnapshot();
        var metadata = new OpenApiHandler("openapi-handler-cookies");
        var validator = new ValidatorHandler();
        metadata.setNext(validator);
        validator.setNext(exchange -> exchange.getResponseSender().send("accepted"));
        server = Undertow.builder().addHttpListener(0, "127.0.0.1")
                .setIoThreads(1).setWorkerThreads(2).setHandler(metadata).build();
        server.start();
        int port = ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort();
        base = URI.create("http://127.0.0.1:" + port + "/cookies/");
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    }

    @AfterAll
    static void stop() {
        if (client != null) client.close();
        if (server != null) server.stop();
        OpenApiHandler.publishRouting(previous);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            GET  | content   | tenant=42                           |      | accepted
            GET  | content   | tenant=42; count=1                  |      | ERR11004
            POST | content   | tenant=42                           |      | accepted
            POST | content   |                                     |      | ERR11017
            POST | content   |                                     | 42   | ERR11017
            GET  | required  | tenant=blue                         |      | accepted
            GET  | required  | tenant=red                          | blue | ERR11004
            GET  | required  |                                     |      | ERR11017
            GET  | required  |                                     | blue | ERR11017
            GET  | required  | Tenant=blue                         |      | ERR11017
            GET  | optional  |                                     |      | accepted
            GET  | optional  | label=abc; count=2; price=2.5; active=false | | accepted
            GET  | optional  | label=123                           |      | ERR11004
            GET  | optional  | count=1                             |      | ERR11004
            GET  | optional  | count=2.5                           |      | ERR11004
            GET  | optional  | price=2.6                           |      | ERR11004
            GET  | optional  | price=invalid                       |      | ERR11004
            GET  | optional  | active=true                         |      | ERR11004
            GET  | optional  | active=invalid                      |      | ERR11004
            GET  | inherited | tenant=blue; tags=a,b; prefs=mode,light | | accepted
            GET  | inherited | tenant=blue; tags=a; prefs=mode,light |   | ERR11004
            GET  | inherited | tenant=blue; tags=a,b; prefs=mode,dark |  | ERR11004
            POST | inherited | tenant=blue; prefs=mode,light; tags=single | | accepted
            POST | inherited | tenant=blue; prefs=mode,light       |      | accepted
            POST | inherited | tenant=blue; prefs=mode,light; tags=a |    | ERR11004
            POST | inherited | tenant=blue; Prefs=mode,light       |      | ERR11017
            POST | inherited | prefs=mode,light                    | blue | ERR11017
            """)
    void validatesCookiesOnTheWire(String method, String path, String cookies, String tenantHeader,
                                  String expected) throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(5))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (cookies != null) request.header("Cookie", cookies);
        if (tenantHeader != null) request.header("tenant", tenantHeader);
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        if ("accepted".equals(expected)) {
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(expected, response.body());
        } else {
            assertEquals(400, response.statusCode(), response.body());
            assertTrue(response.body().contains(expected), response.body());
        }
    }
}
