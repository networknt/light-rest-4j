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

import com.networknt.expect100continue.Expect100ContinueHandler;
import com.networknt.handler.RequestInterceptorInjectionHandler;
import com.networknt.httpstring.AttachmentConstants;
import io.undertow.Undertow;
import io.undertow.server.HttpHandler;
import io.undertow.server.handlers.proxy.LoadBalancingProxyClient;
import io.undertow.server.handlers.proxy.ProxyHandler;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GatewayAccessTest {
    private final AtomicInteger hits = new AtomicInteger();
    private final AtomicBoolean parsed = new AtomicBoolean();

    @Test
    void gatewayPreservesJsonAndRequiresInjectionOnlyForBodyRules() throws Exception {
        var backend = listen(exchange -> exchange.getRequestReceiver().receiveFullBytes((ex, data) -> {
            hits.incrementAndGet();
            ex.getResponseSender().send(ByteBuffer.wrap(data));
        }));
        try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            var proxy = new LoadBalancingProxyClient().addHost(address(backend));
            var access = new AccessControlHandler();
            access.setNext(ProxyHandler.builder().setProxyClient(proxy).build());
            var injection = new RequestInterceptorInjectionHandler();
            injection.setNext(exchange -> {
                parsed.set(exchange.getAttachment(AttachmentConstants.REQUEST_BODY) instanceof Map);
                access.handleRequest(exchange);
            });
            var api = new OpenApiHandler();
            var expect = new Expect100ContinueHandler();
            expect.setNext(injection);
            api.setNext(expect);
            var gateway = listen(exchange -> {
                // Supply a synthetic audit role without requiring a token provider.
                Map<String, Object> audit = new HashMap<>();
                if (exchange.getRequestHeaders().contains("X-Test-Role")) audit.put("role", "operator");
                exchange.putAttachment(AttachmentConstants.AUDIT_INFO, audit);
                api.handleRequest(exchange);
            });
            try {
                String json = "{ \"id\": 42 }";
                for (String prefix : new String[]{"/plain", "/injected"}) {
                    var base = address(gateway).resolve(prefix + "/");
                    boolean injected = prefix.equals("/injected");
                    post(client, base.resolve("role"), json, true, injected, 200);
                    post(client, base.resolve("role"), json, false, injected, 403);
                    post(client, base.resolve("body"), json, true, injected, injected ? 200 : 403);
                    post(client, base.resolve("body"), "{\"blocked\":true}", true, injected, 403);
                }
                URI body = address(gateway).resolve("/injected/body");
                send(client, body, "POST", json, true, true, true, 200);
                send(client, body, "POST", "{\"blocked\":true}", true, true, true, 403);
                // The built-in injector does not parse DELETE even on a listed path.
                send(client, body, "DELETE", json, true, false, false, 403);
            } finally {
                gateway.stop();
            }
        } finally {
            backend.stop();
        }
    }

    private void post(HttpClient client, URI uri, String json, boolean role, boolean injected, int expected) throws Exception {
        send(client, uri, "POST", json, role, injected, false, expected);
    }

    private void send(HttpClient client, URI uri, String method, String json, boolean role,
                      boolean injected, boolean expectContinue, int expected) throws Exception {
        int before = hits.get();
        parsed.set(!injected);
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8))
                .expectContinue(expectContinue).header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(json));
        if (role) request.header("X-Test-Role", "operator");
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), uri.toString());
        assertEquals(injected, parsed.get(), uri.toString());
        assertEquals(before + (expected == 200 ? 1 : 0), hits.get(), uri.toString());
        if (expected == 200) assertEquals(json, response.body());
    }

    private static Undertow listen(HttpHandler handler) {
        var server = Undertow.builder().addHttpListener(0, "127.0.0.1")
                .setIoThreads(1).setWorkerThreads(4).setHandler(handler).build();
        server.start();
        return server;
    }

    private static URI address(Undertow server) {
        int port = ((InetSocketAddress) server.getListenerInfo().get(0).getAddress()).getPort();
        return URI.create("http://127.0.0.1:" + port);
    }
}
