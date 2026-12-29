package com.networknt.openapi;

import com.networknt.config.Config;
import com.networknt.exception.ExpiredTokenException;
import com.networknt.httpstring.AttachmentConstants;
import com.networknt.security.SecurityConfig;
import com.networknt.security.VerificationException;
import io.undertow.Undertow;
import io.undertow.connector.PooledByteBuffer;
import io.undertow.server.Connectors;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.handlers.BlockingHandler;
import io.undertow.util.Headers;
import io.undertow.util.ImmediatePooledByteBuffer;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.consumer.InvalidJwtException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.xnio.channels.Channels;
import org.xnio.channels.StreamSourceChannel;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs MCP requests through McpSecurityHandler and OpenApiMcpHandler, with a stub in place of JwtVerifier. A stub
 * token names its key set, audiences, issuer and scopes; like JwtVerifier, the stub throws VerificationException for
 * a token whose key set is not one of the rule's jwkServiceIds, as no key server of the rule has its key.
 */
class McpSecurityHandlerTest {
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final String MODERN_META = "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\","
            + "\"io.modelcontextprotocol/clientCapabilities\":{}}";
    private static final String DELEGATED_AUDIENCE = "petstore-mcp";
    private static final String DISCOVERY_AUDIENCE = "petstore-mcp-discovery";
    private static final String ISSUER = "https://idp.example.com";

    // A stub token: the key set that signed it, and its claims.
    private record Token(String keySet, List<String> audiences, String issuer, Object scopes) { }

    private static final Map<String, Token> TOKENS = Map.of(
            "discovery", new Token("discovery-keys", List.of(DISCOVERY_AUDIENCE), ISSUER, null),
            "read", new Token("delegated-keys", List.of(DELEGATED_AUDIENCE), ISSUER, List.of("read:pets")),
            "write", new Token("delegated-keys", List.of(DELEGATED_AUDIENCE), ISSUER, "openid write:pets"),
            "no-scopes", new Token("delegated-keys", List.of(DELEGATED_AUDIENCE), ISSUER, null),
            "discovery-audience", new Token("delegated-keys", List.of(DISCOVERY_AUDIENCE), ISSUER, List.of("read:pets")),
            "two-audiences", new Token("delegated-keys", List.of("other", DELEGATED_AUDIENCE), ISSUER, List.of("read:pets")),
            "other-issuer", new Token("delegated-keys", List.of(DELEGATED_AUDIENCE), "https://other.example.com", List.of("read:pets")));

    // The rules: anonymous discovery handshake, tools/list with discovery tokens, and everything else with delegated ones.
    private static final List<Map<String, Object>> RULES = List.of(
            Map.of("methods", List.of("initialize", "notifications/initialized", "server/discover"), "anonymous", true),
            Map.of("methods", List.of("tools/list"), "jwkServiceIds", List.of("discovery-keys"), "audiences", List.of(DISCOVERY_AUDIENCE)),
            Map.of("methods", List.of("tools/call", "*"), "jwkServiceIds", List.of("delegated-keys"),
                    "audiences", List.of(DELEGATED_AUDIENCE), "issuers", List.of(ISSUER)));

    private static Undertow backend;
    private static Undertow mcp;
    private static final List<String> backendRequests = new ArrayList<>();
    private static volatile String lastClientIdHeader;
    private static volatile SecurityConfig verifierSettings;
    // The cache prefix and key servers of each verification, in order.
    private static final List<String> verifications = new ArrayList<>();
    private static volatile Map<String, Object> lastAuditInfo;

    @BeforeAll
    static void start() {
        backend = Undertow.builder().addHttpListener(0, "localhost").setHandler(new BlockingHandler(exchange -> {
            synchronized (backendRequests) {
                backendRequests.add(exchange.getRequestMethod() + " " + exchange.getRequestPath());
            }
            lastClientIdHeader = exchange.getRequestHeaders().getFirst("X-Client-Id");
            exchange.getResponseHeaders().put(Headers.CONTENT_TYPE, "application/json");
            exchange.getResponseSender().send("{\"id\":\"123\",\"name\":\"Rex\"}");
        })).build();
        backend.start();
        Map<String, Object> config = new HashMap<>();
        config.put("downstreamHost", "http://localhost:" + port(backend));
        config.put("endpoints", List.of("/pets/{petId}@get", "/pets/{petId}@delete", "/pets/{petId}/photo@get"));
        Config.getInstance().putInConfigCache(OpenApiMcpConfig.CONFIG_NAME, config);
        mcp = start(RULES, true);
    }

