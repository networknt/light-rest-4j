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

import com.networknt.security.UnifiedSecurityConfig;
import com.networknt.handler.RequestPathValidator;
import com.networknt.access.AccessControlConfig;
import com.networknt.config.JsonMapper;
import com.networknt.handler.Handler;
import com.networknt.handler.MiddlewareHandler;
import com.networknt.http.HttpMethod;
import com.networknt.httpstring.AttachmentConstants;
import com.networknt.oas.model.Parameter;
import com.networknt.openapi.parameter.EffectiveParameters;
import com.networknt.openapi.parameter.PathParameterStyle;
import com.networknt.rule.Rule;
import com.networknt.rule.RuleAssignment;
import com.networknt.rule.RuleCondition;
import com.networknt.rule.RuleConstants;
import com.networknt.rule.RuleExecutor;
import com.networknt.rule.RuleOperator;
import com.networknt.service.SingletonServiceFactory;
import com.networknt.utility.ConfigUtils;
import com.networknt.utility.Constants;
import io.undertow.Handlers;
import io.undertow.io.UndertowInputStream;
import io.undertow.server.Connectors;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.protocol.http.HttpContinue;
import io.undertow.util.HeaderMap;
import io.undertow.util.Headers;
import io.undertow.util.PathTemplateMatch;
import io.undertow.util.Protocols;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xnio.IoUtils;
import org.xnio.channels.Channels;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * This is a business middleware handler that should be put after the technical middleware handlers in the request/response chain. It handles
 * fine-grained authorization on the business domain. In the request chain, it will check a list of conditions (rule-based authorization) at
 * the endpoint level. In the response chain, a list of rules/conditions will be checked to filter the response to remove some rows and/or
 * some columns.
 * <p>
 * This handler is depending on the yaml-rule from light-4j of networknt and all rules for the service will be loaded during the startup time
 * with a startup hook and this handler will use the cached rules and data to do local calculation for the best performance.
 *
 * @author Steve Hu
 */
public class AccessControlHandler implements MiddlewareHandler {
    static final Logger logger = LoggerFactory.getLogger(AccessControlHandler.class);
    static final String REQUEST_PATH_DENIED = "ERR10098";
    static final String ACCESS_CONTROL_ERROR = "ERR10067";
    static final String ACCESS_CONTROL_MISSING = "ERR10069";
    static final String STARTUP_HOOK_NOT_LOADED = "ERR11019";
    static final String REQUEST_ACCESS = "req-acc";
    static final String PERMISSION = "permission";
    static final String RULE_ID = "ruleId";
    private static final int BODY_PROBE_TIMEOUT_SECONDS = 5;
    private volatile HttpHandler next;
    private final RuleExecutor ruleExecutor;

    public AccessControlHandler() {
        this(loadRuleExecutor());
    }

    private static RuleExecutor loadRuleExecutor() {
        AccessControlConfig.load();
        return SingletonServiceFactory.getBean(RuleExecutor.class);
    }

    AccessControlHandler(RuleExecutor executor) {
        ruleExecutor = executor;
        if (ruleExecutor == null) {
            logger.error("RuleExecutor is not found in the service factory. Please check your configuration.");
            throw new RuntimeException("RuleExecutor is not found in the service factory.");
        }
        if (logger.isInfoEnabled())
            logger.info("AccessControlHandler is loaded.");
    }

