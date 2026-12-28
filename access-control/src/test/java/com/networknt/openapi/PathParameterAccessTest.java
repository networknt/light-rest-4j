package com.networknt.openapi;

import com.networknt.httpstring.AttachmentConstants;
import com.networknt.rule.MultiThreadRuleExecutor;
import com.networknt.rule.Rule;
import com.networknt.rule.RuleCondition;
import com.networknt.rule.RuleConditionValue;
import com.networknt.rule.RuleEngine;
import com.networknt.utility.Constants;
import io.undertow.Handlers;
import io.undertow.Undertow;
import io.undertow.UndertowOptions;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.PathTemplateMatch;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class PathParameterAccessTest {
    private static final AtomicReference<String> diagnostic = new AtomicReference<>();
    private static final AtomicReference<Map<?, ?>> ruleInput = new AtomicReference<>();
    private static final AtomicReference<Map<?, ?>> serviceInput = new AtomicReference<>();
    private static OpenApiRouting previous;
    private static Undertow server;
    private static HttpClient http1;
    private static HttpClient http2;
    private static URI base;

    private static Rule rule(String id, String path, String operator, String value) {
        var condition = new RuleCondition();
        condition.setConditionId("check");
        condition.setIndex(1);
        condition.setPropertyPath("pathParameters." + path);
        condition.setOperatorCode(operator);
        condition.setConditionValues(List.of(new RuleConditionValue("value", false, value)));
        var rule = new Rule();
        rule.setRuleId(id);
        rule.setConditions(List.of(condition));
        rule.setConditionExpression("check");
        rule.setActions(List.of());
        return rule;
    }

    @BeforeAll
    static void start() throws Exception {
        previous = OpenApiHandler.routingSnapshot();
        var rules = Map.of(
                "scalar", rule("scalar", "code.First", "notEquals", "a,b"),
                "array", rule("array", "tags.First", "equals", "a,b"),
                "object", rule("object", "options.mode", "equals", "a,b"),
                "alias", rule("alias", "mode.First", "notEquals", "a,b"),
                "legacy", rule("legacy", "options.First", "notEquals", "mode,blocked"),
                "last", rule("last", "tags.Last", "equals", "b,c"),
                "ordinary", rule("ordinary", "id.First", "equals", "42"));
        var executor = new MultiThreadRuleExecutor(rules, new RuleEngine(rules, null)) {};
        executor.setEndpointRules(Map.of(
                "/api/scalar/{code}@get", Map.of("req-acc", List.of("scalar")),
                "/api/array/{tags}@get", Map.of("req-acc", List.of("array")),
                "/api/repeated/{tags}@get", Map.of("req-acc", List.of("array")),
                "/api/object/{options}@get", Map.of("req-acc", List.of("object")),
                "/api/exploded/{options}@get", Map.of("req-acc", List.of("object")),
                "/api/alias/{options}@get", Map.of("req-acc", List.of("alias")),
                "/api/declared/{options}@get", Map.of("req-acc", List.of("legacy")),
                "/api/legacy/{options}@get", Map.of("req-acc", List.of("legacy")),
                "/api/mixed/{id}/{tags}@get", Map.of("req-acc", List.of("last")),
                "/api/ordinary/{id}@get", Map.of("req-acc", List.of("ordinary"))));
        var access = new AccessControlHandler(executor) {
            @Override
            protected void populateRuleEnginePayload(HttpServerExchange exchange, Map<String, Object> audit,
                                                      Map<String, Object> payload) {
                super.populateRuleEnginePayload(exchange, audit, payload);
                diagnostic.set(payload.toString());
                ruleInput.set((Map<?, ?>) payload.get("pathParameters"));
            }
        };
        access.setNext(exchange -> {
            serviceInput.set(OpenApiHandler.getPathParameters(exchange));
            exchange.getResponseSender().send("allowed");
        });
        var api = new OpenApiHandler("openapi-handler-rule-paths");
        api.setNext(access);
        var routes = Handlers.routing(false).get("/api/ordinary/{id}", exchange -> {
            var match = exchange.getAttachment(PathTemplateMatch.ATTACHMENT_KEY);
            exchange.addPathParam("id", match.getParameters().get("id"));
            api.handleRequest(exchange);
        }).get("/api/mixed/{id}/", exchange -> {
            exchange.addPathParam("id", exchange.getAttachment(PathTemplateMatch.ATTACHMENT_KEY).getParameters().get("id"));
            api.handleRequest(exchange);
        }).get("/raw/{id}", exchange -> {
            exchange.addPathParam("id", exchange.getAttachment(PathTemplateMatch.ATTACHMENT_KEY).getParameters().get("id"));
            exchange.putAttachment(AttachmentConstants.AUDIT_INFO, new HashMap<>(Map.of(Constants.ENDPOINT_STRING, "/api/ordinary/{id}@get")));
            access.handleRequest(exchange);
        }).get("/upgrade", exchange -> exchange.getResponseSender().send("ready")).setFallbackHandler(api);
        server = Undertow.builder().addHttpListener(0, "127.0.0.1")
                .setServerOption(UndertowOptions.ENABLE_HTTP2, true)
                .setIoThreads(1).setWorkerThreads(2).setHandler(routes).build();
        server.start();
        int port = ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort();
        base = URI.create("http://127.0.0.1:" + port + "/api/");
        http1 = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
        http2 = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).build();
        // Complete the cleartext upgrade before exercising matrix parameters.
        var upgrade = HttpRequest.newBuilder(base.resolve("/upgrade")).timeout(Duration.ofSeconds(5)).build();
        assertEquals(HttpClient.Version.HTTP_2, http2.send(upgrade, HttpResponse.BodyHandlers.discarding()).version());
    }

    @AfterAll
    static void stop() {
        if (http2 != null) http2.close();
        if (http1 != null) http1.close();
        if (server != null) server.stop();
        OpenApiHandler.publishRouting(previous);
    }

    static Stream<Arguments> requests() {
        return Stream.of(
                arguments("scalar/;code=a,b", "code", "a,b", 403),
                arguments("scalar/;code=a%2Cb", "code", "a,b", 403),
                arguments("scalar/;code=a,c", "code", "a,c", 200),
                arguments("scalar/;code=a%2Bc%2Cd", "code", "a+c,d", 200),
                arguments("array/;tags=a%2Cb,c", "tags", List.of("a,b", "c"), 200),
                arguments("array/;tags=", "tags", List.of(), 403),
                arguments("array/;tags=a,b,c", "tags", List.of("a", "b", "c"), 403),
                arguments("repeated/;tags=a,b;tags=c", "tags", List.of("a,b", "c"), 200),
                arguments("repeated/;tags=a;tags=b", "tags", List.of("a", "b"), 403),
                arguments("object/;options=mode,a%2Cb", "options", Map.of("mode", "a,b"), 200),
                arguments("object/;options=mode,other", "options", Map.of("mode", "other"), 403),
                arguments("exploded/;mode=a,b", "options", Map.of("mode", "a,b"), 200),
                arguments("exploded/;mode=other", "options", Map.of("mode", "other"), 403),
                arguments("alias/;mode=a,b", "options", Map.of("mode", "a,b"), 403),
                arguments("alias/;mode=a,c", "options", Map.of("mode", "a,c"), 200),
                arguments("declared/;options=First,other", "options", Map.of("First", "other"), 200),
                arguments("legacy/;options=mode,blocked,First,other", "options", Map.of("mode", "blocked", "First", "other"), 403),
                arguments("legacy/;options=mode,blocked", "options", Map.of("mode", "blocked"), 403),
                arguments("mixed/42/;tags=a,b%2Cc", "tags", List.of("a", "b,c"), 200),
                arguments("mixed/42/;tags=a,b,c", "tags", List.of("a", "b", "c"), 403),
                arguments("/raw/42", "id", List.of("42"), 200),
                arguments("/raw/43", "id", List.of("43"), 403),
                arguments("ordinary/42", "id", List.of("42"), 200),
                arguments("ordinary/43", "id", List.of("43"), 403));
    }

    @ParameterizedTest
    @MethodSource("requests")
    void authorizesTheServiceValue(String path, String name, Object expected, int status) {
        var request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(5))
                .header("X-Test-Private", "private-test-value").build();
        assertAll(() -> check(http1, request, name, expected, status),
                () -> check(http2, request, name, expected, status));
    }

    private static List<?> values(Object input) {
        assertInstanceOf(Deque.class, input);
        return List.copyOf((Deque<?>) input);
    }

    private static void check(HttpClient client, HttpRequest request, String name, Object expected, int status) throws Exception {
        ruleInput.set(null);
        serviceInput.set(null);
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        String detail = response.version() + " " + request.uri() + " " + response.body();
        assertEquals(client.version(), response.version(), detail);
        assertEquals(status, response.statusCode(), detail);
        assertFalse(diagnostic.get().contains("private-test-value"));
        if (request.uri().getPath().contains("/mixed/")) {
            assertEquals(List.of("42"), values(ruleInput.get().get("id")));
        }
        Object input = ruleInput.get().get(name);
        if (expected instanceof Map) {
            assertEquals(expected, input, detail);
        } else {
            assertEquals(expected instanceof List ? expected : List.of(expected),
                    values(input), detail);
        }
        if (status == 200) {
            Object actual = serviceInput.get().get(name);
            assertEquals(expected, actual instanceof Deque<?> deque ? List.copyOf(deque) : actual, detail);
        } else {
            assertTrue(response.body().contains("ERR10067"), detail);
            assertNull(serviceInput.get(), detail);
        }
    }
}
