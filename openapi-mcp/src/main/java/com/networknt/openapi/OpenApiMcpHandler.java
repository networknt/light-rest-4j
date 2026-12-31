package com.networknt.openapi;

import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import com.networknt.handler.LightHttpHandler;
import com.networknt.httpstring.AttachmentConstants;
import com.networknt.oas.model.Info;
import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.dialect.Dialect;
import com.networknt.schema.dialect.Dialects;
import com.networknt.schema.keyword.NonValidationKeyword;
import com.networknt.schema.path.PathType;
import com.networknt.utility.Constants;
import com.networknt.utility.StringUtils;
import io.undertow.io.Receiver;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.RequestTooBigException;
import io.undertow.util.SameThreadExecutor;
import io.undertow.util.Headers;
import io.undertow.util.HttpString;
import io.undertow.util.Methods;
import io.undertow.util.StatusCodes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Exposes the endpoints of an OpenAPI specification as MCP tools, over the Streamable HTTP transport. A tools/call
 * request is translated into a REST call to the backend API, and the REST response into an MCP tool result. See
 * openapi-mcp/README.md for its usage and limitations.
 * <p>
 * It serves MCP 2026-07-28 and the legacy, handshake-based versions 2025-03-26 to 2025-11-25, all without sessions.
 * The MCP-Protocol-Version header selects the version of each request.
 * <p>
 * This is the last handler in its chain: it answers every request itself. The tools are built from the spec when
 * the handler is constructed, and any endpoint that cannot be exposed fails startup.
 */
