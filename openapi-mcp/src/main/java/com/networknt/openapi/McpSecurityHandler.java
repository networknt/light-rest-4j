package com.networknt.openapi;

import com.networknt.client.ClientConfig;
import com.networknt.config.ConfigException;
import com.networknt.exception.ExpiredTokenException;
import com.networknt.handler.Handler;
import com.networknt.handler.MiddlewareHandler;
import com.networknt.httpstring.AttachmentConstants;
import com.networknt.httpstring.HttpStringConstants;
import com.networknt.security.JwtVerifier;
import com.networknt.security.SecurityConfig;
import com.networknt.security.TokenVerifier;
import com.networknt.security.VerificationException;
import com.networknt.status.Status;
import com.networknt.utility.Constants;
import io.undertow.Handlers;
import io.undertow.connector.PooledByteBuffer;
import io.undertow.server.HttpHandler;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.protocol.http.HttpContinue;
import io.undertow.util.Headers;
import io.undertow.util.HttpString;
import io.undertow.util.Methods;
import io.undertow.util.StatusCodes;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.MalformedClaimException;
import org.jose4j.jwt.consumer.InvalidJwtException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Authenticates MCP requests by JSON-RPC method, in the chain in front of {@link OpenApiMcpHandler}, in place of a
 * security handler. It is modelled on light-hybrid-4j's rpc-security, which decides per RPC method.
 * <p>
 * The rules are in mcp-security.yaml ({@link McpSecurityConfig}). A POST whose body is a single JSON-RPC 2.0 message
 * uses its method's rule; any other request, e.g. a batch, a GET or a DELETE, uses the rule for *. An anonymous rule
 * lets the request through without credentials. Otherwise the request needs a bearer JWT, which is verified by
 * light-4j's JwtVerifier against the rule's key servers (jwkServiceIds in client.yml), and must have one of the rule's
 * audiences and issuers. A tools/call is then held to the scopes the tool's endpoint requires in the spec.
 * <p>
 * The method is read from the body, before the token is checked, so the body must be buffered by requestInterceptor
 * (RequestInterceptorInjectionHandler) ahead of this handler: it is then read without holding a thread while the
 * client sends it, limited by request-injection.maxBodyBytes, and put back in the request for OpenApiMcpHandler.
 */
public class McpSecurityHandler implements MiddlewareHandler {
    private static final Logger logger = LoggerFactory.getLogger(McpSecurityHandler.class);
    static final String STATUS_INVALID_AUTH_TOKEN = "ERR10000";
    static final String STATUS_AUTH_TOKEN_EXPIRED = "ERR10001";
    static final String STATUS_MISSING_AUTH_TOKEN = "ERR10002";
    static final String STATUS_AUTH_TOKEN_SCOPE_MISMATCH = "ERR10005";
    static final String STATUS_CONFIG_PROPERTY_MISSING = "ERR10057";
    private static final String VERIFIER_UNAVAILABLE = "ERR10100";
    private static final String TOOLS_CALL = "tools/call";
    // The JWT cache key prefix of a rule, so that a token verified for one rule is not taken from the cache for another.
    private static final String CACHE_PREFIX = "/mcp#";

    /**
     * Verifies a JWT's signature and expiry.
     */
    @FunctionalInterface
    interface Verifier {
        /**
         * @param jwt           the token
         * @param cachePrefix   the JWT cache key prefix
         * @param requestPath   the request path
         * @param jwkServiceIds the key servers that may have signed the token, or null for the single one in client.yml
         * @return the token's claims
         * @throws InvalidJwtException   if the token is not valid
         * @throws ExpiredTokenException if the token has expired
         * @throws VerificationException if the token's key cannot be found, e.g. on none of the key servers
         */
        JwtClaims verify(String jwt, String cachePrefix, String requestPath, List<String> jwkServiceIds)
                throws InvalidJwtException, ExpiredTokenException;
    }

    /**
     * The outcome of verifying a token.
     *
     * @param claims the token's claims, or null if it was refused
     * @param status the error status, or null if it was accepted
     */
    private record Verification(JwtClaims claims, Status status) { }

