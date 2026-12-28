/*
 * Copyright (c) 2016 Network New Technologies Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.networknt.openapi;

import com.networknt.access.AccessControlConfig;
import com.networknt.body.BodyHandler;
import com.networknt.http.HttpMethod;
import com.networknt.httpstring.AttachmentConstants;
import com.networknt.rule.MultiThreadRuleExecutor;
import com.networknt.rule.Rule;
import com.networknt.rule.RuleCondition;
import com.networknt.rule.RuleEngine;
import com.networknt.rule.RuleExecutor;
import com.networknt.service.SingletonServiceFactory;
import com.networknt.utility.Constants;
import io.undertow.Undertow;
import io.undertow.UndertowOptions;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.ServerConnection;
import io.undertow.util.Headers;
import io.undertow.util.HttpString;
import io.undertow.util.Protocols;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.SubmissionPublisher;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import io.undertow.util.AttachmentKey;

/**
 * Test cases for the AccessControlHandler mimicking fine-grained auth check.
 *
 * @author Steve Hu
 *
 */
public class AccessControlHandlerTest {

    @BeforeAll
    public static void setUp() {
        RuleExecutor ruleExecutor = SingletonServiceFactory.getBean(RuleExecutor.class);
        Assertions.assertNotNull(ruleExecutor);
    }

    @Test
    public void testRoleBasedAuth() {
        // Keeps placeholder to not break existing references
    }

    @Test
    public void testMissingEndpointFailsClosed() throws Exception {
        AccessControlHandler handler = new AccessControlHandler();
        handler.setNext(exchange -> {
            exchange.putAttachment(AttachmentKey.create(Boolean.class), Boolean.TRUE);
        });

        ServerConnection connection = createDummyConnection();
        HttpServerExchange exchange = new HttpServerExchange(connection);
        exchange.setRequestMethod(new HttpString("POST"));

        Map<String, Object> auditInfo = new HashMap<>();
        auditInfo.put(Constants.ENDPOINT_STRING, "unknown@post");
        exchange.putAttachment(com.networknt.httpstring.AttachmentConstants.AUDIT_INFO, auditInfo);

        try {
            handler.handleRequest(exchange);
        } catch (IllegalStateException e) {
            // expected because DummyServerConnection does not implement getSinkChannel properly
        }

        Assertions.assertEquals(403, exchange.getStatusCode());
    }

    @Test
    public void testSkipPathPrefixes() throws Exception {
        AccessControlHandler handler = new AccessControlHandler();
        final Boolean[] called = {false};
        handler.setNext(exchange -> {
            called[0] = true;
        });

        ServerConnection connection = createDummyConnection();
        HttpServerExchange exchange = new HttpServerExchange(connection);
        exchange.setRequestMethod(new HttpString("GET"));
        exchange.setRequestPath("/health");

        Map<String, Object> auditInfo = new HashMap<>();
        auditInfo.put(Constants.ENDPOINT_STRING, "unknown@get");
        exchange.putAttachment(com.networknt.httpstring.AttachmentConstants.AUDIT_INFO, auditInfo);

        handler.handleRequest(exchange);

        // /health is in skipPathPrefixes, so the next handler must be called directly
        Assertions.assertTrue(called[0]);
    }

    @Test
    public void testEndpointHasRules() throws Exception {
        AccessControlHandler handler = new AccessControlHandler();
        final Boolean[] called = {false};
        handler.setNext(exchange -> {
            called[0] = true;
        });

        ServerConnection connection = createDummyConnection();
        HttpServerExchange exchange = new HttpServerExchange(connection);
        exchange.setRequestMethod(new HttpString("GET"));

        Map<String, Object> auditInfo = new HashMap<>();
        auditInfo.put(Constants.ENDPOINT_STRING, "dummy@get");
        exchange.putAttachment(com.networknt.httpstring.AttachmentConstants.AUDIT_INFO, auditInfo);

        try {
            handler.handleRequest(exchange);
        } catch (IllegalStateException e) {
            // Rule engine evaluates to success and attempts to continue
        }

        // If dummy rule evaluation evaluates true, then it called next
        Assertions.assertTrue(called[0]);
    }