public class OpenApiMcpHandler implements LightHttpHandler {
    private static final Logger logger = LoggerFactory.getLogger(OpenApiMcpHandler.class);
    static final String PROTOCOL_VERSION = "2026-07-28";
    // The legacy versions, which open with an initialize handshake, latest first.
    static final List<String> LEGACY_VERSIONS = List.of("2025-11-25", "2025-06-18", "2025-03-26");
    static final List<String> SUPPORTED_VERSIONS = List.of(PROTOCOL_VERSION, "2025-11-25", "2025-06-18", "2025-03-26");
    // Clients of versions before 2025-06-18 send no MCP-Protocol-Version header.
    private static final String NO_HEADER_VERSION = "2025-03-26";
    private static final String SPEC_NAME = "openapi";
    private static final String PROTOCOL_VERSION_META = "io.modelcontextprotocol/protocolVersion";
    private static final String CLIENT_CAPABILITIES_META = "io.modelcontextprotocol/clientCapabilities";
    private static final HttpString MCP_PROTOCOL_VERSION = new HttpString("MCP-Protocol-Version");
    private static final HttpString MCP_METHOD = new HttpString("Mcp-Method");
    private static final HttpString MCP_NAME = new HttpString("Mcp-Name");
    // The audit info key that AuditHandler records the called tool under, as for light-4j's McpHandler.
    private static final String TOOL_NAME_AUDIT_KEY = "toolName";
    // server/discover and tools/list are the same for every caller, so anyone may cache them for 5 minutes.
    private static final long TTL_MS = 300_000;
    // Numbers are read as BigDecimal and not normalized, so that the body argument keeps its exact numbers.
    // McpSecurityHandler parses with the same mapper, so that both handlers read the same method from a message.
    static final ObjectMapper MAPPER = JsonMapper.builder()
            .enable(JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
            .build();

    // The input schemas are OpenAPI 3.0 schemas as written in the spec, so they are compiled with its dialect.
    // $defs only holds the component schemas that $refs point to, and minimum and maximum read OpenAPI 3.0's
    // boolean exclusiveMinimum and exclusiveMaximum themselves. McpToolFactory expresses a discriminator next
    // to a oneOf or anyOf in JSON Schema; one left elsewhere (e.g. on a base schema) is not checked, because its
    // mapping still points to #/components/schemas. None of them is a validation keyword. minimum and maximum
    // are replaced, so that numbers outside the long range are compared (see DecimalBoundKeyword).
    private static final Dialect DIALECT = Dialect.builder(Dialects.getOpenApi30())
            .keywords(List.of(new NonValidationKeyword("$defs"), new NonValidationKeyword("exclusiveMinimum"),
                    new NonValidationKeyword("exclusiveMaximum"), new NonValidationKeyword("discriminator"),
                    DecimalBoundKeyword.MINIMUM, DecimalBoundKeyword.MAXIMUM))
            .build();
    // format is not checked, as on the REST path (openapi-validator's SchemaValidator).
    private static final SchemaRegistry SCHEMA_REGISTRY = SchemaRegistry.withDefaultDialect(DIALECT,
            builder -> builder.schemaRegistryConfig(SchemaRegistryConfig.builder()
                    .pathType(PathType.JSON_PATH).formatAssertionsEnabled(false).build()));

    // The exposed tools by name, in the order of the endpoints setting.
    private final Map<String, McpTool> tools = new LinkedHashMap<>();
    // The compiled inputSchema of each tool by name, that tools/call arguments are validated against.
    private final Map<String, Schema> inputSchemas = new HashMap<>();
    // The server/discover and initialize serverInfo: the spec's info.title and info.version.
    private final Map<String, String> serverInfo;
    private final McpToolCaller caller;

    /**
     * An HTTP response to an MCP request.
     *
     * @param status the HTTP status code
     * @param body   the JSON-RPC response, or null for a response with no body
     */
    private record Reply(int status, Map<String, Object> body) { }

    /**
     * Loads openapi-mcp.yaml and the openapi.yaml spec, and builds the tools for the exposed endpoints.
     *
     * @throws com.networknt.config.ConfigException if an exposed endpoint cannot be exposed
     */
    public OpenApiMcpHandler() {
        OpenApiMcpConfig config = OpenApiMcpConfig.load();
        String downstreamHost = StringUtils.stripEnd(config.getDownstreamHost(), "/");
        OpenApiHelper helper = loadSpec();
        for (McpTool tool : McpToolFactory.create(helper, config.getEndpoints())) {
            tools.put(tool.name(), tool);
            inputSchemas.put(tool.name(), compileInputSchema(tool));
        }
        caller = new McpToolCaller(downstreamHost, config.getMaxResponseBodySize(), MAPPER);

        Info info = helper.openApi3.getInfo();
        serverInfo = Map.of("name", Objects.requireNonNullElse(info.getTitle(), ""),
                "version", Objects.requireNonNullElse(info.getVersion(), ""));
        logger.info("OpenApiMcpHandler exposes {} to {} as MCP tools {}", config.getEndpoints(), downstreamHost, tools.keySet());
    }

    /**
     * Compiles a tool's inputSchema, so that tools/call arguments can be validated against it.
     *
     * @param tool the tool
     * @return the compiled schema
     * @throws ConfigException if the inputSchema cannot be compiled
     */
    static Schema compileInputSchema(McpTool tool) {
        try {
            Schema schema = SCHEMA_REGISTRY.getSchema((JsonNode) tool.definition().get("inputSchema"));
            schema.initializeValidators();
            return schema;
        } catch (RuntimeException e) {
            throw new ConfigException("openapi-mcp cannot expose " + tool.endpoint() + ": its input schema is invalid: " + e.getMessage());
        }
    }

    /**
     * Loads and parses the openapi.yaml spec, the same way OpenApiHandler parses it.
     *
     * @return the parsed spec
     */
    static OpenApiHelper loadSpec() {
        Map<String, Object> spec = Config.getInstance().getJsonMapConfigNoCache(SPEC_NAME);
        return new OpenApiHelper(Config.getInstance().getMapper().writeValueAsString(spec));
    }

    /**
     * Answers an MCP request with a single JSON-RPC response, or with 202 Accepted and no body for a notification.
     * Any method other than POST, e.g. the legacy GET stream or session DELETE, is answered with 405 Method Not
     * Allowed. The body of a POST is read without blocking, on whichever thread the request is on, and a tools/call
     * holds no thread while the backend answers: its reply is sent when the backend call completes.
     *
     * @param exchange the MCP request
     */
    @Override
    public void handleRequest(HttpServerExchange exchange) {
        if (!Methods.POST.equals(exchange.getRequestMethod())) {
            exchange.getResponseHeaders().put(Headers.ALLOW, Methods.POST_STRING);
            exchange.setStatusCode(StatusCodes.METHOD_NOT_ALLOWED);
            exchange.endExchange();
            return;
        }
        exchange.getRequestReceiver().receiveFullBytes(this::answer, OpenApiMcpHandler::refuseBody);
    }

    /**
     * Answers an MCP POST once its body is read. A reply that is ready, i.e. anything but a tools/call, is sent at
     * once. A tools/call's reply is sent on the exchange's I/O thread when the backend call completes, so that the
     * response is never written by the backend client's or the deadline's threads.
     *
     * @param exchange the MCP request
     * @param body     the request body
     */
    private void answer(HttpServerExchange exchange, byte[] body) {
        CompletableFuture<Reply> reply = reply(exchange, body);
        if (reply.isDone()) {
            send(exchange, reply.join());
            return;
        }
        exchange.dispatch(SameThreadExecutor.INSTANCE, () -> reply.whenCompleteAsync((r, e) -> {
            if (e != null) logger.error("openapi-mcp failed to answer a tools/call", e);
            send(exchange, r != null ? r : error(500, requestId(body), -32603, "Internal error"));
        }, exchange.getIoThread()));
    }

    /**
     * The JSON-RPC id of a request body that has already been parsed once, for an error reply.
     *
     * @param body the request body
     * @return the id, or null if the body has none
     */
    private static JsonNode requestId(byte[] body) {
        try {
            return MAPPER.readTree(body).get("id");
        } catch (JacksonException e) {
            return null;
        }
    }

    /**
     * Refuses a POST whose body cannot be read: 413 Content Too Large when it is larger than the server's
     * maxEntitySize, otherwise 400 Bad Request, e.g. for a malformed chunked body.
     *
     * @param exchange the MCP request
     * @param e        the reason the body cannot be read
     */
    private static void refuseBody(HttpServerExchange exchange, IOException e) {
        boolean tooLarge = e instanceof RequestTooBigException || e instanceof Receiver.RequestToLargeException;
        logger.warn("openapi-mcp cannot read the request body of {}: {}", exchange.getRequestPath(), e.toString());
        exchange.setPersistent(false);
        exchange.setStatusCode(tooLarge ? StatusCodes.REQUEST_ENTITY_TOO_LARGE : StatusCodes.BAD_REQUEST);
        exchange.endExchange();
    }

    /**
     * Sends a reply: its status and JSON-RPC response, or no body. A reply that cannot be sent ends the exchange,
     * so that the client is not left waiting.
     *
     * @param exchange the MCP request
     * @param reply    the reply
     */
    private static void send(HttpServerExchange exchange, Reply reply) {
        try {
            exchange.setStatusCode(reply.status());
            if (reply.body() == null) {
                exchange.endExchange();
                return;
            }
            exchange.getResponseHeaders().put(Headers.CONTENT_TYPE, "application/json");
            exchange.getResponseSender().send(MAPPER.writeValueAsString(reply.body()));
        } catch (RuntimeException e) {
            logger.error("openapi-mcp failed to send its reply", e);
            exchange.endExchange();
        }
    }

    /**
     * A reply that is ready now.
     *
     * @param reply the reply
     * @return the completed future
     */
    private static CompletableFuture<Reply> done(Reply reply) {
        return CompletableFuture.completedFuture(reply);
    }

    /**
     * Checks an MCP request, then answers it. The checks run in order: JSON, JSON-RPC message, notification and
     * MCP-Protocol-Version header, then the checks of the request's version (see {@link #modern} and
     * {@link #legacy}). The first check that fails decides the reply. A failure in answering the method is replied
     * with 500 Internal error.
     *
     * @param exchange the MCP request, whose MCP headers are checked
     * @param body     the request body
     * @return the reply, completed except for a tools/call, whose reply completes with the backend call
     */
    private CompletableFuture<Reply> reply(HttpServerExchange exchange, byte[] body) {
        JsonNode message;
        try {
            message = MAPPER.readTree(body);
        } catch (JacksonException e) {
            return done(error(400, null, -32700, "Parse error"));
        }
        JsonNode id = message.get("id");
        boolean validId = id != null && (id.isString() || id.isIntegralNumber());
        if (!message.isObject() || !"2.0".equals(message.path("jsonrpc").stringValue(null)) || !message.path("method").isString()
                || id != null && !validId) {
            return done(error(400, validId ? id : null, -32600, "Invalid Request"));
        }
        if (id == null) return done(new Reply(StatusCodes.ACCEPTED, null));

        String version = Objects.requireNonNullElse(exchange.getRequestHeaders().getFirst(MCP_PROTOCOL_VERSION), NO_HEADER_VERSION);
        if (!SUPPORTED_VERSIONS.contains(version)) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("supported", SUPPORTED_VERSIONS);
            data.put("requested", version);
            return done(error(400, id, -32022, "Unsupported protocol version", data));
        }
        String method = message.get("method").stringValue();
        JsonNode params = message.path("params");
        try {
            return version.equals(PROTOCOL_VERSION) ? modern(exchange, id, method, params) : legacy(exchange, id, method, params);
        } catch (RuntimeException e) {
            logger.error("openapi-mcp failed to answer {}", method, e);
            return done(error(500, id, -32603, "Internal error"));
        }
    }