    private volatile HttpHandler next;
    private final McpSecurityConfig config;
    // The exposed tools by name, for the scopes each one requires.
    private final Map<String, McpTool> tools = new HashMap<>();
    // The JWT cache key prefix of each rule.
    private final Map<McpMethodAuth, String> cachePrefixes = new HashMap<>();
    private record SecurityState(SecurityConfig settings, Verifier verifier) { }
    private record FailedReload(SecurityConfig settings, long failedAt) { }

    private final Function<SecurityConfig, Verifier> verifierFactory;
    private final LongSupplier nanoTime;
    private final AtomicBoolean rebuilding = new AtomicBoolean();
    // Only the thread holding the rebuild flag accesses the failure.
    private FailedReload failure;
    private volatile SecurityState security;

    /**
     * Loads mcp-security.yaml, openapi-mcp.yaml and the openapi.yaml spec, and verifies tokens with light-4j's
     * JwtVerifier, configured by security.yml and client.yml.
     *
     * @throws ConfigException if the rules are invalid or reference unconfigured key servers
     */
    public McpSecurityHandler() {
        this(loadRules(), McpSecurityHandler::verifier);
    }

    private static McpSecurityConfig loadRules() {
        var rules = McpSecurityConfig.load();
        var oauth = ClientConfig.get().getOAuth();
        if (oauth != null && oauth.isMultipleAuthServers()) {
            var token = oauth.getToken();
            var keys = token == null ? null : token.getKey();
            requireJwkServiceIds(rules, keys == null ? null : keys.getServiceIdAuthServers());
        }
        return rules;
    }

    /**
     * Loads the tools and creates a verifier for each security configuration generation.
     */
    McpSecurityHandler(McpSecurityConfig config, Function<SecurityConfig, Verifier> verifierFactory) {
        this(config, verifierFactory, System::nanoTime);
    }

    McpSecurityHandler(McpSecurityConfig config, Function<SecurityConfig, Verifier> verifierFactory, LongSupplier nanoTime) {
        this.config = config;
        OpenApiMcpConfig mcpConfig = OpenApiMcpConfig.load();
        for (McpTool tool : McpToolFactory.create(OpenApiMcpHandler.loadSpec(), mcpConfig.getEndpoints())) {
            tools.put(tool.name(), tool);
        }
        List<McpMethodAuth> rules = config.getMethodAuths();
        for (int i = 0; i < rules.size(); i++) cachePrefixes.put(rules.get(i), CACHE_PREFIX + i);
        this.verifierFactory = verifierFactory;
        this.nanoTime = nanoTime;
        SecurityConfig settings = SecurityConfig.load();
        security = new SecurityState(settings, verifierFactory.apply(settings));
        logger.info("McpSecurityHandler rules {}; tool scopes {}", rules.stream().map(McpSecurityHandler::describe).toList(),
                tools.values().stream().map(tool -> tool.name() + "=" + tool.scopes()).toList());
    }

    static void requireJwkServiceIds(McpSecurityConfig config, Map<String, ?> servers) {
        for (McpMethodAuth rule : config.getMethodAuths()) {
            if (rule.isAnonymous()) continue;
            if (rule.getJwkServiceIds().isEmpty()) {
                throw new ConfigException("mcp-security methodAuths: rule " + rule.getMethods()
                        + " needs jwkServiceIds, because client.yml has multipleAuthServers: true");
            }
            for (String id : rule.getJwkServiceIds()) {
                if (servers == null || servers.get(id) == null) {
                    throw new ConfigException("mcp-security methodAuths: unknown jwkServiceIds entry " + id
                            + " for " + rule.getMethods() + " in client.yml tokenKeyServiceIdAuthServers");
                }
            }
        }
    }

    private static Verifier verifier(SecurityConfig settings) {
        var jwtVerifier = new JwtVerifier(settings);
        return (jwt, cachePrefix, requestPath, jwkServiceIds) -> jwtVerifier.verifyJwt(jwt,
                settings.isIgnoreJwtExpiry(), true, cachePrefix, requestPath, jwkServiceIds);
    }

