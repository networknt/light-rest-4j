package com.networknt.openapi;

import com.networknt.handler.MiddlewareHandler;
import io.undertow.Undertow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.util.SetSystemProperty;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SetSystemProperty(key = "light_4j_config_password", value = "light")
class StandaloneVerifyPathTest {
    @Test
    void jwtRejectsDotSegmentsBeforeSkippingAuth() throws Exception {
        verifyPaths(new JwtVerifyHandler());
    }

    @Test
    void simpleJwtRejectsDotSegmentsBeforeSkippingAuth() throws Exception {
        verifyPaths(new SimpleJwtVerifyHandler());
    }

    @Test
    void swtRejectsDotSegmentsBeforeSkippingAuth() throws Exception {
        verifyPaths(new SwtVerifyHandler());
    }

    private static void verifyPaths(MiddlewareHandler handler) throws Exception {
        var calls = new AtomicInteger();
        handler.setNext(exchange -> {
            calls.incrementAndGet();
            exchange.getResponseSender().send(exchange.getRequestPath());
        });
        var server = Undertow.builder().addHttpListener(0, "127.0.0.1")
                .setIoThreads(1).setWorkerThreads(2).setHandler(handler).build();
        server.start();
        try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            int port = ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort();
            // The module's values.yml skips /oauth2. Send the original path directly to the verifier.
            String base = "http://127.0.0.1:" + port + "/oauth2/";
            for (String path : List.of("./token", "../token", "%2e/token", "%2E%2e/token")) {
                var response = get(client, base + path);
                assertEquals(400, response.statusCode(), path);
                assertTrue(response.body().contains("ERR10099"), response.body());
                assertEquals(0, calls.get(), path);
            }

            for (String path : List.of("v1.2/token.json", ".well-known/openid-configuration")) {
                int before = calls.get();
                var response = get(client, base + path);
                assertEquals(200, response.statusCode(), path);
                assertEquals("/oauth2/" + path, response.body());
                assertEquals(before + 1, calls.get(), path);
            }
        } finally {
            server.stop();
        }
    }

    private static HttpResponse<String> get(HttpClient client, String url) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