    /**
     * Answers a 2026-07-28 request. The request metadata in params._meta must be present and match the
     * MCP-Protocol-Version header, and the Mcp-Method header must match the method. Results have resultType
     * complete, and an unknown method is replied with 404.
     *
     * @param exchange the MCP request
     * @param id       the JSON-RPC request id
     * @param method   the JSON-RPC method
     * @param params   the request params
     * @return the reply
     */
    private CompletableFuture<Reply> modern(HttpServerExchange exchange, JsonNode id, String method, JsonNode params) {
        JsonNode meta = params.path("_meta");
        if (!meta.has(PROTOCOL_VERSION_META) || !meta.has(CLIENT_CAPABILITIES_META)) {
            return done(error(400, id, -32602, "Invalid params: _meta must include " + PROTOCOL_VERSION_META + " and " + CLIENT_CAPABILITIES_META));
        }
        if (!PROTOCOL_VERSION.equals(meta.path(PROTOCOL_VERSION_META).stringValue(null))) {
            return done(error(400, id, -32020, "Header mismatch: MCP-Protocol-Version header does not match " + PROTOCOL_VERSION_META));
        }
        if (!method.equals(exchange.getRequestHeaders().getFirst(MCP_METHOD))) {
            return done(error(400, id, -32020, "Header mismatch: Mcp-Method header does not match method " + method));
        }
        return switch (method) {
            case "server/discover" -> done(result(id, Map.of("resultType", "complete",
                    "supportedVersions", SUPPORTED_VERSIONS,
                    "capabilities", Map.of("tools", Map.of()),
                    "_meta", Map.of("io.modelcontextprotocol/serverInfo", serverInfo),
                    "ttlMs", TTL_MS, "cacheScope", "public")));
            case "tools/list" -> done(result(id, Map.of("resultType", "complete", "tools", toolDefinitions(),
                    "ttlMs", TTL_MS, "cacheScope", "public")));
            case "tools/call" -> callTool(exchange, id, params, true);
            default -> done(error(404, id, -32601, "Method not found: " + method));
        };
    }