    @Override
    @SuppressWarnings("unchecked")
    public void handleRequest(final HttpServerExchange exchange) throws Exception {
        if (RequestPathValidator.hasDotSegment(exchange)) {
            sendDenial(exchange, RequestPathValidator.AMBIGUOUS_REQUEST_PATH);
            return;
        }
        AccessControlConfig config = AccessControlConfig.load();
        if (logger.isDebugEnabled()) logger.debug("AccessControlHandler.handleRequest starts.");
        String reqPath = exchange.getRequestPath();
        // if request path is in the skipPathPrefixes in the config, call the next handler directly to skip the security check.
        if (reqPath != null && config.getSkipPathPrefixes() != null && config.getSkipPathPrefixes().stream()
                .anyMatch(prefix -> UnifiedSecurityConfig.matchesPathPrefix(reqPath, prefix))) {
            if(logger.isTraceEnabled()) logger.trace("Skip request path base on skipPathPrefixes for {}", reqPath);
            if (logger.isDebugEnabled()) logger.debug("AccessControlHandler.handleRequest ends with path skipped.");
            Handler.next(exchange, next);
            return;
        }

        Map<String, Object> auditInfo = exchange.getAttachment(AttachmentConstants.AUDIT_INFO);

        Object value = auditInfo == null ? null : auditInfo.get("endpoint");
        if (!(value instanceof String endpoint) || endpoint.isBlank()) {
            logger.error("Access denied: cannot resolve endpoint for {} {}",
                    safeLogValue(String.valueOf(exchange.getRequestMethod())), safeLogValue(reqPath));
            sendDenial(exchange, REQUEST_PATH_DENIED);
            return;
        }

        if (resolveMethod(exchange) == null) {
            deny(exchange, endpoint, "unsupported method");
            return;
        }

        if (hasConflictingRouteValues(exchange, auditInfo)) {
            deny(exchange, endpoint, "conflicting route parameter values");
            return;
        }

        RulePayload payload = new RulePayload();
        populateRuleEnginePayload(exchange, auditInfo, payload);
        boolean parsed = payload.hasStructuredBody();
        var assignments = ruleExecutor.getEndpointRules();
        var rules = ruleExecutor.getRules();
        var engine = ruleExecutor.getRuleEngine();
        Map<String, Object> result = ruleExecutor.executeRules(endpoint, REQUEST_ACCESS, payload);
        if (result == null && config.isDefaultDeny()) {
            logger.error("Access control rule is missing and default deny is true for endpoint {}", endpoint);
            sendDenial(exchange, ACCESS_CONTROL_MISSING, endpoint);
        } else if (result != null && !Boolean.TRUE.equals(result.get(RuleConstants.RESULT))) {
            logger.error(JsonMapper.toJson(result));
            sendDenial(exchange, ACCESS_CONTROL_ERROR, endpoint);
        } else if (payload.invalidRuleLookup || (result != null && payload.unsupportedComparison(endpoint, assignments, rules))) {
            deny(exchange, endpoint, "unsupported access rule lookup on the request payload or path parameters");
        } else if (result != null && (engine != ruleExecutor.getRuleEngine() || rules != ruleExecutor.getRules()
                || assignments != ruleExecutor.getEndpointRules())) {
            // A reload may have changed the rules between inspection and execution.
            deny(exchange, endpoint, "access rules changed during evaluation");
        } else if (payload.bodyRead && !parsed) {
            // A missing property can satisfy a negative condition. Verify absence before forwarding.
            forwardOnlyIfEmpty(exchange, endpoint);
        } else {
            next(exchange);
        }
    }

    private static HttpMethod resolveMethod(HttpServerExchange exchange) {
        return HttpMethod.resolve(exchange.getRequestMethod().toString().toUpperCase(Locale.ROOT));
    }

    // yaml-rule invokes public getters reflectively. Keep the parsed items available for
    // membership tests and reject positional reads that would change the old wire value.
    public static final class PathArray extends ArrayDeque<Object> {
        private final RulePayload payload;
        private final boolean positional;
        private final boolean label;
        private final char separator;

        private PathArray(List<?> items, RulePayload payload, Parameter parameter) {
            super(items);
            this.payload = payload;
            var style = parameter == null ? null : PathParameterStyle.of(parameter.getStyle());
            label = style == PathParameterStyle.LABEL;
            positional = style == PathParameterStyle.MATRIX || (style == PathParameterStyle.SIMPLE && size() == 1);
            if (parameter != null && parameter.isExplode() && label) {
                separator = '.';
            } else if (style == PathParameterStyle.MATRIX && parameter.isExplode()) {
                separator = ';';
            } else {
                separator = ',';
            }
        }

        @Override
        public Object getFirst() {
            if (!positional) payload.invalidRuleLookup = true;
            return super.getFirst();
        }

        @Override
        public Object getLast() {
            if (!positional) payload.invalidRuleLookup = true;
            return super.getLast();
        }