    private ServerConnection createDummyConnection() {
        return new ServerConnection() {
            @Override public org.xnio.Pool<java.nio.ByteBuffer> getBufferPool() { return null; }
            @Override public io.undertow.connector.ByteBufferPool getByteBufferPool() {
                return new io.undertow.connector.ByteBufferPool() {
                    @Override public io.undertow.connector.PooledByteBuffer allocate() {
                        return new io.undertow.connector.PooledByteBuffer() {
                            ByteBuffer buffer = ByteBuffer.allocate(1024);
                            @Override public ByteBuffer getBuffer() { return buffer; }
                            @Override public void close() {}
                            @Override public boolean isOpen() { return true; }
                        };
                    }
                    @Override public io.undertow.connector.ByteBufferPool getArrayBackedPool() { return this; }
                    @Override public void close() {}
                    @Override public int getBufferSize() { return 1024; }
                    @Override public boolean isDirect() { return false; }
                };
            }
            @Override public org.xnio.XnioWorker getWorker() { return null; }
            @Override public org.xnio.XnioIoThread getIoThread() { return null; }
            @Override public HttpServerExchange sendOutOfBandResponse(HttpServerExchange exchange) { return null; }
            @Override public boolean isContinueResponseSupported() { return false; }
            @Override public void terminateRequestChannel(HttpServerExchange exchange) {}
            @Override public boolean isOpen() { return true; }
            @Override public boolean supportsOption(org.xnio.Option<?> option) { return false; }
            @Override public <T> T getOption(org.xnio.Option<T> option) { return null; }
            @Override public <T> T setOption(org.xnio.Option<T> option, T value) { return null; }
            @Override public void close() {}
            @Override public java.net.SocketAddress getPeerAddress() { return null; }
            @Override public <A extends java.net.SocketAddress> A getPeerAddress(Class<A> type) { return null; }
            @Override public java.net.SocketAddress getLocalAddress() { return null; }
            @Override public <A extends java.net.SocketAddress> A getLocalAddress(Class<A> type) { return null; }
            @Override public org.xnio.OptionMap getUndertowOptions() { return org.xnio.OptionMap.EMPTY; }
            @Override public int getBufferSize() { return 1024; }
            @Override public io.undertow.server.SSLSessionInfo getSslSessionInfo() { return null; }
            @Override public void setSslSessionInfo(io.undertow.server.SSLSessionInfo sessionInfo) {}
            @Override public void addCloseListener(ServerConnection.CloseListener listener) {}
            @Override protected org.xnio.StreamConnection upgradeChannel() { return null; }
            @Override protected org.xnio.conduits.ConduitStreamSinkChannel getSinkChannel() { return null; }
            @Override protected org.xnio.conduits.ConduitStreamSourceChannel getSourceChannel() { return null; }
            @Override protected org.xnio.conduits.StreamSinkConduit getSinkConduit(HttpServerExchange exchange, org.xnio.conduits.StreamSinkConduit conduit) { return null; }
            @Override protected boolean isUpgradeSupported() { return false; }
            @Override protected boolean isConnectSupported() { return false; }
            @Override protected void exchangeComplete(HttpServerExchange exchange) {}
            @Override protected void setUpgradeListener(io.undertow.server.HttpUpgradeListener listener) {}
            @Override protected void setConnectListener(io.undertow.server.HttpUpgradeListener listener) {}
            @Override protected void maxEntitySizeUpdated(HttpServerExchange exchange) {}
            @Override public String getTransportProtocol() { return "HTTP/1.1"; }
            @Override public boolean isRequestTrailerFieldsSupported() { return false; }
            @Override public org.xnio.ChannelListener.Setter<? extends org.xnio.channels.ConnectedChannel> getCloseSetter() { return null; }
        };
    }

    @Test
    void partialSkipStillChecksAccess() throws Exception {
        var handler = new AccessControlHandler();
        handler.setNext(exchange -> Assertions.fail("partial prefix skipped access control"));
        var request = new HttpServerExchange(createDummyConnection());
        request.setRequestMethod(new HttpString("GET")).setRequestPath("/health-admin");
        Map<String, Object> audit = new HashMap<>();
        audit.put(Constants.ENDPOINT_STRING, "unknown@get");
        request.putAttachment(com.networknt.httpstring.AttachmentConstants.AUDIT_INFO, audit);
        try {
            handler.handleRequest(request);
        } catch (IllegalStateException ignored) {
            // The dummy connection cannot write a response.
        }
        Assertions.assertEquals(403, request.getStatusCode());
    }

