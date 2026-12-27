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
import com.networknt.http.HttpMethod;
import com.networknt.httpstring.AttachmentConstants;
import com.networknt.rule.RuleExecutor;
import com.networknt.service.SingletonServiceFactory;
import com.networknt.utility.Constants;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.ServerConnection;
import io.undertow.util.Headers;
import io.undertow.util.HttpString;
import io.undertow.util.Protocols;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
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

    @Test
    void deniesUnavailableBodiesBeforeBuildingRulePayload() throws Exception {
        var decisions = new ArrayList<String>();
        var handler = new AccessControlHandler() {
            @Override
            protected void populateRuleEnginePayload(HttpServerExchange exchange, Map<String, Object> audit,
                                                     Map<String, Object> payload) {
                Assertions.fail("Unavailable body reached rule payload construction");
            }

            @Override
            public void setExchangeStatus(HttpServerExchange exchange, String code, Object... args) {
                decisions.add(code);
            }
        };
        handler.setNext(exchange -> Assertions.fail("Unexpected allow"));
        for (String method : List.of("POST", "PUT", "PATCH", "post")) {
            decisions.clear();
            var text = resolvedRequest(method);
            text.putAttachment(AttachmentConstants.REQUEST_BODY, "text");
            handler.handleRequest(text);
            var stream = new ByteArrayInputStream(new byte[]{1});
            var xml = resolvedRequest(method);
            xml.putAttachment(AttachmentConstants.REQUEST_BODY, stream);
            handler.handleRequest(xml);
            Assertions.assertEquals(1, stream.available());

            var fixed = resolvedRequest(method);
            fixed.getRequestHeaders().put(Headers.CONTENT_LENGTH, "10");
            handler.handleRequest(fixed);
            var chunked = resolvedRequest(method);
            chunked.getRequestHeaders().put(Headers.TRANSFER_ENCODING, "chunked");
            handler.handleRequest(chunked);
            var http2 = resolvedRequest(method);
            http2.setProtocol(Protocols.HTTP_2_0);
            handler.handleRequest(http2);
            Assertions.assertEquals(java.util.Collections.nCopies(5, "ERR10067"), decisions);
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
