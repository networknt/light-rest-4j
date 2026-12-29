package com.networknt.openapi;

import io.undertow.Handlers;
import io.undertow.Undertow;
import io.undertow.UndertowOptions;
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
    private static HttpClient http2;
    private static URI base;

    @BeforeAll
    static void start() throws Exception {
        previous = OpenApiHandler.routingSnapshot();
        var metadata = new OpenApiHandler("openapi-handler-commas");
        var validator = new ValidatorHandler();
        metadata.setNext(validator);
        validator.setNext(exchange -> {
            var query = OpenApiHandler.getQueryParameters(exchange, true);
            var path = OpenApiHandler.getPathParameters(exchange, true);
            if (path.containsKey("code")) {
                exchange.getResponseSender().send("code=" + path.get("code"));
                return;
            }
            Object parsed = query.isEmpty() ? path.get("options") : query.values().iterator().next();
            var headers = OpenApiHandler.getHeaderParameters(exchange, true);
            var cookies = OpenApiHandler.getCookieParameters(exchange, true);
            if (headers.containsKey("X-Filter")) parsed = headers.get("X-Filter");
            if (cookies.containsKey("prefs")) parsed = cookies.get("prefs");
            if (parsed instanceof Map<?, ?> fields && fields.containsKey("role")) {
                exchange.getResponseSender().send("role=" + fields.get("role"));
            } else if (parsed instanceof Map<?, ?> object && object.containsKey("size")) {
                exchange.getResponseSender().send(object.get("mode") + "/" + object.get("size"));
            } else if (parsed instanceof Map<?, ?> object) {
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
                .setServerOption(UndertowOptions.ENABLE_HTTP2, true)
                .setHandler(routes).build();
        server.start();
        int port = ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort();
        base = URI.create("http://127.0.0.1:" + port + "/api/");
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        // Complete the h2c upgrade before sending matrix fields on an HTTP/2 stream.
        http2 = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).build();
        var upgrade = HttpRequest.newBuilder(base.resolve("simple/mode,light")).timeout(Duration.ofSeconds(5)).build();
        assertEquals(HttpClient.Version.HTTP_2, http2.send(upgrade, HttpResponse.BodyHandlers.discarding()).version());
    }

    @AfterAll
    static void stop() {
        if (http2 != null) http2.close();
        if (client != null) client.close();
        if (server != null) server.stop();
        OpenApiHandler.publishRouting(previous);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            untyped/;role=admin                  | role=admin
            untyped/;role=guest                  | ERR11004
            untyped/;wrong=admin                 | ERR11004
            scalar/junk;code=a,b                 | ERR11004
            matrix/junk;options=mode,red         | ERR11004
            array/;options=a,b                   | a/b
            array/;x=y;%6Fptions=a%2Cb,c;z=d     | a,b/c
            array/;optoins=a,b                   | ERR11004
            array/other                          | ERR11004
            repeated/;options=a,b;options=c      | a,b/c
            repeated/;x=y;%6Fptions=a;options=b  | a/b
            repeated/;wrong=a;wrong=b            | ERR11004
            repeated/junk;options=a              | ERR11004
            scalar/;code=a,b                     | code=a,b
            scalar/;code=a%2Cb                   | code=a,b
            scalar/;code=,a,,b,                  | code=,a,,b,
            scalar/;other=x;%63ode=a+b%3Bc%252C  | code=a+b;c%2C
            scalar/;code                         | code=
            scalar/;code=                        | code=
            scalar/;code=ab                      | ERR11004
            scalar/;wrong=a,b                    | ERR11004
            matrix/;options=mode,light           | light/null
            matrix/;options=mode,a%2Cb           | a,b/null
            optional-fields/;options=mode,light  | light/null
            optional-fields/;options             | null/null
            optional-fields/;options=            | null/null
            optional-fields/;optoins=mode,red    | ERR11004
            optional-fields/other                | ERR11004
            """)
    void matrixValuesAgreeAcrossProtocols(String target, String expected) {
        var request = HttpRequest.newBuilder(base.resolve(target)).timeout(Duration.ofSeconds(5)).build();
        assertAll(() -> checkResponse(client, request, expected), () -> checkResponse(http2, request, expected));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            mode,        | /null
            size,2,mode, | /2
            mode         | /null
            mode,light,  | light/null
            size,2       | ERR11004
            """)
    void preservesEmptyRequiredProperty(String value, String expected) {
        var simple = HttpRequest.newBuilder(base.resolve("simple/mode,x")).timeout(Duration.ofSeconds(5));
        assertAll(
                () -> checkResponse(client, simple.copy().uri(base.resolve("simple/" + value)).build(), expected),
                () -> checkResponse(client, simple.copy().uri(base.resolve("simple/mode,x?filter=" + value)).build(), expected),
                () -> checkResponse(client, simple.copy().header("X-Filter", value).build(), expected),
                () -> checkResponse(client, simple.copy().header("Cookie", "prefs=" + value).build(), expected));
    }

    private static void checkResponse(HttpClient transport, HttpRequest request, String expected) throws Exception {
        var response = transport.send(request, HttpResponse.BodyHandlers.ofString());
        String detail = transport.version() + " " + request.method() + " " + request.uri() + " " + response.body();
        assertEquals(transport.version(), response.version(), detail);
        if (expected.equals("ERR11004")) {
            assertEquals(400, response.statusCode(), detail);
            assertTrue(response.body().contains(expected), detail);
        } else {
            assertEquals(200, response.statusCode(), detail);
            assertEquals(expected, response.body(), detail);
        }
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
            checkResponse(client, request, expected);
        }
    }
}