    private SecurityState securityState() {
        SecurityState current = security;
        if (current.settings() == SecurityConfig.load()) return current;
        if (!rebuilding.compareAndSet(false, true)) return null;
        try {
            SecurityConfig settings = SecurityConfig.load();
            if (security.settings() == settings) return security;
            if (failure != null && failure.settings() == settings
                    && nanoTime.getAsLong() - failure.failedAt() < TimeUnit.SECONDS.toNanos(30)) return null;

            Verifier replacement;
            try {
                replacement = verifierFactory.apply(settings);
            } catch (RuntimeException e) {
                failure = new FailedReload(settings, nanoTime.getAsLong());
                logger.error("MCP JWT verifier rebuild failed. Retrying in 30 seconds.", e);
                return null;
            }
            if (SecurityConfig.load() != settings) return null;
            security = new SecurityState(settings, replacement);
            failure = null;
            return security;
        } finally {
            rebuilding.set(false);
        }
    }

    /**
     * A rule for the startup log.
     *
     * @param rule the rule
     * @return its methods and token requirements
     */
    private static String describe(McpMethodAuth rule) {
        if (rule.isAnonymous()) return rule.getMethods() + " anonymous";
        return rule.getMethods() + " jwkServiceIds=" + rule.getJwkServiceIds() + " audiences=" + rule.getAudiences()
                + " issuers=" + rule.getIssuers() + " verifyScopes=" + rule.isVerifyScopes();
    }

    /**
     * Authenticates an MCP request with its method's rule, then passes it on, or answers it with the error status.
     * The request is handled on a worker thread, because verifying a token may fetch keys. A POST body must have
     * been buffered by requestInterceptor ahead of this handler (see {@link #bufferedBody}).
     *
     * @param exchange the MCP request
     * @throws Exception if the next handler fails
     */
    @Override
    public void handleRequest(HttpServerExchange exchange) throws Exception {
        if (exchange.isInIoThread()) {
            exchange.dispatch(this);
            return;
        }
        JsonNode message = null;
        if (Methods.POST.equals(exchange.getRequestMethod())) {
            byte[] body = bufferedBody(exchange);
            if (body == null) {
                refuseUnbufferedBody(exchange);
                return;
            }
            message = message(body);
        }
        String method = message == null ? null : message.path("method").stringValue(null);
        McpMethodAuth rule = config.ruleFor(method);
        if (rule.isAnonymous()) {
            if (logger.isDebugEnabled()) logger.debug("MCP method {} goes through without credentials.", method);
            Handler.next(exchange, next);
            return;
        }
        Status status = authenticate(exchange, rule);
        if (status != null) {
            if (!VERIFIER_UNAVAILABLE.equals(status.getCode())) {
                challenge(exchange, STATUS_MISSING_AUTH_TOKEN.equals(status.getCode()) ? null : "invalid_token", null);
            }
        } else if (TOOLS_CALL.equals(method) && rule.isVerifyScopes()) {
            status = verifyScopes(exchange, message.path("params").path("name"));
        }
        if (status != null) {
            setExchangeStatus(exchange, status);
            exchange.endExchange();
            return;
        }
        Handler.next(exchange, next);
    }

    /**
     * The request body that RequestInterceptorInjectionHandler (requestInterceptor) buffered ahead of this handler,
     * read without consuming it, as HmacHandler reads it: requestInterceptor puts the body back in the request, where
     * OpenApiMcpHandler reads it. requestInterceptor reads the body without holding a thread while the client sends
     * it, and refuses one over request-injection.maxBodyBytes with 413, before the token is checked.
     *
     * @param exchange the MCP POST request
     * @return the body, empty if the request has none, or null if it has one that was not buffered
     */
    private static byte[] bufferedBody(HttpServerExchange exchange) {
        PooledByteBuffer[] buffers = exchange.getAttachment(AttachmentConstants.BUFFERED_REQUEST_DATA_KEY);
        if (buffers == null) {
            boolean empty = exchange.isRequestComplete() && exchange.getRequestContentLength() <= 0;
            return empty ? new byte[0] : null;
        }
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (PooledByteBuffer buffer : buffers) {
            if (buffer == null) continue;
            ByteBuffer bytes = buffer.getBuffer().duplicate();
            byte[] copy = new byte[bytes.remaining()];
            bytes.get(copy);
            body.writeBytes(copy);
        }
        return body.toByteArray();
    }