    @Test
    void unresolvedEndpointsAlwaysDenyAndResolvedEndpointsUseDefaultDecision() throws Exception {
        var config = AccessControlConfig.load();
        boolean previous = config.isDefaultDeny();
        var decisions = new ArrayList<String>();
        var handler = new AccessControlHandler() {
            @Override
            public void setExchangeStatus(HttpServerExchange exchange, String code, Object... args) {
                decisions.add(code);
            }
        };
        handler.setNext(exchange -> decisions.add("allowed"));
        try {
            for (boolean deny : new boolean[]{true, false}) {
                config.setDefaultDeny(deny);
                for (String endpoint : new String[]{null, "", "  ", "unknown@get"}) {
                    decisions.clear();
                    var request = new HttpServerExchange(createDummyConnection());
                    request.setRequestMethod(new HttpString("GET")).setRequestPath("/health-admin");
                    if (endpoint != null) {
                        Map<String, Object> audit = new HashMap<>();
                        if (!endpoint.isEmpty()) audit.put(Constants.ENDPOINT_STRING, endpoint);
                        request.putAttachment(AttachmentConstants.AUDIT_INFO, audit);
                    }
                    handler.handleRequest(request);
                    String expected = "unknown@get".equals(endpoint)
                            ? (deny ? "ERR10069" : "allowed") : "ERR10098";
                    Assertions.assertEquals(List.of(expected), decisions);
                }
            }
        } finally {
            config.setDefaultDeny(previous);
        }
    }

    @Test
    void preservesStructuredBodiesForAccessRules() {
        var handler = new AccessControlHandler();
        for (var method : List.of(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH)) {
            var request = new HttpServerExchange(createDummyConnection());
            var payload = new HashMap<String, Object>();
            handler.addBodyData(request, method, payload);
            Assertions.assertFalse(payload.containsKey("requestBody"));
            for (Object body : List.of(Map.of("id", 1), List.of(1))) {
                request.putAttachment(AttachmentConstants.REQUEST_BODY, body);
                handler.addBodyData(request, method, payload);
                Assertions.assertSame(body, payload.get("requestBody"));
            }
        }
    }

    private HttpServerExchange resolvedRequest(String method) {
        var request = new HttpServerExchange(createDummyConnection());
        request.setRequestMethod(new HttpString(method)).setRequestPath("/orders");
        Map<String, Object> audit = new HashMap<>();
        audit.put(Constants.ENDPOINT_STRING, "orders@" + method);
        request.putAttachment(AttachmentConstants.AUDIT_INFO, audit);
        return request;
    }

    private static Rule rule(String id, String path, String operator) {
        var condition = new RuleCondition();
        condition.setConditionId("check");
        condition.setPropertyPath(path);
        condition.setOperatorCode(operator);
        condition.setIndex(1);
        var rule = new Rule();
        rule.setRuleId(id);
        rule.setConditions(List.of(condition));
        rule.setConditionExpression("check");
        rule.setActions(List.of());
        return rule;
    }

    private void assertDecision(HttpServerExchange request, boolean readsBody, String expected) throws Exception {
        var rules = Map.of("role", rule("role", "auditInfo.role", "isNotNull"),
                "body", rule("body", "requestBody.type", "isNull"));
        var executor = new MultiThreadRuleExecutor(rules, new RuleEngine(rules, null)) {};
        var audit = request.getAttachment(AttachmentConstants.AUDIT_INFO);
        audit.put("role", "operator");
        executor.setEndpointRules(Map.of((String) audit.get(Constants.ENDPOINT_STRING),
                Map.of("req-acc", readsBody ? List.of("role", "body") : List.of("role"))));
        var decisions = new ArrayList<String>();
        var handler = new AccessControlHandler(executor) {
            @Override
            public void setExchangeStatus(HttpServerExchange exchange, String code, Object... args) {
                decisions.add(code);
            }
        };
        handler.setNext(exchange -> decisions.add("allowed"));
        handler.handleRequest(request);
        Assertions.assertEquals(List.of(expected), decisions);
    }