        @Override
        public String toString() {
            // yaml-rule implements emptiness checks on the string representation.
            return isEmpty() ? "" : super.toString();
        }

        private boolean hasUnsafeOperand(RuleCondition condition) {
            if (condition.getConditionValues() == null || condition.getConditionValues().isEmpty()) return true;
            for (var operand : condition.getConditionValues()) {
                String text = operand.getConditionValue();
                if (operand.isExpression() || text == null || text.indexOf(separator) >= 0
                        || (label && text.startsWith("."))) return true;
            }
            return false;
        }
    }

    // yaml-rule resolves property paths with Map.get. Observe the actual parallel evaluations
    // so a config reload cannot change the assigned rules between inspection and execution.
    private static final class RulePayload extends HashMap<String, Object> {
        private volatile boolean bodyRead;
        private volatile boolean invalidRuleLookup;

        // Inspect the assigned conditions, since logging and rule evaluation both call toString().
        private boolean unsupportedComparison(String endpoint, Map<String, Object> assignments, Map<String, Rule> rules) {
            if (assignments == null || rules == null) return true;
            Object assignment = endpointAssignment(endpoint, assignments);
            if (!(assignment instanceof Map<?, ?> config) || !(config.get(REQUEST_ACCESS) instanceof List<?> ids)) {
                return true;
            }
            for (Object id : ids) {
                Rule rule = rules.get(RuleAssignment.ruleId(id));
                if (rule == null) return true;
                if (rule.getConditions() == null) continue;
                for (RuleCondition condition : rule.getConditions()) {
                    if (unsupportedComparison(condition)) return true;
                }
            }
            return false;
        }

        // Match the executor's exact path and case-insensitive method fallback.
        private static Object endpointAssignment(String endpoint, Map<String, Object> assignments) {
            if (assignments.containsKey(endpoint)) return assignments.get(endpoint);
            int separator = endpoint.lastIndexOf(ConfigUtils.DELIMITOR);
            if (separator < 0) return null;
            String prefix = endpoint.substring(0, separator + 1);
            for (var entry : assignments.entrySet()) {
                String key = entry.getKey();
                if (key != null && key.startsWith(prefix) && key.equalsIgnoreCase(endpoint)) return entry.getValue();
            }
            return null;
        }

        private boolean unsupportedComparison(RuleCondition condition) {
            String path = condition.getPropertyPath();
            Object value = this;
            if (path != null && !path.isEmpty()) {
                if (!path.startsWith("pathParameters") || !(super.get("pathParameters") instanceof Map<?, ?> parameters)) {
                    return false;
                }
                // Match yaml-rule's splitting, including its treatment of trailing dots.
                String[] parts = path.split("\\.");
                if (!"pathParameters".equals(parts[0]) || parts.length > 2) return false;
                if (parts.length == 2) {
                    value = parameters.get(parts[1]);
                    if (!(value instanceof PathArray || value instanceof PathObject)) return false;
                } else if (parameters.values().stream().noneMatch(v -> v instanceof PathArray || v instanceof PathObject)) {
                    return false;
                }
            }
            try {
                return switch (RuleOperator.fromString(condition.getOperatorCode())) {
                    case IS_NULL, IS_NOT_NULL -> false;
                    case IS_EMPTY, IS_NOT_EMPTY, IS_BLANK, IS_NOT_BLANK -> value == this;
                    case CONTAINS_ANY, CONTAINS_ALL, CONTAINS_NONE ->
                            !(value instanceof PathArray array) || array.hasUnsafeOperand(condition);
                    default -> true;
                };
            } catch (IllegalArgumentException e) {
                return true;
            }
        }

        private final class PathObject extends HashMap<Object, Object> {
            private final Set<String> declared;

            PathObject(Map<?, ?> fields, Parameter parameter) {
                super(fields);
                var schema = parameter == null ? null : parameter.getSchema();
                declared = schema == null || schema.getProperties() == null ? Set.of() : schema.getProperties().keySet();
            }

            @Override
            public String toString() {
                return isEmpty() ? "" : "[path object redacted]";
            }

