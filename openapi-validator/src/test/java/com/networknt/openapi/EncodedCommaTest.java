package com.networknt.openapi;

import io.undertow.Handlers;
import io.undertow.Undertow;
import io.undertow.util.PathTemplateMatch;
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
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class EncodedCommaTest {
    private static OpenApiRouting previous;
    private static Undertow server;
    private static HttpClient client;
    private static URI base;

    @BeforeAll
    static void start() {
        previous = OpenApiHandler.routingSnapshot();
        var metadata = new OpenApiHandler("openapi-handler-commas");
        var validator = new ValidatorHandler();
        metadata.setNext(validator);
        validator.setNext(exchange -> {
            var query = OpenApiHandler.getQueryParameters(exchange, true);
            var path = OpenApiHandler.getPathParameters(exchange, true);
            Object parsed = query.isEmpty() ? path.get("options") : query.values().iterator().next();
            if (parsed instanceof Map<?, ?> object) {
                exchange.getResponseSender().send(object.get("mode") + "/" + object.get("a,b"));
            } else if (parsed instanceof List<?> items) {
                exchange.getResponseSender().send(items.stream().map(Object::toString).collect(Collectors.joining("/")));
            } else {
                exchange.getResponseSender().send("unparsed");
            }
        });
        // POST supplies a decoded handler template value. GET goes straight to OpenApiHandler.
        var routes = Handlers.routing(false).post("/api/{style}/{options}", exchange -> {
            var match = exchange.getAttachment(PathTemplateMatch.ATTACHMENT_KEY);
            exchange.addPathParam("options", match.getParameters().get("options"));
            metadata.handleRequest(exchange);
        }).setFallbackHandler(metadata).setInvalidMethodHandler(metadata);
        server = Undertow.builder().addHttpListener(0, "127.0.0.1").setIoThreads(1).setWorkerThreads(2)
                .setHandler(routes).build();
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

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            simple/mode,x?tags=red%2Cblue                 | red,blue
            simple/mode,x?tags=red,blue                   | red/blue
            simple/mode,x?colors=red,green                | red/green
            simple/mode,x?colors=red%2Cblue,green         | red,blue/green
            simple/mode,x?colors=red%2Cblue               | ERR11004
            simple/mode,x?colors=red,blue,green           | ERR11004
            simple/mode,x?colors=a+b%2cc,d%2Be            | a b,c/d+e
            simple/mode,x?colors=a%252Cb,c                | a%2Cb/c
            simple/mode,x?%63olors=a%2Cb&colors=c         | a,b/c
            simple/mode,x?colors=a%26b%2Cc,d%3De          | a&b,c/d=e
            simple/mode,x?filter=mode,red                 | red/null
            simple/mode,x?filter=mode,red%2Cblue          | red,blue/null
            simple/mode,x?filter=mode,a+b%2Cc,a%2Cb,x%26y | a b,c/x&y
            simple/mode,x?filter=mode,a%252Cb%2Cc         | a%2Cb,c/null
            simple/mode,x?filter=mode%2Cred               | ERR11004
            simple/mode,x?spaces=red%2Cblue%20green       | red,blue/green
            simple/mode,x?pipes=red%2Cblue%7Cgreen        | red,blue/green
            simple/mode,red                               | red/null
            simple/mode,red%2Cblue                        | red,blue/null
            simple/mode%2Cred                             | ERR11004
            simple/mode,a+b%2cc,a%2Cb,x%252Cy             | a+b,c/x%2Cy
            exploded/mode=red%2Cblue                      | red,blue/null
            label/.mode,red%2Cblue                        | red,blue/null
            matrix/;other=x;options=mode,a%2Cb;more=y     | a,b/null
            matrix/;%6Fptions=mode,a%3Bb%2Cc              | a;b,c/null
            matrix/;options=mode,red                      | red/null
            matrix/;options=mode,red%2Cblue               | red,blue/null
            """)
    void validatesAndExposesParsedValues(String target, String expected) throws Exception {
        for (String method : List.of("GET", "POST")) {
            var request = HttpRequest.newBuilder(base.resolve(target)).timeout(Duration.ofSeconds(5))
                    .method(method, HttpRequest.BodyPublishers.noBody()).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            String detail = method + " " + target + " " + response.body();
            if (expected.equals("ERR11004")) {
                assertEquals(400, response.statusCode(), detail);
                assertTrue(response.body().contains(expected), detail);
            } else {
                assertEquals(200, response.statusCode(), detail);
                assertEquals(expected, response.body(), detail);
            }
        }
    }
}