    /**
     * Answers a request of a legacy version (2025-03-26 to 2025-11-25), without a session. initialize negotiates
     * the version, and other requests are answered statelessly, whether or not the client initialized. ping gets
     * the empty result these versions require. An unknown method is replied with 200, because in these versions a
     * 404 tells the client that its session has ended.
     *
     * @param exchange the MCP request
     * @param id       the JSON-RPC request id
     * @param method   the JSON-RPC method
     * @param params   the request params
     * @return the reply
     */
    private CompletableFuture<Reply> legacy(HttpServerExchange exchange, JsonNode id, String method, JsonNode params) {
        return switch (method) {
            case "initialize" -> {
                // The client's version if it is supported, otherwise the latest legacy version.
                String requested = params.path("protocolVersion").stringValue(null);
                yield done(result(id, Map.of("protocolVersion", LEGACY_VERSIONS.contains(requested) ? requested : LEGACY_VERSIONS.getFirst(),
                        "capabilities", Map.of("tools", Map.of()),
                        "serverInfo", serverInfo)));
            }
            case "tools/list" -> done(result(id, Map.of("tools", toolDefinitions())));
            case "tools/call" -> callTool(exchange, id, params, false);
            case "ping" -> done(result(id, Map.of()));
            default -> done(error(200, id, -32601, "Method not found: " + method));
        };
    }

