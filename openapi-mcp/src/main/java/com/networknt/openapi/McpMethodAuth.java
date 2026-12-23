package com.networknt.openapi;

import com.networknt.config.schema.ArrayField;
import com.networknt.config.schema.BooleanField;

import java.util.List;
import java.util.Map;

/**
 * A rule of {@link McpSecurityConfig}: how the requests for some JSON-RPC methods are authenticated.
 */
public class McpMethodAuth {
    static final String METHODS = "methods";
    private static final String ANONYMOUS = "anonymous";
    private static final String JWK_SERVICE_IDS = "jwkServiceIds";
    private static final String AUDIENCES = "audiences";
    private static final String ISSUERS = "issuers";
    private static final String VERIFY_SCOPES = "verifyScopes";

    @ArrayField(
            configFieldName = METHODS,
            items = String.class,
            description = "The JSON-RPC methods of this rule, e.g. tools/call. * matches every method that no other\n" +
                    "rule lists, and every request without a single JSON-RPC message: a batch, a GET, a DELETE or a\n" +
                    "body that is not JSON-RPC."
    )
    private final List<String> methods;

    @BooleanField(
            configFieldName = ANONYMOUS,
            defaultValue = "false",
            description = "The methods go through without credentials. Not allowed for tools/call or *."
    )
    private final boolean anonymous;

    @ArrayField(
            configFieldName = JWK_SERVICE_IDS,
            items = String.class,
            description = "The key servers in client.yml tokenKeyServiceIdAuthServers that may have signed the token.\n" +
                    "Required when client.yml has multipleAuthServers: true; otherwise the single key server in\n" +
                    "client.yml is used."
    )
    private final List<String> jwkServiceIds;

    @ArrayField(
            configFieldName = AUDIENCES,
            items = String.class,
            description = "The token's aud claim must contain one of these. Empty means aud is not checked here."
    )
    private final List<String> audiences;

    @ArrayField(
            configFieldName = ISSUERS,
            items = String.class,
            description = "The token's iss claim must be one of these. Empty means iss is not checked here."
    )
    private final List<String> issuers;

    @BooleanField(
            configFieldName = VERIFY_SCOPES,
            defaultValue = "true",
            description = "For tools/call: the token must have one of the scopes that the tool's endpoint requires in the spec."
    )
    private final boolean verifyScopes;

    /**
     * Reads a rule from its configuration.
     *
     * @param mappedRule the rule's fields by name
     * @throws com.networknt.config.ConfigException if a list or boolean field has a value of the wrong type
     */
    McpMethodAuth(Map<?, ?> mappedRule) {
        methods = McpSecurityConfig.toList(METHODS, mappedRule.get(METHODS));
        anonymous = McpSecurityConfig.toBoolean(ANONYMOUS, mappedRule.get(ANONYMOUS), false);
        jwkServiceIds = McpSecurityConfig.toList(JWK_SERVICE_IDS, mappedRule.get(JWK_SERVICE_IDS));
        audiences = McpSecurityConfig.toList(AUDIENCES, mappedRule.get(AUDIENCES));
        issuers = McpSecurityConfig.toList(ISSUERS, mappedRule.get(ISSUERS));
        verifyScopes = McpSecurityConfig.toBoolean(VERIFY_SCOPES, mappedRule.get(VERIFY_SCOPES), true);
    }

    public List<String> getMethods() {
        return methods;
    }

    public boolean isAnonymous() {
        return anonymous;
    }

    public List<String> getJwkServiceIds() {
        return jwkServiceIds;
    }

    public List<String> getAudiences() {
        return audiences;
    }

    public List<String> getIssuers() {
        return issuers;
    }

    public boolean isVerifyScopes() {
        return verifyScopes;
    }
}