    /**
     * Refuses a POST whose body requestInterceptor did not buffer: reading it here would hold a worker thread while
     * an unauthenticated client sends it. requestInterceptor does not buffer a request with Expect: 100-continue,
     * which is answered with 417 Expectation Failed (checked on the headers, as requestInterceptor checks it), so that the client sends it again without the expectation (curl
     * does). Any other unbuffered body means the chain is misconfigured, which is a 500.
     *
     * @param exchange the MCP POST request
     */
    private void refuseUnbufferedBody(HttpServerExchange exchange) {
        if (HttpContinue.requiresContinueResponse(exchange.getRequestHeaders())) {
            exchange.setPersistent(false);
            exchange.setStatusCode(StatusCodes.EXPECTATION_FAILED);
            exchange.endExchange();
            return;
        }
        logger.error("McpSecurityHandler needs the request body buffered: put requestInterceptor ahead of it in the chain, "
                + "with a request interceptor that needs the body (e.g. RequestBodyInterceptor) in service.yml and {} in "
                + "request-injection.appliedBodyInjectionPathPrefixes", exchange.getRequestPath());
        Status status = new Status(STATUS_CONFIG_PROPERTY_MISSING, "appliedBodyInjectionPathPrefixes", "request-injection");
        status.setStatusCode(StatusCodes.INTERNAL_SERVER_ERROR);
        setExchangeStatus(exchange, status);
        exchange.endExchange();
    }

    /**
     * Sets the WWW-Authenticate challenge of a 401 or 403, as the MCP authorization spec requires (RFC 6750, with
     * resource_metadata from RFC 9728 when mcp-security.resourceMetadataUrl is set).
     *
     * @param exchange the refused request
     * @param error    the RFC 6750 error: invalid_token, insufficient_scope, or null when no token was sent
     * @param scopes   the scopes that would be enough, for insufficient_scope, or null
     */
    private void challenge(HttpServerExchange exchange, String error, List<String> scopes) {
        List<String> parameters = new ArrayList<>();
        if (config.getResourceMetadataUrl() != null) parameters.add("resource_metadata=\"" + config.getResourceMetadataUrl() + "\"");
        if (error != null) parameters.add("error=\"" + error + "\"");
        if (scopes != null) parameters.add("scope=\"" + String.join(" ", scopes) + "\"");
        exchange.getResponseHeaders().put(Headers.WWW_AUTHENTICATE, parameters.isEmpty() ? "Bearer" : "Bearer " + String.join(", ", parameters));
    }

    /**
     * A request body that is a single JSON-RPC 2.0 message. Parsed with OpenApiMcpHandler's mapper, so that the
     * method and tool name are the ones OpenApiMcpHandler answers.
     *
     * @param body the request body
     * @return the message, or null if the body is not a single JSON-RPC 2.0 message
     */
    private static JsonNode message(byte[] body) {
        JsonNode message;
        try {
            message = OpenApiMcpHandler.MAPPER.readTree(body);
        } catch (JacksonException e) {
            return null;
        }
        boolean jsonRpc = message != null && message.isObject() && "2.0".equals(message.path("jsonrpc").stringValue(null));
        return jsonRpc ? message : null;
    }

    /**
     * Authenticates a request with a rule: its bearer JWT must be verified by one of the rule's key servers, and have
     * one of the rule's audiences and issuers. The caller is then added to the audit info, and the claims in
     * security.passThroughClaims to the request headers, as light-4j's JWT handlers do.
     *
     * @param exchange the request
     * @param rule     the rule
     * @return null if the token is accepted, otherwise the error status
     */
    private Status authenticate(HttpServerExchange exchange, McpMethodAuth rule) {
        String jwt = TokenVerifier.getTokenFromAuthorization(exchange.getRequestHeaders().getFirst(Headers.AUTHORIZATION));
        if (jwt == null) return new Status(STATUS_MISSING_AUTH_TOKEN);
        SecurityState current = securityState();
        if (current == null) return new Status(VERIFIER_UNAVAILABLE);
        Verification verification = verify(jwt, rule, exchange.getRequestPath(), current.verifier());
        if (verification.status() != null) return verification.status();
        try {
            Status status = verifyClaims(rule, verification.claims());
            if (status == null) {
                addCaller(exchange, verification.claims());
                passThroughClaims(exchange, verification.claims(), current.settings());
            }
            return status;
        } catch (MalformedClaimException e) {
            logger.error("MalformedClaimException", e);
            return new Status(STATUS_INVALID_AUTH_TOKEN);
        }
    }