    private List<Map<String, Object>> toolDefinitions() {
        return tools.values().stream().map(McpTool::definition).toList();
    }

    /**
     * The exchange's audit info, which AuditHandler adds to its record for the keys listed in audit.yml. Earlier
     * handlers in the chain (e.g. JwtVerifyHandler) may have created it already.
     *
     * @param exchange the MCP request
     * @return the audit info
     */
    static Map<String, Object> auditInfo(HttpServerExchange exchange) {
        Map<String, Object> auditInfo = exchange.getAttachment(AttachmentConstants.AUDIT_INFO);
        if (auditInfo == null) {
            auditInfo = new HashMap<>();
            exchange.putAttachment(AttachmentConstants.AUDIT_INFO, auditInfo);
        }
        return auditInfo;
    }

    /**
     * Adds a called tool to the exchange's audit info: its name (toolName) and its endpoint (endpoint), as the REST
     * path records the endpoint.
     *
     * @param exchange the MCP request
     * @param tool     the called tool
     */
    static void auditTool(HttpServerExchange exchange, McpTool tool) {
        Map<String, Object> auditInfo = auditInfo(exchange);
        auditInfo.put(TOOL_NAME_AUDIT_KEY, tool.name());
        auditInfo.put(Constants.ENDPOINT_STRING, tool.endpoint());
    }