    /**
     * Starts McpSecurityHandler and OpenApiMcpHandler with the rules.
     *
     * @param rules     the methodAuths rules
     * @param buffering whether the body is buffered ahead of McpSecurityHandler, as requestInterceptor buffers it
     * @return the server
     */
    private static Undertow start(List<Map<String, Object>> rules, boolean buffering) {
        return start(Map.of("methodAuths", rules), buffering);
    }

    /**
     * Starts McpSecurityHandler and OpenApiMcpHandler with the mcp-security config.
     *
     * @param config    the mcp-security config
     * @param buffering whether the body is buffered ahead of McpSecurityHandler, as requestInterceptor buffers it
     * @return the server
     */
    private static Undertow start(Map<String, Object> config, boolean buffering) {
        Config.getInstance().putInConfigCache(McpSecurityConfig.CONFIG_NAME, config);
        McpSecurityHandler security = new McpSecurityHandler(McpSecurityConfig.load(), settings ->
                (jwt, prefix, path, ids) -> {
                    verifierSettings = settings;
                    return verify(jwt, prefix, path, ids);
                });
        return start(security, buffering);
    }

    private static Undertow start(McpSecurityHandler security, boolean buffering) {
        security.setNext(new OpenApiMcpHandler());
        HttpHandler chain = exchange -> {
            lastAuditInfo = new ConcurrentHashMap<>();
            exchange.putAttachment(AttachmentConstants.AUDIT_INFO, lastAuditInfo);
            if (buffering) buffer(exchange);
            security.handleRequest(exchange);
        };
        // On a worker thread, where buffer() may block, but without startBlocking(), as in the light-4j chain.
        Undertow server = Undertow.builder().addHttpListener(0, "localhost").setHandler(exchange -> {
            if (exchange.isInIoThread()) {
                exchange.dispatch(chain);
            } else {
                chain.handleRequest(exchange);
            }
        }).build();
        server.start();
        return server;
    }

    /**
     * Stands in for requestInterceptor (RequestInterceptorInjectionHandler): buffers the request body in
     * BUFFERED_REQUEST_DATA_KEY and puts it back in the request, reading it from the request channel as
     * requestInterceptor does.
     *
     * @param exchange the request
     * @throws IOException if the body cannot be read
     */
    private static void buffer(HttpServerExchange exchange) throws IOException {
        if (exchange.isRequestComplete()) return;
        StreamSourceChannel channel = exchange.getRequestChannel();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        ByteBuffer chunk = ByteBuffer.allocate(4096);
        while (Channels.readBlocking(channel, chunk) != -1) {
            body.write(chunk.array(), 0, chunk.position());
            chunk.clear();
        }
        PooledByteBuffer[] buffers = {new ImmediatePooledByteBuffer(ByteBuffer.wrap(body.toByteArray()))};
        exchange.putAttachment(AttachmentConstants.BUFFERED_REQUEST_DATA_KEY, buffers);
        Connectors.ungetRequestBytes(exchange, buffers);
        Connectors.resetRequestChannel(exchange);
    }

    @AfterAll
    static void stop() {
        mcp.stop();
        backend.stop();
        Config.getInstance().clearConfigCache(OpenApiMcpConfig.CONFIG_NAME);
        Config.getInstance().clearConfigCache(McpSecurityConfig.CONFIG_NAME);
    }

    @BeforeEach
    void forget() {
        synchronized (backendRequests) {
            backendRequests.clear();
        }
        synchronized (verifications) {
            verifications.clear();
        }
    }

    private static JwtClaims verify(String jwt, String cachePrefix, String requestPath, List<String> jwkServiceIds)
            throws InvalidJwtException, ExpiredTokenException {
        synchronized (verifications) {
            verifications.add(cachePrefix + " " + jwkServiceIds);
        }
        if (jwt.equals("expired")) throw new ExpiredTokenException("Token is expired");
        Token token = TOKENS.get(jwt);
        if (token == null) throw new InvalidJwtException("Invalid JWS Signature", List.of(), null);
        if (jwkServiceIds == null || !jwkServiceIds.contains(token.keySet())) throw new VerificationException("no JWK for kid: " + jwt);
        JwtClaims claims = new JwtClaims();
        claims.setAudience(token.audiences());
        claims.setIssuer(token.issuer());
        claims.setClaim("cid", "client-" + jwt);
        claims.setClaim("eml", "user-" + jwt + "@example.com");
        claims.setClaim("role", "agent");
        if (token.scopes() instanceof List<?> list) claims.setStringListClaim("scp", list.stream().map(String::valueOf).toList());
        if (token.scopes() instanceof String scope) claims.setStringClaim("scope", scope);
        return claims;
    }

