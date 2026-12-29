package com.networknt.openapi;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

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
    private static final AtomicReference<Map<String, Object>> payloadRef = new AtomicReference<>();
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
        if (path != null) condition.setPropertyPath("pathParameters." + path);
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
        var rules = new HashMap<String, Rule>();
        rules.put("scalar", rule("scalar", "code.First", "notEquals", "a,b"));
        rules.put("array", rule("array", "tags.First", "equals", "a,b"));
        rules.put("object", rule("object", "options.mode", "equals", "a,b"));
        rules.put("alias", rule("alias", "mode.First", "notEquals", "a,b"));
        rules.put("legacy", rule("legacy", "options.First", "notEquals", "mode,blocked"));
        rules.put("last", rule("last", "tags.Last", "equals", "b,c"));
        var queryRule = rule("query", null, "equals", "42");
        queryRule.getConditions().iterator().next().setPropertyPath("queryParameters.id.First");
        rules.put("query", queryRule);
        rules.put("ordinary", rule("ordinary", "id.First", "equals", "42"));
        rules.put("first", rule("first", "ids.First", "notContains", "secret"));
        rules.put("label", rule("label", "ids.Last", "notContains", "secret"));
        rules.put("all", rule("all", "ids", "containsNone", "secret"));
        rules.put("pair", rule("pair", "mode", "containsNone", "blocked"));
        rules.put("whole", rule("whole", "options", "notContains", "mode,blocked"));
        rules.put("containsNone", rule("containsNone", "options", "containsNone", "mode,blocked"));
        rules.put("payload", rule("payload", null, "notContains", "private-test-value"));
        rules.put("membership", rule("membership", "ids", "containsNone", "a,secret"));
        rules.put("span", rule("span", "ids", "notContains", "a,secret"));
        rules.put("labelSpan", rule("labelSpan", "ids", "notContains", ".a.secret"));
        rules.put("present", rule("present", "options", "isNotNull", ""));
        rules.put("nonempty", rule("nonempty", "options", "isNotEmpty", ""));
        rules.put("nonblank", rule("nonblank", "options", "isNotBlank", ""));
        var parent = rule("parent", null, "notContains", "blocked");
        parent.getConditions().iterator().next().setPropertyPath("pathParameters");
        rules.put("parent", parent);
        rules.put("parentDot", rule("parentDot", "", "notContains", "a,secret"));
        rules.put("labelFirst", rule("labelFirst", "ids.First", "notEquals", ".secret"));
        rules.put("labelLast", rule("labelLast", "ids.Last", "notEquals", ".secret"));
        rules.put("labelWhole", rule("labelWhole", "ids", "containsNone", ".secret"));
        rules.put("matrixSpan", rule("matrixSpan", "ids", "notContains", "a,secret"));
        rules.put("matrixRepeat", rule("matrixRepeat", "ids", "containsNone", "a;ids=secret"));
        rules.put("matrixEmpty", rule("matrixEmpty", "ids", "isNotEmpty", ""));
        rules.put("arrayText", rule("arrayText", "ids", "notEquals", "a"));
        rules.put("item", rule("item", "ids", "containsNone", "secret"));
        var executor = new MultiThreadRuleExecutor(rules, new RuleEngine(rules, null)) {
            @Override
            public Map<String, Object> executeRules(String endpoint, String type, Map<String, Object> payload) {
                var result = super.executeRules(endpoint, type, payload);
                if (endpoint.startsWith("/api/changed/")) {
                    setEndpointRules(new HashMap<>(getEndpointRules()));
                }
                return result;
            }
        };
        var endpoints = new HashMap<String, Object>();
        endpoints.put("/api/scalar/{code}@get", Map.of("req-acc", List.of("scalar")));
        endpoints.put("/api/array/{tags}@get", Map.of("req-acc", List.of("array")));
        endpoints.put("/api/repeated/{tags}@get", Map.of("req-acc", List.of("array")));
        endpoints.put("/api/object/{options}@get", Map.of("req-acc", List.of("object")));
        endpoints.put("/api/exploded/{options}@get", Map.of("req-acc", List.of("object")));
        endpoints.put("/api/alias/{options}@get", Map.of("req-acc", List.of("alias")));
        endpoints.put("/api/declared/{options}@get", Map.of("req-acc", List.of("legacy")));
        endpoints.put("/api/legacy/{options}@get", Map.of("req-acc", List.of("legacy")));
        endpoints.put("/api/mixed/{id}/{tags}@get", Map.of("req-acc", List.of("last")));
        endpoints.put("/api/uncaptured/{id}@get", Map.of("req-acc", List.of("ordinary")));
        endpoints.put("/query/{id}@get", Map.of("req-acc", List.of("query")));
        endpoints.put("/api/ordinary/{id}@get", Map.of("req-acc", List.of("ordinary")));
        endpoints.put("/api/items/{ids}@get", Map.of("req-acc", List.of("first")));
        endpoints.put("/api/label/{ids}@get", Map.of("req-acc", List.of("label")));
        endpoints.put("/api/all/{ids}@get", Map.of("req-acc", List.of("all")));
        endpoints.put("/api/pair/{left}/and/{right}@get", Map.of("req-acc", List.of("pair")));
        endpoints.put("/api/simple/{options}@get", Map.of("req-acc", List.of("whole")));
        endpoints.put("/api/whole/{options}@get", Map.of("req-acc", List.of("containsNone")));
        endpoints.put("/api/payload/{code}@get", Map.of("req-acc", List.of("payload")));
        endpoints.put("/api/membership/{ids}@get", Map.of("req-acc", List.of("membership")));
        endpoints.put("/api/span/{ids}@get", Map.of("req-acc", List.of("span")));
        endpoints.put("/api/labelSpan/{ids}@get", Map.of("req-acc", List.of("labelSpan")));
        endpoints.put("/api/logged/{options}@get", Map.of("req-acc", List.of("present")));
        endpoints.put("/api/present/{options}@GET", Map.of("req-acc", List.of(Map.of("ruleId", "present"))));
        endpoints.put("/api/changed/{options}@get", Map.of("req-acc", List.of("present")));
        endpoints.put("/api/nonempty/{options}@get", Map.of("req-acc", List.of("nonempty")));
        endpoints.put("/api/nonblank/{options}@get", Map.of("req-acc", List.of("nonblank")));
        endpoints.put("/api/parent/{options}@get", Map.of("req-acc", List.of("parent")));
        endpoints.put("/api/parentDot/{ids}@get", Map.of("req-acc", List.of("parentDot")));
        endpoints.put("/api/labelFirst/{ids}@get", Map.of("req-acc", List.of("labelFirst")));
        endpoints.put("/api/labelLast/{ids}@get", Map.of("req-acc", List.of("labelLast")));
        endpoints.put("/api/labelWhole/{ids}@get", Map.of("req-acc", List.of("labelWhole")));
        endpoints.put("/api/matrixSpan/{ids}@get", Map.of("req-acc", List.of("matrixSpan")));
        endpoints.put("/api/matrixRepeat/{ids}@get", Map.of("req-acc", List.of("matrixRepeat")));
        endpoints.put("/api/matrixEmpty/{ids}@get", Map.of("req-acc", List.of("matrixEmpty")));
        endpoints.put("/api/arrayText/{ids}@get", Map.of("req-acc", List.of("arrayText")));
        endpoints.put("/api/labelItem/{ids}@get", Map.of("req-acc", List.of("item")));
        endpoints.put("/api/matrixItem/{ids}@get", Map.of("req-acc", List.of("item")));
        executor.setEndpointRules(endpoints);
        var access = new AccessControlHandler(executor) {
            @Override
            protected void populateRuleEnginePayload(HttpServerExchange exchange, Map<String, Object> audit,
                                                      Map<String, Object> payload) {
                super.populateRuleEnginePayload(exchange, audit, payload);
                // A handler may log the redacted payload before rule evaluation.
                if (exchange.getRequestPath().contains("/logged/")) {
                    LoggerFactory.getLogger(PathParameterAccessTest.class).debug("Payload {}", payload);
                }
                payloadRef.set(payload);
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
        }).get("/query/{id}", exchange -> {
            // Mirror light-4j's compatibility alias after caller-supplied query values.
            String id = exchange.getAttachment(PathTemplateMatch.ATTACHMENT_KEY).getParameters().get("id");
            exchange.addQueryParam("id", id);
            exchange.addPathParam("id", id);
            exchange.putAttachment(AttachmentConstants.AUDIT_INFO, new HashMap<>(Map.of(Constants.ENDPOINT_STRING, "/query/{id}@get")));
            access.handleRequest(exchange);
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
                arguments("parent/mode,blocked", "options", Map.of("mode", "blocked"), 403),
                arguments("parentDot/a,secret", "ids", List.of("a", "secret"), 403),
                arguments("labelFirst/.secret", "ids", List.of("secret"), 403),
                arguments("labelLast/.secret", "ids", List.of("secret"), 403),
                arguments("labelWhole/.secret", "ids", List.of("secret"), 403),
                arguments("matrixSpan/;ids=a,secret", "ids", List.of("a", "secret"), 403),
                arguments("matrixRepeat/;ids=a;ids=secret", "ids", List.of("a", "secret"), 403),
                arguments("labelItem/.secret", "ids", List.of("secret"), 403),
                arguments("labelItem/.light", "ids", List.of("light"), 200),
                arguments("matrixItem/;ids=a,secret", "ids", List.of("a", "secret"), 403),
                arguments("matrixItem/;ids=a,light", "ids", List.of("a", "light"), 200),
                arguments("matrixEmpty/;ids=", "ids", List.of(), 403),
                arguments("matrixEmpty/;ids=a", "ids", List.of("a"), 200),
                arguments("arrayText/a", "ids", List.of("a"), 403),
                arguments("membership/a,secret", "ids", List.of("a", "secret"), 403),
                arguments("span/a,secret", "ids", List.of("a", "secret"), 403),
                arguments("labelSpan/.a.secret", "ids", List.of("a", "secret"), 403),
                arguments("logged/mode,light", "options", Map.of("mode", "light"), 200),
                arguments("changed/mode,light", "options", Map.of("mode", "light"), 403),
                arguments("present/mode,light", "options", Map.of("mode", "light"), 200),
                arguments("nonempty/;options=mode,light", "options", Map.of("mode", "light"), 200),
                arguments("nonempty/;options", "options", Map.of(), 403),
                arguments("nonblank/;options", "options", Map.of(), 403),
                arguments("nonblank/;options=mode,light", "options", Map.of("mode", "light"), 200),
                arguments("items/a,secret", "ids", List.of("a", "secret"), 403),
                arguments("items/a,b", "ids", List.of("a", "b"), 403),
                arguments("items/a", "ids", List.of("a"), 200),
                arguments("label/.secret,a", "ids", List.of("secret", "a"), 403),
                arguments("label/.a,b", "ids", List.of("a", "b"), 403),
                arguments("label/.a", "ids", List.of("a"), 403),
                arguments("all/a,secret", "ids", List.of("a", "secret"), 403),
                arguments("all/a,b", "ids", List.of("a", "b"), 200),
                arguments("pair/;mode=blocked/and/;mode=light", "left", Map.of("mode", "blocked"), 403),
                arguments("pair/;mode=dark/and/;mode=light", "left", Map.of("mode", "dark"), 200),
                arguments("simple/mode,blocked", "options", Map.of("mode", "blocked"), 403),
                arguments("whole/mode,blocked", "options", Map.of("mode", "blocked"), 403),
                arguments("payload/;code=test", "code", "test", 403),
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
                arguments("/query/42?view=full", "id", List.of("42"), 200),
                arguments("/query/42?id=42", "id", List.of("42"), 200),
                arguments("/query/99", "id", List.of("99"), 403),
                arguments("/raw/42", "id", List.of("42"), 200),
                arguments("/raw/43", "id", List.of("43"), 403),
                arguments("ordinary/42;view=full", "id", List.of("42"), 200),
                arguments("ordinary/42", "id", List.of("42"), 200),
                arguments("ordinary/43", "id", List.of("43"), 403));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/query/99?id=42", "/query/42?id=42&id=99", "ordinary/42?id=99",
            "ordinary/99;id=42", "/raw/99;id=42", "ordinary/42;id=99",
            "scalar/99;code=42", "uncaptured/99;id=42", "mixed/99/;tags=a,b%2Cc;id=42"})
    void rejectsConflictingRouteValuesBeforeRuleEvaluation(String path) throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(5)).build();
        assertAll(() -> checkConflict(http1, request), () -> checkConflict(http2, request));
    }

    private static void checkConflict(HttpClient client, HttpRequest request) throws Exception {
        payloadRef.set(null);
        serviceInput.set(null);
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(client.version(), response.version());
        assertEquals(403, response.statusCode(), response.version().toString());
        assertTrue(response.body().contains("ERR10067"), response.body());
        assertNull(payloadRef.get());
        assertNull(serviceInput.get());
    }

    @ParameterizedTest
    @MethodSource("requests")
    void authorizesTheServiceValue(String path, String name, Object expected, int status) {
        var request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(5))
                .header("X-Test-Private", "private-test-value").build();
        var trace = (Logger) LoggerFactory.getLogger("rule.trace");
        Level previous = trace.getLevel();
        try {
            for (Level level : List.of(Level.INFO, Level.DEBUG)) {
                trace.setLevel(level);
                assertAll(level.toString(), () -> check(http1, request, name, expected, status),
                        () -> check(http2, request, name, expected, status));
            }
        } finally {
            trace.setLevel(previous);
        }
    }

    private static List<?> values(Object input) {
        assertInstanceOf(Deque.class, input);
        return List.copyOf((Deque<?>) input);
    }

    private static void check(HttpClient client, HttpRequest request, String name, Object expected, int status) throws Exception {
        payloadRef.set(null);
        ruleInput.set(null);
        serviceInput.set(null);
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        String detail = response.version() + " " + request.uri() + " " + response.body();
        assertEquals(client.version(), response.version(), detail);
        assertEquals(status, response.statusCode(), detail);
        // Inspect diagnostics only after authorization has finished.
        assertEquals("[access control payload redacted]", payloadRef.get().toString());
        if (request.uri().getPath().contains("/mixed/")) {
            assertEquals(List.of("42"), values(ruleInput.get().get("id")));
        }
        if (request.uri().getPath().contains("/pair/")) {
            assertEquals(List.of(((Map<?, ?>) expected).get("mode"), "light"), values(ruleInput.get().get("mode")));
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