    /**
     * Answers a tools/call request by calling the backend for the tool. The tool name must be a string, and in
     * 2026-07-28 the Mcp-Name header must match it. The tool must exist, and the arguments, if present, must be an
     * object. The arguments are validated against the tool's inputSchema before the backend is called; invalid
     * arguments are answered with a tool result with isError true. The tool name and its endpoint are added to the
     * exchange's audit info, so that AuditHandler can record them as it records the endpoint of a REST call.
     *
     * @param exchange the MCP request, whose headers are forwarded to the backend
     * @param id       the JSON-RPC request id
     * @param params   the request params, with the tool name and arguments
     * @param modern   whether the request is 2026-07-28, whose results have resultType complete
     * @return the reply, with the tool result when the backend call completes, or a JSON-RPC error
     */
    private CompletableFuture<Reply> callTool(HttpServerExchange exchange, JsonNode id, JsonNode params, boolean modern) {
        if (!params.path("name").isString()) return done(error(200, id, -32602, "Invalid params: name must be a string"));
        String name = params.get("name").stringValue();
        if (modern && !name.equals(exchange.getRequestHeaders().getFirst(MCP_NAME))) {
            return done(error(400, id, -32020, "Header mismatch: Mcp-Name header does not match params.name " + name));
        }
        McpTool tool = tools.get(name);
        if (tool == null) return done(error(200, id, -32602, "Unknown tool: " + name));
        auditTool(exchange, tool);
        JsonNode arguments = params.path("arguments");
        if (!arguments.isMissingNode() && !arguments.isObject()) {
            return done(error(200, id, -32602, "Invalid params: arguments must be an object"));
        }
        // Invalid arguments are a tool execution error, as MCP requires, so that the model can correct them.
        ObjectNode checked = withoutNullOptionals(tool, arguments);
        List<Error> errors = inputSchemas.get(name).validate(checked);
        if (!errors.isEmpty()) {
            String text = "Invalid arguments: " + errors.stream().map(Error::toString).distinct().collect(Collectors.joining("; "));
            return done(toolResult(id, McpToolCaller.result(true, List.of(McpToolCaller.text(text))), modern));
        }
        return caller.call(tool, checked, exchange).thenApply(toolResult -> toolResult(id, toolResult, modern)).exceptionally(e -> {
            logger.error("openapi-mcp failed to answer tools/call {}", name, e);
            return error(500, id, -32603, "Internal error");
        });
    }

    /**
     * The arguments without the optional ones that are null. Some clients (e.g. OpenAI's strict function calling)
     * send null for every optional argument they leave out, and McpToolCaller treats a null argument as absent.
     *
     * @param tool      the tool
     * @param arguments the arguments object, or a missing node if there are none
     * @return the arguments, without the null optional ones
     */
    private static ObjectNode withoutNullOptionals(McpTool tool, JsonNode arguments) {
        JsonNode required = ((JsonNode) tool.definition().get("inputSchema")).path("required");
        ObjectNode checked = MAPPER.createObjectNode();
        for (Map.Entry<String, JsonNode> argument : arguments.properties()) {
            boolean isRequired = required.valueStream().anyMatch(r -> r.stringValue("").equals(argument.getKey()));
            if (!argument.getValue().isNull() || isRequired) checked.set(argument.getKey(), argument.getValue());
        }
        return checked;
    }

    /**
     * A 200 reply with a tool result, which in 2026-07-28 has resultType complete.
     *
     * @param id         the JSON-RPC request id
     * @param toolResult the tool result
     * @param modern     whether the request is 2026-07-28
     * @return the reply
     */
    private static Reply toolResult(JsonNode id, Map<String, Object> toolResult, boolean modern) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (modern) result.put("resultType", "complete");
        result.putAll(toolResult);
        return result(id, result);
    }

    /**
     * A 200 reply with a JSON-RPC result.
     *
     * @param id     the JSON-RPC request id
     * @param result the result
     * @return the reply
     */
    private static Reply result(JsonNode id, Map<String, Object> result) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", id);
        body.put("result", result);
        return new Reply(StatusCodes.OK, body);
    }

    /**
     * A reply with a JSON-RPC error that has no data.
     *
     * @param status  the HTTP status code
     * @param id      the JSON-RPC request id, or null if it could not be read
     * @param code    the JSON-RPC error code
     * @param message the error message
     * @return the reply
     */
    private static Reply error(int status, JsonNode id, int code, String message) {
        return error(status, id, code, message, null);
    }

    /**
     * A reply with a JSON-RPC error.
     *
     * @param status  the HTTP status code
     * @param id      the JSON-RPC request id, or null if it could not be read
     * @param code    the JSON-RPC error code
     * @param message the error message
     * @param data    the error data, or null for none
     * @return the reply
     */
    private static Reply error(int status, JsonNode id, int code, String message, Object data) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        if (data != null) error.put("data", data);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", id);
        body.put("error", error);
        return new Reply(status, body);
    }
}