    /**
     * Verifies a token's signature and expiry with a rule's key servers, under the rule's own JWT cache prefix.
     *
     * @param jwt         the token
     * @param rule        the rule
     * @param requestPath the request path
     * @param verifier the verifier for this request
     * @return the token's claims, or the error status
     */
    private Verification verify(String jwt, McpMethodAuth rule, String requestPath, Verifier verifier) {
        List<String> jwkServiceIds = rule.getJwkServiceIds().isEmpty() ? null : rule.getJwkServiceIds();
        try {
            return new Verification(verifier.verify(jwt, cachePrefixes.get(rule), requestPath, jwkServiceIds), null);
        } catch (ExpiredTokenException e) {
            logger.error("ExpiredTokenException for MCP rule {}: {}", rule.getMethods(), e.getMessage());
            return new Verification(null, new Status(STATUS_AUTH_TOKEN_EXPIRED));
        } catch (InvalidJwtException e) {
            logger.error("InvalidJwtException for MCP rule {}: {}", rule.getMethods(), e.getMessage());
            return new Verification(null, new Status(STATUS_INVALID_AUTH_TOKEN));
        } catch (VerificationException e) {
            // e.g. none of the rule's key servers has the token's key. A 401, as the MCP authorization spec requires
            // for an invalid token, rather than light-4j's 400 ERR10090, so that a client gets a new token.
            logger.error("VerificationException for MCP rule {}: {}", rule.getMethods(), e.getMessage());
            return new Verification(null, new Status(STATUS_INVALID_AUTH_TOKEN));
        }
    }

    /**
     * Checks a verified token's audience and issuer against a rule. A rule without audiences or issuers does not
     * check them.
     *
     * @param rule   the rule
     * @param claims the token's claims
     * @return null if they are accepted, otherwise the error status
     * @throws MalformedClaimException if aud or iss is not a string or a list of strings
     */
    private static Status verifyClaims(McpMethodAuth rule, JwtClaims claims) throws MalformedClaimException {
        List<String> audience = claims.getAudience();
        boolean audienceMatches = audience != null && audience.stream().anyMatch(rule.getAudiences()::contains);
        if (!rule.getAudiences().isEmpty() && !audienceMatches) {
            logger.error("MCP rule {} needs an audience in {}, but the token has {}",
                    rule.getMethods(), rule.getAudiences(), audience);
            return new Status(STATUS_INVALID_AUTH_TOKEN);
        }
        if (!rule.getIssuers().isEmpty() && !rule.getIssuers().contains(claims.getIssuer())) {
            logger.error("MCP rule {} needs an issuer in {}, but the token has {}",
                    rule.getMethods(), rule.getIssuers(), claims.getIssuer());
            return new Status(STATUS_INVALID_AUTH_TOKEN);
        }
        return null;
    }

    /**
     * Adds the caller to the audit info, with the same keys as light-4j's JWT handlers: client_id (or Okta's cid),
     * user_id (or uid), the issuer, the email (eml), host and role claims when present, the caller_id header that
     * light-4j clients set, and the claims, which verifyScopes reads.
     *
     * @param exchange the request
     * @param claims   the token's claims
     * @throws MalformedClaimException if one of these claims is not a string
     */
    private static void addCaller(HttpServerExchange exchange, JwtClaims claims) throws MalformedClaimException {
        Map<String, Object> auditInfo = OpenApiMcpHandler.auditInfo(exchange);
        String clientId = claims.getStringClaimValue(Constants.CLIENT_ID_STRING);
        if (clientId == null) clientId = claims.getStringClaimValue(Constants.CID);
        String userId = claims.getStringClaimValue(Constants.USER_ID_STRING);
        if (userId == null) userId = claims.getStringClaimValue(Constants.UID);
        putIfPresent(auditInfo, Constants.CLIENT_ID_STRING, clientId);
        putIfPresent(auditInfo, Constants.USER_ID_STRING, userId);
        putIfPresent(auditInfo, Constants.ISSUER_CLAIMS, claims.getIssuer());
        putIfPresent(auditInfo, Constants.EMAIL, claims.getStringClaimValue(Constants.EML));
        putIfPresent(auditInfo, Constants.HOST, claims.getStringClaimValue(Constants.HOST));
        putIfPresent(auditInfo, Constants.ROLE, claims.getStringClaimValue(Constants.ROLE));
        String callerId = exchange.getRequestHeaders().getFirst(HttpStringConstants.CALLER_ID);
        putIfPresent(auditInfo, Constants.CALLER_ID_STRING, callerId);
        auditInfo.put(Constants.SUBJECT_CLAIMS, claims);
    }

