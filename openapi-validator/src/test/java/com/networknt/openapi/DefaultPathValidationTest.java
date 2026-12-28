package com.networknt.openapi;

import io.undertow.Handlers;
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

class DefaultPathValidationTest {
    private static OpenApiRouting previous;
    private static Undertow server;
    private static HttpClient client;
    private static URI base;

    @BeforeAll
    static void start() {
        previous = OpenApiHandler.routingSnapshot();
        var metadata = new OpenApiHandler("openapi-handler-default-paths");
        var validator = new ValidatorHandler();
        metadata.setNext(validator);
        validator.setNext(exchange -> exchange.getResponseSender().send("accepted"));
        server = Undertow.builder().addHttpListener(0, "127.0.0.1")
                .setIoThreads(1).setWorkerThreads(2)
                .setHandler(Handlers.routing().setFallbackHandler(metadata)).build();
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

    // The default chain has no handler path template to populate exchange.getPathParameters().
    @ParameterizedTest
    @CsvSource({
            "content/lower/42/end, 200",
            "content/lower/42/bad, 400",
            "email/lower/a+b@x.com, 200",
            "email/lower/a%2Bb@x.com, 200",
            "email/lower/a%20b@x.com, 400",
            "'arrays/lower/red,blue', 200",
            "arrays/lower/red, 400",
            "'objects/lower/mode,light', 200",
            "'objects/lower/mode,dark', 400",
            "colors/lower/.blue, 200",
            "colors/lower/..blue, 400",
            "counts/lower/.42, 200",
            "counts/lower/.invalid, 400",
            "flags/lower/.true, 200",
            "flags/lower/.invalid, 400",
            "labels/lower/.red.blue, 200",
            "labels/lower/.red, 400",
            "'matrix/lower/;tags=red,blue', 200",
            "matrix/lower/;tags=red, 400",
            "case/lower/upper, 200",
            "case/lower/lower, 400",
            "case/upper/upper, 400"
    })
    void validatesMatchedPathWithoutHandlerParameters(String path, int expected) throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(5)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), response.body());
        if (expected == 400) assertTrue(response.body().contains("ERR11004"), response.body());
        else assertEquals("accepted", response.body());
    }
}
