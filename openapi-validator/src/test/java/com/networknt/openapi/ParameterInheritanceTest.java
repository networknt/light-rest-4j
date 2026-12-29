package com.networknt.openapi;

import com.networknt.oas.model.Parameter;
import com.networknt.oas.model.Path;
import com.networknt.openapi.parameter.ParameterDeserializer;
import io.undertow.Handlers;
import io.undertow.Undertow;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.PathTemplateMatch;
import org.junit.jupiter.api.Test;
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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ParameterInheritanceTest {
    private static OpenApiRouting previous;
    private static Undertow server;
    private static HttpClient client;
    private static URI base;

    @BeforeAll
    static void start() {
        previous = OpenApiHandler.routingSnapshot();
        var metadata = new OpenApiHandler("openapi-handler-inheritance");
        var validator = new ValidatorHandler();
        metadata.setNext(validator);
        validator.setNext(exchange -> {
            var query = OpenApiHandler.getQueryParameters(exchange, true);
            var path = OpenApiHandler.getPathParameters(exchange, true);
            var headers = OpenApiHandler.getHeaderParameters(exchange, true);
            if (exchange.getRequestPath().equals("/api/brackets")) {
                var cookies = OpenApiHandler.getCookieParameters(exchange, true);
                exchange.getResponseSender().send(query + "|" + headers.get("X-List") + "|" + cookies.get("tags"));
                return;
            }
            if (path.get("options") instanceof Map<?, ?> options) {
                exchange.getResponseSender().send("accepted|" + options.get("mode") + "|" + options.get("size"));
                return;
            }
            if (path.containsKey("left")) {
                exchange.getResponseSender().send(path.get("left") + "|" + path.get("right"));
                return;
            }
            exchange.getResponseSender().send("accepted|" + query.get("colors") + "|" + query.get("filter")
                    + "|" + headers.get("X-List") + "|" + path.get("tags"));
        });
        // GET uses the default chain. POST supplies a decoded handler path parameter.
        var routes = Handlers.routing(false).post("/api/arrays/{tags}", exchange -> {
            var match = exchange.getAttachment(PathTemplateMatch.ATTACHMENT_KEY);
            exchange.addPathParam("tags", match.getParameters().get("tags"));
            metadata.handleRequest(exchange);
        }).setFallbackHandler(metadata).setInvalidMethodHandler(metadata);
        server = Undertow.builder().addHttpListener(0, "127.0.0.1")
                .setIoThreads(1).setWorkerThreads(2)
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

    @Test
    void parserFailureDoesNotSkipTheNextQueryParameter() {
        var broken = mock(Parameter.class);
        when(broken.getName()).thenReturn("broken");
        when(broken.getIn()).thenReturn("query");
        when(broken.getStyle()).thenThrow(new IllegalStateException("test parser failure"));
        var filters = OpenApiHandler.getHelper("/api/filters").openApi3.getPath("/filters");
        var path = mock(Path.class);
        when(path.getParameters()).thenReturn(List.of(broken, filters.getParameters().stream()
                .filter(parameter -> "colors".equals(parameter.getName())).findFirst().orElseThrow()));
        var operation = new OpenApiOperation(new ApiNormalisedPath("/filters", ""), path, "get", filters.getOperation("get"));
        var exchange = new HttpServerExchange(null);
        exchange.addQueryParam("broken", "ignored");
        exchange.addQueryParam("colors", "red,blue");

        ParameterDeserializer.deserialize(exchange, operation);
        assertEquals(List.of("red", "blue"), OpenApiHandler.getQueryParameters(exchange, true).get("colors"));
    }

    @ParameterizedTest
    @CsvSource({"colors,0", "spaces,0", "pipes,0", "filter,mode"})
    void bracketedKeysDoNotInterruptOtherParameters(String name, String index) throws Exception {
        var uri = base.resolve("brackets?" + name + "%5B" + index + "%5D=red&labels=a,b");
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5))
                .header("X-List", "c,d").header("Cookie", "tags=e,f").build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        assertEquals("{labels=[a, b]}|[c, d]|[e, f]", response.body());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            GET    | users/alice/orders/first?region=north    |        |        | accepted
            GET    | users/alice/orders/first                 |        |        | ERR11000
            GET    | users/alice/orders/first?region=south    |        |        | ERR11004
            GET    | users/bob/orders/first?region=north      |        |        | ERR11004
            GET    | users/alice/orders/bad?region=north      |        |        | ERR11004
            POST   | users/alice/orders/new                   |        |        | accepted
            POST   | users/alice/orders/new?region=south      |        |        | accepted
            POST   | users/alice/orders/new?region=north      |        |        | ERR11004
            POST   | users/alice/orders/first                 |        |        | ERR11004
            POST   | users/bob/orders/new                     |        |        | ERR11004
            DELETE | users/alice/orders/first?Region=north    | region | region | ERR11000
            GET    | pages/1?limit=50&tag=one                 |        |        | accepted
            GET    | pages/1?limit=1&tag=one&tag=two          |        |        | accepted
            GET    | pages/1?tag=bad                          |        |        | ERR11004
            GET    | pages/0                                  |        |        | ERR11004
            GET    | pages/1?limit=51                         |        |        | ERR11004
            GET    | pair/;left=x;mode=a%3Bb/and/;right=y;mode=dark |   |     | a;b
            GET    | pair/;mode=light/and/;mode=dark          |        |        | light
            GET    | pair/;mode=dark%20blue/and/;mode=dark    |        |        | dark blue
            GET    | pair/;mode=a+b/and/;mode=dark            |        |        | a+b
            GET    | pair/;mode=a%2Bb/and/;mode=dark          |        |        | a+b
            GET    | pair/;mode=a%3Bb/and/;mode=dark          |        |        | a;b
            GET    | pair/;mode=a%2520b/and/;mode=dark        |        |        | a%20b
            GET    | pair/;mode=light/and/;other=x            |        |        | ERR11004
            GET    | pair/;other=x/and/;mode=light            |        |        | ERR11004
            GET    | items/;mode                              |        |        | emptyMode
            GET    | items/;mode;size=2                       |        |        | emptyModeWithSize
            GET    | items/;mode=light;size                   |        |        | ERR11004
            GET    | items/;mode=light                        |        |        | accepted
            GET    | items/;mode=light;size=2                 |        |        | accepted
            GET    | items/;Mode=light                        |        |        | ERR11004
            GET    | items/;size=2                            |        |        | ERR11004
            GET    | items/;mode=light;size=                  |        |        | ERR11004
            GET    | form-array?colors=1&colors=2             |        |        | repeated
            GET    | form-array?colors=1,2                    |        |        | ERR11004
            POST   | form-array?colors=a%2Cb&colors=c,d       |        |        | commas
            GET    | form-object?filter=mode,light            |        |        | ERR11000
            POST   | form-object?filter=ignored               |        |        | ERR11000
            GET    | form-object?filter=ignored&mode=light    |        |        | defaultForm
            GET    | default-form?mode=light                  |        |        | defaultForm
            GET    | default-form                             |        |        | ERR11000
            GET    | default-form?color=blue                  |        |        | ERR11004
            GET    | objects?mode=light                       |        |        | accepted
            GET    | objects?color=blue                       |        |        | ERR11004
            GET    | objects?mode=light&color=                |        |        | ERR11004
            POST   | objects?filter%5Bmode%5D=light           |        |        | accepted
            POST   | objects?filter%5Bcolor%5D=blue           |        |        | ERR11004
            POST   | objects?filter%5Bmode%5D=light&filter%5Bcolor%5D= | | | ERR11004
            GET    | filters?colors%5B0%5D=red                 |        |        | ERR11000
            GET    | filters?colors%5B0%5D=x&colors=red,blue  |        |        | accepted
            GET    | filters?colors=red,blue&filter=mode,light | X-List | a,b    | parsed
            GET    | filters?colors=red                       |        |        | ERR11004
            GET    | filters?colors=red,blue&filter=mode,dark |        |        | ERR11004
            GET    | filters?colors=red,blue                  | X-List | a      | ERR11004
            POST   | filters?colors=one                       | X-List | single | scalar
            GET    | content?payload=42                       | X-Data | 42     | accepted
            GET    | content                                  | X-Data | 42     | ERR11000
            GET    | content?payload=42                       |        |        | ERR11017
            GET    | content?payload=42&other=bad             | X-Data | 42     | ERR11004
            POST   | content?payload=42                       | X-Data | 42     | accepted
            POST   | content                                  |        |        | accepted
            GET    | arrays/red%2Cblue,green                  |        |        | tags
            POST   | arrays/red%2Cblue,green                  |        |        | tags
            GET    | arrays/red%2Cblue                        |        |        | ERR11004
            POST   | arrays/red%2Cblue                        |        |        | ERR11004
            """)
    void validatesEffectiveParameters(String method, String path, String headerName, String headerValue,
                                     String expected) throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(5))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (headerName != null) request.header(headerName, headerValue);
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        if (expected.startsWith("ERR")) {
            assertEquals(400, response.statusCode(), response.body());
            assertTrue(response.body().contains(expected), response.body());
        } else {
            assertEquals(200, response.statusCode(), response.body());
            if (path.startsWith("pair/")) {
                assertEquals("{mode=" + expected + "}|{mode=dark}", response.body());
                return;
            }
            switch (expected) {
                case "emptyMode" -> assertEquals("accepted||null", response.body());
                case "emptyModeWithSize" -> assertEquals("accepted||2", response.body());
                case "repeated" -> assertEquals("accepted|[1, 2]|null|null|null", response.body());
                case "commas" -> assertEquals("accepted|[a,b, c,d]|null|null|null", response.body());
                case "defaultForm" -> assertEquals("accepted|null|{mode=light}|null|null", response.body());
                case "parsed" -> assertEquals("accepted|[red, blue]|{mode=light}|[a, b]|null", response.body());
                case "scalar" -> assertEquals("accepted|null|null|null|null", response.body());
                case "tags" -> assertEquals("accepted|null|null|null|[red,blue, green]", response.body());
                default -> assertTrue(response.body().startsWith("accepted|"));
            }
        }
    }
}