    /**
     * Adds a value to the audit info, unless it is null.
     *
     * @param auditInfo the audit info
     * @param key       the key
     * @param value     the value, or null
     */
    private static void putIfPresent(Map<String, Object> auditInfo, String key, String value) {
        if (value != null) auditInfo.put(key, value);
    }

    /**
     * Sets a request header for each claim in security.passThroughClaims (claim name to header name), so that the
     * backend receives them. Clear client-supplied values before applying any claim sharing the same header.
     *
     * @param exchange the request
     * @param claims   the token's claims
     */
    private static void passThroughClaims(HttpServerExchange exchange, JwtClaims claims, SecurityConfig settings) {
        Map<String, String> passThroughClaims = settings.getPassThroughClaims();
        if (passThroughClaims == null) return;
        passThroughClaims.values().forEach(exchange.getRequestHeaders()::remove);
        passThroughClaims.forEach((claim, header) -> {
            Object value = claims.getClaimValue(claim);
            if (value != null) {
                exchange.getRequestHeaders().put(new HttpString(header), value.toString());
            }
        });
    }

    /**
     * Checks that the token has one of the scopes the called tool's endpoint requires, as JwtVerifyHandler does
     * on the REST path. An unknown tool requires no scope here, and OpenApiMcpHandler answers it with an error.
     *
     * @param exchange the tools/call request, whose token has been verified
     * @param name     the message's params.name
     * @return null if the scopes are accepted, otherwise the error status
     */
    private Status verifyScopes(HttpServerExchange exchange, JsonNode name) {
        McpTool tool = name.isString() ? tools.get(name.stringValue()) : null;
        if (tool == null || tool.scopes().isEmpty()) return null;
        JwtClaims claims = (JwtClaims) OpenApiMcpHandler.auditInfo(exchange).get(Constants.SUBJECT_CLAIMS);
        List<String> scopes;
        try {
            scopes = scopes(claims);
        } catch (MalformedClaimException e) {
            logger.error("MalformedClaimException", e);
            challenge(exchange, "invalid_token", null);
            return new Status(STATUS_INVALID_AUTH_TOKEN);
        }
        if (scopes.stream().anyMatch(tool.scopes()::contains)) return null;
        // So that AuditHandler records which tool was refused; OpenApiMcpHandler records a call it answers.
        OpenApiMcpHandler.auditTool(exchange, tool);
        challenge(exchange, "insufficient_scope", tool.scopes());
        return new Status(STATUS_AUTH_TOKEN_SCOPE_MISMATCH, scopes, tool.scopes());
    }

    /**
     * The token's scopes, from its scope claim or, as Okta and Microsoft name it, its scp claim; each is a
     * space-separated string or a list.
     *
     * @param claims the token's claims
     * @return the scopes, empty if it has none
     * @throws MalformedClaimException if a claim is not a string or a list of strings
     */
    private static List<String> scopes(JwtClaims claims) throws MalformedClaimException {
        for (String claim : List.of(Constants.SCOPE_STRING, Constants.SCP_STRING)) {
            Object value = claims.getClaimValue(claim);
            if (value instanceof String) return Arrays.asList(claims.getStringClaimValue(claim).split(" "));
            if (value instanceof List) {
                List<String> scopes = claims.getStringListClaimValue(claim);
                if (!scopes.isEmpty()) return scopes;
            }
        }
        return List.of();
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
        return config.isEnabled();
    }
}