    @Test
    void proxyRequestsRequireParsingOnlyWhenRulesReadTheBody() throws Exception {
        for (String method : List.of("POST", "PUT", "patch", "DELETE")) {
            for (String type : List.of("application/json", "application/xml", "application/x-www-form-urlencoded",
                    "application/merge-patch+json", "text/plain", "")) {
                var request = resolvedRequest(method);
                if (!type.isEmpty()) request.getRequestHeaders().put(Headers.CONTENT_TYPE, type);
                request.getRequestHeaders().put(Headers.CONTENT_LENGTH, "10");
                assertDecision(request, false, "allowed");
                assertDecision(request, true, "ERR10067");
                request.putAttachment(AttachmentConstants.REQUEST_BODY, "text");
                assertDecision(request, true, "ERR10067");
                var stream = new ByteArrayInputStream(new byte[]{1});
                request.putAttachment(AttachmentConstants.REQUEST_BODY, stream);
                assertDecision(request, false, "allowed");
                assertDecision(request, true, "ERR10067");
                Assertions.assertEquals(1, stream.available());
            }
        }
    }

    @Test
    void bufferedProxyDataIsPreservedWithoutALengthHeader() throws Exception {
        var request = resolvedRequest("POST");
        try (var buffer = request.getConnection().getByteBufferPool().allocate()) {
            buffer.getBuffer().put((byte) 1).flip();
            request.putAttachment(AttachmentConstants.BUFFERED_REQUEST_DATA_KEY,
                    new io.undertow.connector.PooledByteBuffer[]{buffer});
            assertDecision(request, false, "allowed");
            assertDecision(request, true, "ERR10067");
            Assertions.assertEquals(1, buffer.getBuffer().remaining());
        }
    }

    @Test
    void deleteRulesSeeParsedFields() throws Exception {
        var request = resolvedRequest("DELETE");
        request.putAttachment(AttachmentConstants.REQUEST_BODY, Map.of("type", "wire"));
        assertDecision(request, true, "ERR10067");
        request.putAttachment(AttachmentConstants.REQUEST_BODY, Map.of("id", 1));
        assertDecision(request, true, "allowed");
    }

    @Test
    void emptyRequestsCanSatisfyNullConditions() throws Exception {
        var request = resolvedRequest("POST");
        request.setProtocol(Protocols.HTTP_2_0);
        request.getRequestHeaders().put(Headers.CONTENT_LENGTH, "0");
        assertDecision(request, true, "allowed");
        request.putAttachment(AttachmentConstants.REQUEST_BODY, new ByteArrayInputStream(new byte[0]));
        assertDecision(request, true, "allowed");
        request.getRequestHeaders().remove(Headers.CONTENT_LENGTH);
        assertDecision(request, true, "allowed");
        request.putAttachment(AttachmentConstants.REQUEST_BODY, "");
        assertDecision(request, true, "allowed");
        request.removeAttachment(AttachmentConstants.REQUEST_BODY);
        io.undertow.server.Connectors.terminateRequest(request);
        assertDecision(request, true, "allowed");
    }

    @Test
    void unknownLengthStreamsAreProbedOnlyForBodyRules() throws Exception {
        var request = resolvedRequest("POST");
        request.getRequestHeaders().put(Headers.TRANSFER_ENCODING, "chunked");
        var stream = new ByteArrayInputStream(new byte[]{1, 2});
        request.putAttachment(AttachmentConstants.REQUEST_BODY, stream);
        assertDecision(request, false, "allowed");
        Assertions.assertEquals(2, stream.available());
        assertDecision(request, true, "ERR10067");
        Assertions.assertEquals(2, stream.available());
    }

    private AccessControlHandler bodyRuleHandler() {
        var rules = Map.of("body", rule("body", "requestBody.type", "isNull"));
        var executor = new MultiThreadRuleExecutor(rules, new RuleEngine(rules, null)) {};
        executor.setEndpointRules(Map.of("orders@post", Map.of("req-acc", List.of("body"))));
        var handler = new AccessControlHandler(executor);
        handler.setNext(exchange -> exchange.getResponseSender().send("allowed"));
        return handler;
    }