            @Override
            public Object get(Object key) {
                return getOrDefault(key, null);
            }

            @Override
            public Object getOrDefault(Object key, Object fallback) {
                // Only the schema can establish that First or Last is an actual object field.
                if (key instanceof String field && ("First".equalsIgnoreCase(field) || "Last".equalsIgnoreCase(field))
                        && !declared.contains(field)) {
                    invalidRuleLookup = true;
                }
                return super.getOrDefault(key, fallback);
            }
        }

        // yaml-rule includes the payload string in lookup errors, for example First on an empty deque.
        @Override
        public String toString() {
            return "[access control payload redacted]";
        }

        private void recordRead(Object key) {
            if ("requestBody".equals(key)) bodyRead = true;
        }

        @Override
        public Object get(Object key) {
            recordRead(key);
            return super.get(key);
        }

        @Override
        public Object getOrDefault(Object key, Object fallback) {
            recordRead(key);
            return super.getOrDefault(key, fallback);
        }

        @Override
        public boolean containsKey(Object key) {
            recordRead(key);
            return super.containsKey(key);
        }

        boolean hasStructuredBody() {
            Object body = super.get("requestBody");
            return body instanceof Map<?, ?> || body instanceof List<?>;
        }
    }

    private void forwardOnlyIfEmpty(HttpServerExchange exchange, String endpoint) throws Exception {
        Object body = exchange.getAttachment(AttachmentConstants.REQUEST_BODY);
        long length = exchange.getRequestContentLength();
        if (body == null) body = exchange.getAttachment(AttachmentConstants.REQUEST_BODY_STRING);
        if (length == 0 || (body instanceof String text && text.isEmpty())) {
            next(exchange);
        } else if (length > 0 || (body != null && !(body instanceof InputStream))) {
            deny(exchange, endpoint, body == null ? "missing parsed body" : "raw body");
        } else if (hasBufferedContent(exchange)) {
            deny(exchange, endpoint, "unparsed buffered body");
        } else if (body == null && !exchange.getRequestHeaders().contains(Headers.TRANSFER_ENCODING)
                && !Protocols.HTTP_2_0.equals(exchange.getProtocol())) {
            next(exchange);
        } else if (HttpContinue.requiresContinueResponse(exchange)) {
            deny(exchange, endpoint, "body pending 100 Continue");
        } else if (exchange.isInIoThread()) {
            exchange.dispatch(ex -> forwardOnlyIfEmpty(ex, endpoint));
        } else {
            // An HTTP/2 stream can end with an empty DATA frame. Probe only after
            // a body lookup and bound the wait for data or EOF on the request channel.
            boolean empty;
            try {
                if (body instanceof ByteArrayInputStream bytes) {
                    empty = bytes.available() == 0;
                } else if (body != null && !(body instanceof UndertowInputStream)) {
                    // A custom InputStream has no bounded read contract.
                    empty = false;
                } else if (body instanceof UndertowInputStream stream && stream.available() > 0) {
                    // Check Undertow's private buffer before probing the underlying channel.
                    empty = false;
                } else if (exchange.isRequestComplete()) {
                    empty = true;
                } else {
                    // BodyHandler has already claimed the channel for its blocking input stream.
                    var channel = body == null ? exchange.getRequestChannel() : Connectors.getExistingRequestChannel(exchange);
                    if (channel == null) {
                        deny(exchange, endpoint, "request channel unavailable");
                        return;
                    }
                    int read = Channels.readBlocking(channel, ByteBuffer.allocate(1),
                            BODY_PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    if (read == 0) {
                        deny(exchange, endpoint, "body read timed out");
                        return;
                    }
                    empty = read == -1;
                    if (empty && body == null) Connectors.resetRequestChannel(exchange);
                }
            } catch (IOException e) {
                deny(exchange, endpoint, "body read failed");
                return;
            }
            if (empty) next(exchange);
            else deny(exchange, endpoint, body == null ? "missing parsed body" : "raw stream");
        }
    }

    private static boolean hasBufferedContent(HttpServerExchange exchange) {
        var buffers = exchange.getAttachment(AttachmentConstants.BUFFERED_REQUEST_DATA_KEY);
        if (buffers != null) {
            for (var buffer : buffers) {
                if (buffer != null && buffer.isOpen() && buffer.getBuffer().hasRemaining()) return true;
            }
        }
        return false;
    }

    private void deny(HttpServerExchange exchange, String endpoint, String reason) {
        logger.warn("Access denied: {} method={} contentType={}", reason,
                safeLogValue(String.valueOf(exchange.getRequestMethod())),
                safeLogValue(exchange.getRequestHeaders().getFirst(Headers.CONTENT_TYPE)));
        sendDenial(exchange, ACCESS_CONTROL_ERROR, endpoint);
    }

    private void sendDenial(HttpServerExchange exchange, String code, Object... args) {
        // UndertowInputStream.close() drains unread bytes using the server timeout.
        // HTTP/2 shutdownReads sends RST_STREAM and discards the pending denial.
        if (exchange.getAttachment(AttachmentConstants.REQUEST_BODY) instanceof UndertowInputStream
                && !exchange.isRequestComplete()) {
            var channel = Connectors.getExistingRequestChannel(exchange);
            if (Protocols.HTTP_2_0.equals(exchange.getProtocol())) {
                // Return to Undertow's asynchronous drain so unread DATA restores flow-control
                // credit without tying up a worker. Release the blocking wrapper after EOF.
                var blocking = exchange.startBlocking(null);
                exchange.addExchangeCompleteListener((ex, next) -> {
                    try {
                        IoUtils.safeClose(blocking);
                    } finally {
                        next.proceed();
                    }
                });
            } else if (channel != null) {
                try {
                    channel.shutdownReads();
                } catch (IOException e) {
                    logger.debug("Incomplete upload closed during access denial", e);
                }
            }
        }
        setExchangeStatus(exchange, code, args);
    }

    static String safeLogValue(String value) {
        if (value == null) return "<missing>";
        int end = Math.min(value.length(), 512);
        return value.substring(0, end).replaceAll("[^!-~]", "_");
    }

    private static boolean hasConflictingRouteValues(HttpServerExchange exchange, Map<String, Object> auditInfo) {
        var match = exchange.getAttachment(PathTemplateMatch.ATTACHMENT_KEY);
        if (match != null) {
            // light-4j also appends route captures to the query map for legacy rules.
            var query = exchange.getQueryParameters();
            for (var capture : match.getParameters().entrySet()) {
                var supplied = query.get(capture.getKey());
                if (supplied == null) continue;
                for (String value : supplied) {
                    if (!capture.getValue().equals(value)) return true;
                }
            }
        }

        // Undertow collects matrix values before the router appends its captures to the same deques.
        var values = exchange.getPathParameters();
        if (values.isEmpty()) return false;
        var parsed = OpenApiHandler.getPathParameters(exchange, true);
        var operation = auditInfo.get(Constants.OPENAPI_OPERATION_STRING) instanceof OpenApiOperation op ? op : null;
        var declarations = operation == null ? null : EffectiveParameters.resolve(exchange, operation);
        for (var entry : values.entrySet()) {
            String name = entry.getKey();
            var parameter = declarations == null ? null : declarations.path(name);
            // Only a successfully parsed matrix parameter has its own authoritative value.
            if (parameter != null && PathParameterStyle.is(parameter.getStyle(), PathParameterStyle.MATRIX)
                    && parsed.containsKey(name)) continue;

            String captured = match == null ? null : match.getParameters().get(name);
            if (captured != null) {
                for (String value : entry.getValue()) {
                    if (!captured.equals(value)) return true;
                }
            } else if (parameter != null && !parsed.containsKey(name) && exchange.getRequestURI().contains(";")) {
                // Without a capture or parsed value, the raw deque may contain only a matrix value.
                return true;
            }
        }
        return false;
    }

    private static Map<String, ?> rulePathParameters(HttpServerExchange exchange, Map<String, Object> auditInfo,
                                                     Map<String, Object> payload) {
        Map<String, ?> parsed = OpenApiHandler.getPathParameters(exchange, true);
        if (parsed.isEmpty()) return exchange.getPathParameters();

        Map<String, Object> parameters = new HashMap<>(exchange.getPathParameters());
        var operation = auditInfo.get(Constants.OPENAPI_OPERATION_STRING) instanceof OpenApiOperation op ? op : null;
        var declarations = operation == null ? null : EffectiveParameters.resolve(exchange, operation);
        parsed.forEach((name, value) -> {
            var parameter = declarations == null ? null : declarations.path(name);
            if (value instanceof List<?> items) {
                parameters.put(name, payload instanceof RulePayload rules
                        ? new PathArray(items, rules, parameter) : new ArrayDeque<>(items));
            } else if (value instanceof Map<?, ?> fields) {
                parameters.put(name, payload instanceof RulePayload rules
                        ? rules.new PathObject(fields, parameter) : new HashMap<>(fields));
            } else {
                parameters.put(name, new ArrayDeque<>(List.of(value)));
            }
        });
        if (operation != null) {
            updateMatrixAliases(parameters, declarations, operation.getPathString(), parsed);
        }
        return parameters;
    }

    // The parsed map and declaration order can differ from the order of segments in the URL.
    private static void updateMatrixAliases(Map<String, Object> parameters, EffectiveParameters declarations,
                                            NormalisedPath template, Map<String, ?> parsed) {
        Map<String, Deque<Object>> aliases = new HashMap<>();
        for (int i = 0; i < template.parts().size(); i++) {
            if (!template.isParam(i)) continue;
            String name = template.paramName(i);
            var parameter = declarations.path(name);
            if (parameter == null || !PathParameterStyle.is(parameter.getStyle(), PathParameterStyle.MATRIX)
                    || !parameter.isExplode() || !(parsed.get(name) instanceof Map<?, ?> fields)) continue;
            fields.forEach((key, item) -> {
                if (key instanceof String field && parameters.containsKey(field) && declarations.path(field) == null) {
                    aliases.computeIfAbsent(field, ignored -> new ArrayDeque<>()).addLast(item);
                }
            });
        }
        parameters.putAll(aliases);
    }

    /**
     * Populate the rule engine payload with basic request information.
     *
     * @param exchange - current exchange.
     * @param auditInfo - audit info.
     * @param ruleEnginePayload - hashmap for all basic request info.
     */
    protected void populateRuleEnginePayload(HttpServerExchange exchange, Map<String, Object> auditInfo, Map<String, Object> ruleEnginePayload) {
        HeaderMap requestHeaders = exchange.getRequestHeaders();
        HttpMethod httpMethod = resolveMethod(exchange);
        Map<String, Deque<String>> queryParameters = exchange.getQueryParameters();

        ruleEnginePayload.put("auditInfo", auditInfo); // Jwt info is in this object.
        ruleEnginePayload.put("headers", requestHeaders);
        ruleEnginePayload.put("queryParameters", queryParameters);
        ruleEnginePayload.put("pathParameters", rulePathParameters(exchange, auditInfo, ruleEnginePayload));
        ruleEnginePayload.put("method", httpMethod.toString());

        this.addBodyData(exchange, httpMethod, ruleEnginePayload);
    }



    /**
     * Grabs body data from request (if it has one defined),
     * and pushes it into the rule engine payload.
     *
     * @param exchange - current exchange
     * @param httpMethod - httpMethod for request
     * @param ruleEnginePayload - the payload rule engine requires
     */
    protected void addBodyData(HttpServerExchange exchange, HttpMethod httpMethod, Map<String, Object> ruleEnginePayload) {
        Object body = exchange.getAttachment(AttachmentConstants.REQUEST_BODY);
        if (body instanceof Map<?, ?> || body instanceof List<?>) {
            ruleEnginePayload.put("requestBody", body);
        }
    }

    protected void next(HttpServerExchange exchange) throws Exception {
        Handler.next(exchange, next);
    }

    @Override
    public HttpHandler getNext() {
        return next;
    }

    @Override
    public MiddlewareHandler setNext(final HttpHandler next) {
        Handlers.handlerNotNull(next);
        this.next = next;
        return this;
    }

    @Override
    public boolean isEnabled() {
        return AccessControlConfig.load().isEnabled();
    }
}