    private static String legacy(int id, String method) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + method + "\"}";
    }

    private static String call(String tool) {
        return "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool
                + "\",\"arguments\":{\"petId\":\"123\"}}}";
    }

    // Requests whose rule is anonymous: the request, its extra headers, and the expected status.
    static Stream<Arguments> anonymous() {
        return Stream.of(
                Arguments.of("initialize", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\"}}",
                        List.of("MCP-Protocol-Version", "2025-06-18"), 200),
                Arguments.of("notifications/initialized", "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}",
                        List.of("MCP-Protocol-Version", "2025-06-18"), 202),
                Arguments.of("server/discover", "{\"jsonrpc\":\"2.0\",\"id\":0,\"method\":\"server/discover\",\"params\":{" + MODERN_META + "}}",
                        List.of("MCP-Protocol-Version", "2026-07-28", "Mcp-Method", "server/discover"), 200));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void anonymous(String name, String body, List<String> headers, int status) throws Exception {
        HttpResponse<String> response = send("POST", body, headers);
        assertEquals(status, response.statusCode(), response.body());
        assertEquals(List.of(), verifications);
    }

    // Requests without a token that need one: the method, the body, and why.
    static Stream<Arguments> needsToken() {
        return Stream.of(
                Arguments.of("tools/list, which has a rule with a token", "POST", legacy(2, "tools/list")),
                Arguments.of("tools/call", "POST", call("getPet")),
                Arguments.of("method in no rule: the * rule", "POST", legacy(4, "ping")),
                Arguments.of("batch of anonymous methods", "POST", "[" + legacy(5, "initialize") + "]"),
                Arguments.of("body is not JSON", "POST", "{"),
                Arguments.of("not JSON-RPC 2.0", "POST", "{\"id\":6,\"method\":\"initialize\"}"),
                // Both handlers read the last method, so an anonymous method first does not let tools/call through.
                Arguments.of("duplicate method key", "POST",
                        "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"initialize\",\"method\":\"tools/call\",\"params\":{\"name\":\"getPet\",\"arguments\":{\"petId\":\"123\"}}}"),
                Arguments.of("GET", "GET", null),
                Arguments.of("DELETE", "DELETE", null),
                Arguments.of("not a bearer token", "POST", call("getPet")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void needsToken(String name, String method, String body) throws Exception {
        List<String> headers = name.equals("not a bearer token") ? List.of("Authorization", "Basic dXNlcjpwYXNz") : List.of();
        HttpResponse<String> response = send(method, body, headers);
        assertEquals(401, response.statusCode(), response.body());
        assertTrue(response.body().contains("ERR10002"), response.body());
        assertEquals("Bearer", response.headers().firstValue("WWW-Authenticate").orElse(null));
        assertEquals(List.of(), backendRequests);
    }

    @Test
    void challengeNamesTheResourceMetadata() throws Exception {
        Undertow server = start(Map.of("methodAuths", RULES, "resourceMetadataUrl",
                "https://mcp.example.com/.well-known/oauth-protected-resource"), true);
        try {
            HttpResponse<String> response = send(server, "POST", call("getPet"), List.of("Authorization", "Bearer expired"));
            assertEquals(401, response.statusCode(), response.body());
            assertEquals("Bearer resource_metadata=\"https://mcp.example.com/.well-known/oauth-protected-resource\", "
                    + "error=\"invalid_token\"", response.headers().firstValue("WWW-Authenticate").orElse(null));
        } finally {
            server.stop();
            Config.getInstance().putInConfigCache(McpSecurityConfig.CONFIG_NAME, Map.of("methodAuths", RULES));
        }
    }

    // A token on a method: the method's request, the token, the expected status and status code (null for 200).
    static Stream<Arguments> tokenPerMethod() {
        return Stream.of(
                Arguments.of("discovery token on tools/list", legacy(2, "tools/list"), "discovery", 200, null),
                Arguments.of("delegated token on tools/list: other key servers", legacy(2, "tools/list"), "read", 401, "ERR10000"),
                Arguments.of("delegated token on tools/call", call("getPet"), "read", 200, null),
                Arguments.of("discovery token on tools/call: other key servers", call("getPet"), "discovery", 401, "ERR10000"),
                Arguments.of("same key servers, discovery audience on tools/call", call("getPet"), "discovery-audience", 401, "ERR10000"),
                Arguments.of("one of two audiences matches", call("getPet"), "two-audiences", 200, null),
                Arguments.of("other issuer", call("getPet"), "other-issuer", 401, "ERR10000"),
                Arguments.of("expired", call("getPet"), "expired", 401, "ERR10001"),
                Arguments.of("unknown token", call("getPet"), "forged", 401, "ERR10000"),
                Arguments.of("delegated token on a method in no rule", legacy(4, "ping"), "read", 200, null));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void tokenPerMethod(String name, String body, String token, int status, String code) throws Exception {
        HttpResponse<String> response = send("POST", body, List.of("Authorization", "Bearer " + token, "MCP-Protocol-Version", "2025-06-18"));
        assertEquals(status, response.statusCode(), response.body());
        if (code != null) {
            assertTrue(response.body().contains(code), response.body());
            assertEquals("Bearer error=\"invalid_token\"", response.headers().firstValue("WWW-Authenticate").orElse(null));
            assertEquals(List.of(), backendRequests);
        }
    }

    @Test
    void bodyNotBufferedAheadIsRefused() throws Exception {
        Undertow server = start(RULES, false);
        try {
            HttpResponse<String> response = send(server, "POST", legacy(2, "initialize"), List.of());
            assertEquals(500, response.statusCode(), response.body());
            assertTrue(response.body().contains("ERR10057"), response.body());
            assertEquals(List.of(), verifications);
        } finally {
            server.stop();
            Config.getInstance().putInConfigCache(McpSecurityConfig.CONFIG_NAME, Map.of("methodAuths", RULES));
        }
    }

    @Test
    void expectContinueIsRefusedSoThatTheClientSendsTheBody() throws Exception {
        // requestInterceptor does not buffer a request with Expect: 100-continue.
        Undertow server = start(RULES, false);
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port(server) + "/mcp"))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer read")
                    .expectContinue(true)
                    .POST(HttpRequest.BodyPublishers.ofString(call("getPet"))).build();
            HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(417, response.statusCode(), response.body());
            assertEquals(List.of(), verifications);
        } finally {
            server.stop();
            Config.getInstance().putInConfigCache(McpSecurityConfig.CONFIG_NAME, Map.of("methodAuths", RULES));
        }
    }

    @Test
    void eachRuleUsesItsKeyServersAndItsOwnCachePrefix() throws Exception {
        send("POST", legacy(2, "tools/list"), List.of("Authorization", "Bearer discovery"));
        send("POST", call("getPet"), List.of("Authorization", "Bearer discovery"));
        assertEquals(2, verifications.size());
        assertTrue(verifications.get(0).endsWith("[discovery-keys]"), verifications.toString());
        assertTrue(verifications.get(1).endsWith("[delegated-keys]"), verifications.toString());
        // A token cached as verified for tools/list is not taken from the cache for tools/call.
        assertNotEquals(verifications.get(0).split(" ")[0], verifications.get(1).split(" ")[0]);
    }

    @Test
    void callerIsAuditedAsByLight4jJwtHandlers() throws Exception {
        send("POST", call("getPet"), List.of("Authorization", "Bearer read", "caller_id", "mcp-gateway"));
        assertEquals("client-read", lastAuditInfo.get("client_id"));
        assertEquals(ISSUER, lastAuditInfo.get("issuer_claims"));
        assertEquals("user-read@example.com", lastAuditInfo.get("email"));
        assertEquals("agent", lastAuditInfo.get("role"));
        assertEquals("mcp-gateway", lastAuditInfo.get("caller_id"));
        assertEquals("getPet", lastAuditInfo.get("toolName"));
        assertEquals("/pets/{petId}@get", lastAuditInfo.get("endpoint"));
    }

    @Test
    void failedReloadThrottlesConcurrentRequestsAndRecovers() throws Exception {
        AtomicLong now = new AtomicLong();
        AtomicInteger builds = new AtomicInteger();
        CountDownLatch rebuilding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Undertow server = start(new McpSecurityHandler(McpSecurityConfig.load(), settings -> {
            int attempt = builds.incrementAndGet();
            if (attempt == 1) return (jwt, prefix, path, ids) -> {
                throw new AssertionError("Used the previous verifier after reload");
            };
            if (attempt == 2) {
                rebuilding.countDown();
                try {
                    assertTrue(release.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
                throw new IllegalStateException("failed reload");
            }
            if (attempt == 3) throw new IllegalStateException("failed retry");
            return McpSecurityHandlerTest::verify;
        }, now::get), true);
        try {
            Config.getInstance().putInConfigCache("security", Map.of("ignoreJwtExpiry", false));
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port(server) + "/mcp"))
                    .header("Authorization", "Bearer discovery").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(legacy(2, "tools/list"))).build();
            var first = CLIENT.sendAsync(request, HttpResponse.BodyHandlers.ofString());
            assertTrue(rebuilding.await(5, TimeUnit.SECONDS));
            assertUnavailable(CLIENT.sendAsync(request, HttpResponse.BodyHandlers.ofString()).get(5, TimeUnit.SECONDS));
            now.set(TimeUnit.SECONDS.toNanos(5));
            release.countDown();
            assertUnavailable(first.get(5, TimeUnit.SECONDS));

            now.addAndGet(TimeUnit.SECONDS.toNanos(30) - 1);
            assertUnavailable(CLIENT.send(request, HttpResponse.BodyHandlers.ofString()));
            assertEquals(2, builds.get());
            now.incrementAndGet();
            assertUnavailable(CLIENT.send(request, HttpResponse.BodyHandlers.ofString()));
            assertEquals(3, builds.get());

            now.addAndGet(TimeUnit.SECONDS.toNanos(30) - 1);
            assertUnavailable(CLIENT.send(request, HttpResponse.BodyHandlers.ofString()));
            assertEquals(3, builds.get());
            assertTrue(verifications.isEmpty());
            now.incrementAndGet();
            assertEquals(200, CLIENT.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(200, CLIENT.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(4, builds.get());
            assertEquals(2, verifications.size());
        } finally {
            release.countDown();
            server.stop();
            Config.getInstance().clearConfigCache("security");
        }
    }

    private static void assertUnavailable(HttpResponse<String> response) {
        assertEquals(503, response.statusCode(), response.body());
        assertTrue(response.body().contains("ERR10100"), response.body());
        assertTrue(response.headers().firstValue("WWW-Authenticate").isEmpty());
    }

    @Test
    void correctedConfigurationBypassesRetryDelay() throws Exception {
        AtomicInteger builds = new AtomicInteger();
        Undertow server = start(new McpSecurityHandler(McpSecurityConfig.load(), settings -> {
            if (builds.incrementAndGet() == 2) throw new IllegalStateException("failed reload");
            return McpSecurityHandlerTest::verify;
        }, () -> 0L), true);
        try {
            List<String> headers = List.of("Authorization", "Bearer discovery");
            Config.getInstance().putInConfigCache("security", Map.of("ignoreJwtExpiry", true));
            assertUnavailable(send(server, "POST", legacy(2, "tools/list"), headers));
            Config.getInstance().putInConfigCache("security", Map.of("ignoreJwtExpiry", false));
            assertEquals(200, send(server, "POST", legacy(2, "tools/list"), headers).statusCode());
            assertEquals(3, builds.get());
        } finally {
            server.stop();
            Config.getInstance().clearConfigCache("security");
        }
    }

    @Test
    void passThroughClaimsReachTheBackend() throws Exception {
        Config.getInstance().putInConfigCache("security", Map.of("passThroughClaims", Map.of("cid", "X-Client-Id")));
        try {
            send("POST", call("getPet"), List.of("Authorization", "Bearer read"));
            assertSame(SecurityConfig.load(), verifierSettings);
            assertEquals("client-read", lastClientIdHeader);
        } finally {
            Config.getInstance().clearConfigCache("security");
        }
    }

    @Test
    void missingClaimDoesNotClearAnotherClaimWithTheSameHeader() throws Exception {
        var mappings = new LinkedHashMap<String, String>();
        mappings.put("cid", "X-Client-Id");
        mappings.put("absent", "X-Client-Id");
        Config.getInstance().putInConfigCache("security", Map.of("passThroughClaims", mappings));
        try {
            var response = send("POST", call("getPet"), List.of("Authorization", "Bearer read", "X-Client-Id", "spoofed"));
            assertEquals(200, response.statusCode());
            assertEquals("client-read", lastClientIdHeader);
        } finally {
            Config.getInstance().clearConfigCache("security");
        }
    }

    @Test
    void clientCannotSetAPassThroughHeaderWhoseClaimIsAbsent() throws Exception {
        Config.getInstance().putInConfigCache("security", Map.of("passThroughClaims", Map.of("absent", "X-Client-Id")));
        try {
            send("POST", call("getPet"), List.of("Authorization", "Bearer read", "X-Client-Id", "spoofed"));
            assertEquals(List.of("GET /pets/123"), backendRequests);
            assertEquals(null, lastClientIdHeader);
        } finally {
            Config.getInstance().clearConfigCache("security");
        }
    }

    @Test
    void toolWithTheRequiredScopeIsCalled() throws Exception {
        HttpResponse<String> response = send("POST", call("getPet"), List.of("Authorization", "Bearer read"));
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(false, json(response).path("result").path("isError").asBoolean(true), response.body());
        assertEquals(List.of("GET /pets/123"), backendRequests);
    }

    @Test
    void scopeClaimAsAString() throws Exception {
        HttpResponse<String> response = send("POST", call("deletePet"), List.of("Authorization", "Bearer write"));
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(List.of("DELETE /pets/123"), backendRequests);
    }

    @Test
    void toolWithoutTheRequiredScopeIsRefused() throws Exception {
        HttpResponse<String> response = send("POST", call("deletePet"), List.of("Authorization", "Bearer read"));
        assertEquals(403, response.statusCode(), response.body());
        assertTrue(response.body().contains("ERR10005"), response.body());
        assertTrue(response.body().contains("write:pets"), response.body());
        assertEquals("Bearer error=\"insufficient_scope\", scope=\"write:pets\"",
                response.headers().firstValue("WWW-Authenticate").orElse(null));
        assertEquals("deletePet", lastAuditInfo.get("toolName"));
        assertEquals("/pets/{petId}@delete", lastAuditInfo.get("endpoint"));
        assertEquals(List.of(), backendRequests);
    }

    @Test
    void tokenWithoutScopesIsRefusedAToolThatRequiresOne() throws Exception {
        HttpResponse<String> response = send("POST", call("getPet"), List.of("Authorization", "Bearer no-scopes"));
        assertEquals(403, response.statusCode(), response.body());
        assertEquals(List.of(), backendRequests);
    }

    @Test
    void toolThatRequiresNoScope() throws Exception {
        HttpResponse<String> response = send("POST", call("getPetPhoto"), List.of("Authorization", "Bearer no-scopes"));
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(List.of("GET /pets/123/photo"), backendRequests);
    }

    @Test
    void unknownToolIsLeftToOpenApiMcpHandler() throws Exception {
        HttpResponse<String> response = send("POST", call("feedPet"), List.of("Authorization", "Bearer read"));
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(-32602, json(response).path("error").path("code").asInt(), response.body());
    }

    @Test
    void getWithATokenReachesOpenApiMcpHandler() throws Exception {
        HttpResponse<String> response = send("GET", null, List.of("Authorization", "Bearer read"));
        assertEquals(405, response.statusCode(), response.body());
    }

    @Test
    void ruleWithoutScopeVerification() throws Exception {
        Undertow server = start(List.of(Map.of("methods", List.of("*"), "jwkServiceIds", List.of("delegated-keys"), "verifyScopes", false)), true);
        try {
            HttpResponse<String> response = send(server, "POST", call("deletePet"), List.of("Authorization", "Bearer read"));
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(List.of("DELETE /pets/123"), backendRequests);
        } finally {
            server.stop();
            Config.getInstance().putInConfigCache(McpSecurityConfig.CONFIG_NAME, Map.of("methodAuths", RULES));
        }
    }

    @Test
    void toolScopesComeFromTheSpec() {
        Map<String, List<String>> scopes = new HashMap<>();
        for (McpTool tool : McpToolFactory.create(OpenApiMcpHandler.loadSpec(), List.of("/pets/{petId}@get", "/pets/{petId}@delete", "/pets/{petId}/photo@get"))) {
            scopes.put(tool.name(), tool.scopes());
        }
        assertEquals(Map.of("getPet", List.of("read:pets", "admin:pets"), "deletePet", List.of("write:pets"), "getPetPhoto", List.of()), scopes);
    }

    private static HttpResponse<String> send(String method, String body, List<String> headers) throws Exception {
        return send(mcp, method, body, headers);
    }

    private static HttpResponse<String> send(Undertow server, String method, String body, List<String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port(server) + "/mcp"))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        for (int i = 0; i < headers.size(); i += 2) builder.header(headers.get(i), headers.get(i + 1));
        return CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode json(HttpResponse<String> response) throws java.io.IOException {
        return OpenApiMcpHandler.MAPPER.readTree(response.body());
    }

    private static int port(Undertow server) {
        return ((InetSocketAddress) server.getListenerInfo().getFirst().getAddress()).getPort();
    }
}