    @Test
    void stalledChunkedRequestsTimeOutAndPendingContinueIsDeniedImmediately() throws Exception {
        var handler = bodyRuleHandler();
        var server = Undertow.builder().addHttpListener(0, "127.0.0.1")
                .setIoThreads(1).setWorkerThreads(2)
                .setHandler(exchange -> {
                    exchange.putAttachment(AttachmentConstants.AUDIT_INFO,
                            new HashMap<>(Map.of(Constants.ENDPOINT_STRING, "orders@post")));
                    handler.handleRequest(exchange);
                }).build();
        server.start();
        try {
            int port = ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort();
            for (boolean expectContinue : new boolean[]{true, false}) {
                try (var socket = new Socket("127.0.0.1", port)) {
                    socket.setSoTimeout(expectContinue ? 2500 : 10000);
                    String headers = "POST /orders HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: chunked\r\n"
                            + (expectContinue ? "Expect: 100-continue\r\n" : "") + "\r\n";
                    socket.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII));
                    var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                    String status = reader.readLine();
                    Assertions.assertNotNull(status);
                    Assertions.assertTrue(status.startsWith("HTTP/1.1 403"), status);
                }
            }
        } finally {
            server.stop();
        }
    }

    @Test
    void ordinaryDenialsReleaseWorkerBeforeAttachedUploadEnds() throws Exception {
        var rules = Map.of("role", rule("role", "auditInfo.role", "isNotNull"));
        var executor = new MultiThreadRuleExecutor(rules, new RuleEngine(rules, null)) {};
        executor.setEndpointRules(Map.of("/role", Map.of("req-acc", List.of("role"))));
        var body = new BodyHandler();
        body.setNext(new AccessControlHandler(executor));
        var server = Undertow.builder().addHttpListener(0, "127.0.0.1")
                .setIoThreads(1).setWorkerThreads(1)
                .setHandler(exchange -> {
                    String path = exchange.getRequestPath();
                    if (!path.equals("/unresolved")) {
                        exchange.putAttachment(AttachmentConstants.AUDIT_INFO,
                                new HashMap<>(Map.of(Constants.ENDPOINT_STRING, path)));
                    }
                    body.handleRequest(exchange);
                }).build();
        var config = AccessControlConfig.load();
        boolean previous = config.isDefaultDeny();
        server.start();
        try {
            config.setDefaultDeny(true);
            int port = ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort();
            var codes = Map.of("/role", "ERR10067", "/missing", "ERR10069",
                    "/unresolved", "ERR10098", "/a/../b", "ERR10099");
            for (String path : codes.keySet()) {
                try (var socket = new Socket("127.0.0.1", port)) {
                    socket.setSoTimeout(3000);
                    String headers = "POST " + path + " HTTP/1.1\r\nHost: localhost\r\n"
                            + "Content-Type: application/xml\r\nTransfer-Encoding: chunked\r\n\r\n";
                    socket.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII));
                    var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                    String status = reader.readLine();
                    Assertions.assertNotNull(status, path);
                    Assertions.assertTrue(status.startsWith(path.contains("..") ? "HTTP/1.1 400" : "HTTP/1.1 403"), status);
                    server.getWorker().submit(() -> {}).get(2, TimeUnit.SECONDS);
                    Assertions.assertTrue(reader.lines().anyMatch(line -> line.contains(codes.get(path))), path);
                }
            }
        } finally {
            config.setDefaultDeny(previous);
            server.stop();
        }
    }

    @Test
    void attachedStreamProbeTimesOutWithoutWaitingForTheServerTimeout() throws Exception {
        var body = new BodyHandler();
        body.setNext(bodyRuleHandler());
        var server = Undertow.builder().addHttpListener(0, "127.0.0.1")
                .setIoThreads(1).setWorkerThreads(2)
                .setHandler(exchange -> {
                    exchange.putAttachment(AttachmentConstants.AUDIT_INFO,
                            new HashMap<>(Map.of(Constants.ENDPOINT_STRING, "orders@post")));
                    body.handleRequest(exchange);
                }).build();
        server.start();
        try {
            int port = ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort();
            for (String data : List.of("0\r\n\r\n", "1\r\nx\r\n0\r\n\r\n", "1\r\nx\r\n", "")) {
                try (var socket = new Socket("127.0.0.1", port)) {
                    socket.setSoTimeout(10000);
                    String headers = "POST /orders HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/xml\r\n"
                            + "Transfer-Encoding: chunked\r\n\r\n";
                    socket.getOutputStream().write((headers + data).getBytes(StandardCharsets.US_ASCII));
                    var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                    String status = reader.readLine();
                    Assertions.assertNotNull(status);
                    Assertions.assertTrue(status.startsWith(data.startsWith("0") ? "HTTP/1.1 200" : "HTTP/1.1 403"), status);
                }
            }
        } finally {
            server.stop();
        }
    }

    @Test
    void http2ReturnsForbiddenForAttachedRawUploads() throws Exception {
        var committed = new CountDownLatch(1);
        var body = new BodyHandler();
        body.setNext(bodyRuleHandler());
        var server = Undertow.builder().addHttpListener(0, "127.0.0.1")
                .setServerOption(UndertowOptions.ENABLE_HTTP2, true)
                .setIoThreads(1).setWorkerThreads(1)
                .setHandler(exchange -> {
                    if (exchange.getRequestMethod().equalToString("GET")) {
                        exchange.getResponseSender().send("upgrade");
                        return;
                    }
                    if (exchange.getRequestHeaders().contains("X-Stalled")) {
                        exchange.addResponseCommitListener(ex -> committed.countDown());
                    }
                    exchange.putAttachment(AttachmentConstants.AUDIT_INFO,
                            new HashMap<>(Map.of(Constants.ENDPOINT_STRING, "orders@post")));
                    body.handleRequest(exchange);
                }).build();
        server.start();
        try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).build()) {
            int port = ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort();
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/orders"))
                    .timeout(Duration.ofSeconds(10));
            var response = client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
            Assertions.assertEquals(HttpClient.Version.HTTP_2, response.version());
            request.header("Content-Type", "application/xml");
            for (var upload : List.of(HttpRequest.BodyPublishers.ofString("<order/>"),
                    HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(new byte[]{1})))) {
                response = client.send(request.POST(upload).build(), HttpResponse.BodyHandlers.ofString());
                Assertions.assertEquals(HttpClient.Version.HTTP_2, response.version());
                Assertions.assertEquals(403, response.statusCode());
                Assertions.assertTrue(response.body().contains("ERR10067"));
            }
            // Exceed the initial HTTP/2 connection window to catch unread DATA on denied streams.
            for (int i = 0; i < 12; i++) {
                response = client.send(request.POST(HttpRequest.BodyPublishers.ofByteArray(new byte[8192])).build(),
                        HttpResponse.BodyHandlers.ofString());
                Assertions.assertEquals(HttpClient.Version.HTTP_2, response.version());
                Assertions.assertEquals(403, response.statusCode());
            }
            try (var pending = new SubmissionPublisher<ByteBuffer>()) {
                var upload = HttpRequest.BodyPublishers.fromPublisher(pending);
                var result = client.sendAsync(request.header("X-Stalled", "true").POST(upload).build(),
                        HttpResponse.BodyHandlers.ofString());
                // HttpClient waits for its publisher to finish even after receiving END_STREAM.
                Assertions.assertTrue(committed.await(8, TimeUnit.SECONDS));
                // The only worker must be free before the client finishes its upload.
                server.getWorker().submit(() -> {}).get(2, TimeUnit.SECONDS);
                pending.close();
                response = result.get(3, TimeUnit.SECONDS);
                Assertions.assertEquals(HttpClient.Version.HTTP_2, response.version());
                Assertions.assertEquals(403, response.statusCode());
                Assertions.assertTrue(response.body().contains("ERR10067"));
            }
        } finally {
            server.stop();
        }
    }

    @Test
    void http2WaitsForEndOfStreamWhenLengthIsUnknown() throws Exception {
        var handler = bodyRuleHandler();
        var headersReceived = new CountDownLatch(1);
        var server = Undertow.builder().addHttpListener(0, "127.0.0.1")
                .setServerOption(UndertowOptions.ENABLE_HTTP2, true)
                .setIoThreads(1).setWorkerThreads(2)
                .setHandler(exchange -> {
                    if (exchange.getRequestMethod().equalToString("GET")) {
                        exchange.getResponseSender().send("upgrade");
                        return;
                    }
                    if (exchange.getRequestContentLength() < 0 && !exchange.isRequestComplete()) {
                        headersReceived.countDown();
                    }
                    exchange.putAttachment(AttachmentConstants.AUDIT_INFO, new HashMap<>(Map.of(Constants.ENDPOINT_STRING, "orders@post")));
                    handler.handleRequest(exchange);
                }).build();
        server.start();
        try (var client = HttpClient.newHttpClient()) {
            int port = ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort();
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/orders"))
                    .timeout(Duration.ofSeconds(8));
            var response = client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
            Assertions.assertEquals(HttpClient.Version.HTTP_2, response.version());
            var empty = HttpRequest.BodyPublishers.ofInputStream(() -> {
                try {
                    if (!headersReceived.await(4, TimeUnit.SECONDS)) throw new AssertionError("Expected open HTTP/2 stream");
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                return new ByteArrayInputStream(new byte[0]);
            });
            response = client.send(request.POST(empty).build(), HttpResponse.BodyHandlers.ofString());
            Assertions.assertEquals("allowed", response.body());
            var data = HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(new byte[]{1}));
            response = client.send(request.POST(data).build(), HttpResponse.BodyHandlers.ofString());
            Assertions.assertEquals(403, response.statusCode());
        } finally {
            server.stop();
        }
    }

    @Test
    void normalizesMethodsAndPreservesDefaultAllowForValidRequests() throws Exception {
        var config = AccessControlConfig.load();
        boolean previous = config.isDefaultDeny();
        var decisions = new ArrayList<String>();
        var handler = new AccessControlHandler() {
            @Override
            public void setExchangeStatus(HttpServerExchange exchange, String code, Object... args) {
                decisions.add(code);
            }
        };
        handler.setNext(exchange -> decisions.add("allowed"));
        try {
            config.setDefaultDeny(false);
            var get = resolvedRequest("get");
            var payload = new HashMap<String, Object>();
            handler.populateRuleEnginePayload(get, Map.of(), payload);
            Assertions.assertEquals("GET", payload.get("method"));
            handler.handleRequest(get);
            var empty = resolvedRequest("POST");
            empty.getRequestHeaders().put(Headers.CONTENT_LENGTH, "0");
            handler.handleRequest(empty);
            for (Object body : List.of(Map.of("id", 1), List.of(1))) {
                var parsed = resolvedRequest("patch");
                parsed.getRequestHeaders().put(Headers.CONTENT_LENGTH, "10");
                parsed.putAttachment(AttachmentConstants.REQUEST_BODY, body);
                handler.handleRequest(parsed);
            }
            handler.handleRequest(resolvedRequest("UNKNOWN"));
            Assertions.assertEquals(List.of("allowed", "allowed", "allowed", "allowed", "ERR10067"), decisions);
        } finally {
            config.setDefaultDeny(previous);
        }
    }

    @Test
    void logValuePreservesDecodedQuestionMarkAndFiltersControls() {
        Assertions.assertEquals("/orders?a_b", AccessControlHandler.safeLogValue("/orders?a\nb"));
        Assertions.assertEquals(512, AccessControlHandler.safeLogValue("x".repeat(513)).length());
    }

    @Test
    void rejectsDotSegmentsBeforeSkipping() throws Exception {
        var rejected = new java.util.ArrayList<String>();
        var handler = new AccessControlHandler() {
            @Override
            public void setExchangeStatus(io.undertow.server.HttpServerExchange request, String code, Object... args) {
                rejected.add(code);
            }
        };
        handler.setNext(exchange -> Assertions.fail("Unexpected skip"));
        var config = com.networknt.access.AccessControlConfig.load();
        var saved = config.getSkipPathPrefixes();
        config.setSkipPathPrefixes(java.util.List.of("/health"));
        try {
            for (boolean raw : new boolean[]{false, true}) {
                var request = new io.undertow.server.HttpServerExchange(null);
                request.setRequestMethod(io.undertow.util.Methods.GET);
                request.setRequestPath(raw ? "/health/ok" : "/health/../other");
                request.setRequestURI(raw ? "/health/%2e%2e/other" : "/health/ok");
                handler.handleRequest(request);
            }
            Assertions.assertEquals(java.util.List.of("ERR10099", "ERR10099"), rejected);
        } finally {
            config.setSkipPathPrefixes(saved);
        }
    }
}
