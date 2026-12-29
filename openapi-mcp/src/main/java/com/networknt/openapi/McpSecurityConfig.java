package com.networknt.openapi;

import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import com.networknt.config.schema.ArrayField;
import com.networknt.config.schema.BooleanField;
import com.networknt.config.schema.ConfigSchema;
import com.networknt.config.schema.OutputFormat;
import com.networknt.config.schema.StringField;
import com.networknt.server.ModuleRegistry;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Configuration of the {@link McpSecurityHandler}, loaded from mcp-security.yaml.
 */
@ConfigSchema(
        configKey = "mcp-security",
        configName = "mcp-security",
        configDescription = "Configuration of the mcp-security handler, which authenticates MCP requests by JSON-RPC method.",
        outputFormats = {OutputFormat.JSON_SCHEMA, OutputFormat.YAML}
)
public class McpSecurityConfig {
    public static final String CONFIG_NAME = "mcp-security";
    // The rule for every method that no other rule lists, and for requests without a single JSON-RPC message.
    static final String ANY_METHOD = "*";
    private static final String TOOLS_CALL = "tools/call";
    private static final String ENABLED = "enabled";
    private static final String METHOD_AUTHS = "methodAuths";
    private static final String RESOURCE_METADATA_URL = "resourceMetadataUrl";

    private static final Set<String> SETTINGS = Set.of(ENABLED, METHOD_AUTHS, RESOURCE_METADATA_URL);

    @BooleanField(
            configFieldName = ENABLED,
            externalizedKeyName = ENABLED,
            defaultValue = "true",
            description = "Indicates if the handler is enabled when it is in the handler chain."
    )
    private final boolean enabled;

    @ArrayField(
            configFieldName = METHOD_AUTHS,
            externalizedKeyName = METHOD_AUTHS,
            items = McpMethodAuth.class,
            description = "How requests are authenticated, by JSON-RPC method. Each rule has methods, and either\n" +
                    "anonymous: true or the token requirements jwkServiceIds, audiences, issuers and verifyScopes.\n" +
                    "A method is in at most one rule, and a rule for * is required.\n" +
                    "YAML list of rules, or a JSON array as a string in values.yml, e.g.\n" +
                    "  - methods: [initialize, notifications/initialized]\n" +
                    "    anonymous: true\n" +
                    "  - methods: [tools/list, server/discover]\n" +
                    "    jwkServiceIds: [keycloak]\n" +
                    "    audiences: [petstore-mcp-discovery]\n" +
                    "  - methods: [tools/call, '*']\n" +
                    "    jwkServiceIds: [keycloak]\n" +
                    "    audiences: [petstore-mcp]\n" +
                    "Empty, the default, needs a token from the key server in client.yml for every request,\n" +
                    "with each tool's scopes."
    )
    private final List<McpMethodAuth> methodAuths;

    @StringField(
            configFieldName = RESOURCE_METADATA_URL,
            externalizedKeyName = RESOURCE_METADATA_URL,
            description = "URL of this MCP server's OAuth 2.0 Protected Resource Metadata (RFC 9728), sent as resource_metadata in\n" +
                    "the WWW-Authenticate header of a 401 or 403, as the MCP authorization spec requires. Empty, the default,\n" +
                    "leaves it out."
    )
    private final String resourceMetadataUrl;

    // The rule of each method listed in methodAuths, including *.
    private final Map<String, McpMethodAuth> ruleByMethod = new HashMap<>();

    private McpSecurityConfig(Map<String, Object> mappedConfig) {
        Map<String, Object> config = mappedConfig == null ? Map.of() : mappedConfig;
        requireKnownKeys(config, SETTINGS, CONFIG_NAME);
        enabled = toBoolean(ENABLED, config.get(ENABLED), true);
        Object url = config.get(RESOURCE_METADATA_URL);
        resourceMetadataUrl = url == null || url.toString().isBlank() ? null : url.toString().trim();
        List<McpMethodAuth> rules = toRules(config.get(METHOD_AUTHS));
        // Empty: every request needs a token from the key server in client.yml.
        if (rules.isEmpty()) rules = List.of(new McpMethodAuth(Map.of(McpMethodAuth.METHODS, List.of(ANY_METHOD))));
        methodAuths = rules;
    }

    /**
     * Loads mcp-security.yaml and registers it with the module registry.
     *
     * @return the configuration
     * @throws ConfigException if a rule has no methods, a method is in two rules, there is no rule for *, * or
     *                         tools/call is anonymous, or an anonymous rule has token requirements
     */
    public static McpSecurityConfig load() {
        McpSecurityConfig config = new McpSecurityConfig(Config.getInstance().getJsonMapConfig(CONFIG_NAME));
        config.validate();
        ModuleRegistry.registerModule(CONFIG_NAME, McpSecurityConfig.class.getName(),
                Config.getNoneDecryptedInstance().getJsonMapConfigNoCache(CONFIG_NAME), null);
        return config;
    }

    private void validate() {
        for (McpMethodAuth rule : methodAuths) {
            if (rule.getMethods().isEmpty()) throw error("every rule must list methods");
            for (String method : rule.getMethods()) {
                if (ruleByMethod.putIfAbsent(method, rule) != null) {
                    throw error("method " + method + " is in more than one rule");
                }
            }
            if (rule.isAnonymous()) validateAnonymous(rule);
        }
        if (!ruleByMethod.containsKey(ANY_METHOD)) throw error("a rule for " + ANY_METHOD + " is required");
    }

    private static void validateAnonymous(McpMethodAuth rule) {
        // A tool call always needs credentials: it reaches the backend.
        if (rule.getMethods().contains(TOOLS_CALL) || rule.getMethods().contains(ANY_METHOD)) {
            throw error(TOOLS_CALL + " and " + ANY_METHOD + " cannot be anonymous: " + rule.getMethods());
        }
        if (!rule.getJwkServiceIds().isEmpty() || !rule.getAudiences().isEmpty() || !rule.getIssuers().isEmpty()) {
            throw error("anonymous rule " + rule.getMethods() + " cannot have jwkServiceIds, audiences or issuers");
        }
    }

    static void requireKnownKeys(Map<?, ?> config, Set<String> allowed, String section) {
        for (Object key : config.keySet()) {
            if (!(key instanceof String name) || !allowed.contains(name)) {
                throw new ConfigException(section + " has an unknown setting: " + key);
            }
        }
    }

    private static ConfigException error(String message) {
        return new ConfigException("mcp-security " + METHOD_AUTHS + ": " + message);
    }

    /**
     * The rule for a request.
     *
     * @param method the JSON-RPC method of a single message, or null for a request without one
     * @return the method's rule, or the rule for * if no rule lists it
     */
    McpMethodAuth ruleFor(String method) {
        McpMethodAuth rule = method == null ? null : ruleByMethod.get(method);
        return rule != null ? rule : ruleByMethod.get(ANY_METHOD);
    }

    private static List<McpMethodAuth> toRules(Object value) {
        if (value == null) return List.of();
        List<?> list;
        if (value instanceof List<?> l) {
            list = l;
        } else {
            String s = value.toString().trim();
            if (s.isEmpty()) return List.of();
            try {
                list = Config.getInstance().getMapper().readerFor(new TypeReference<List<Object>>() {})
                        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .readValue(s);
            } catch (JsonProcessingException | RuntimeException e) {
                throw new ConfigException("mcp-security " + METHOD_AUTHS
                        + " is not a list of rules or a valid JSON array of rules: " + s);
            }
        }
        return list.stream().map(McpSecurityConfig::toRule).toList();
    }

    private static McpMethodAuth toRule(Object item) {
        if (!(item instanceof Map<?, ?> map)) throw error("every rule must be an object: " + item);
        return new McpMethodAuth(map);
    }

    /**
     * Reads a list setting: a YAML list, or a JSON array or comma-separated string in values.yml.
     *
     * @param name  the setting, for the error message
     * @param value the value, or null
     * @return the list, empty if the value is null or blank
     * @throws ConfigException if a list contains non-string entries or its JSON is invalid
     */
    static List<String> toList(String name, Object value) {
        if (value == null) return List.of();
        if (value instanceof List<?> list) return stringEntries(name, list);
        if (!(value instanceof String text)) throw error(name + " must be a list or a string");
        String s = text.trim();
        if (s.isEmpty()) return List.of();
        if (s.startsWith("[")) {
            List<?> entries;
            try {
                entries = Config.getInstance().getMapper().readerFor(new TypeReference<List<Object>>() {})
                        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .readValue(s);
            } catch (JsonProcessingException | RuntimeException e) {
                throw new ConfigException("mcp-security " + name + " is not a valid JSON array of strings: " + s);
            }
            return stringEntries(name, entries);
        }
        return Arrays.stream(s.split(",")).map(String::trim).filter(e -> !e.isEmpty()).toList();
    }

    private static List<String> stringEntries(String name, List<?> entries) {
        return entries.stream().map(entry -> {
            if (!(entry instanceof String text)) throw error(name + " must contain only strings");
            return text;
        }).toList();
    }

    /**
     * Reads a boolean setting: true or false, as a boolean or a string.
     *
     * @param name         the setting, for the error message
     * @param value        the value, or null
     * @param defaultValue the value if it is null
     * @return the boolean
     * @throws ConfigException if the value is not true or false
     */
    static boolean toBoolean(String name, Object value, boolean defaultValue) {
        if (value == null) return defaultValue;
        if (value instanceof Boolean b) return b;
        String s = value.toString().trim();
        if ("true".equalsIgnoreCase(s) || "false".equalsIgnoreCase(s)) return Boolean.parseBoolean(s);
        throw new ConfigException("mcp-security " + name + " must be true or false: " + value);
    }

    public boolean isEnabled() {
        return enabled;
    }

    public List<McpMethodAuth> getMethodAuths() {
        return methodAuths;
    }

    public String getResourceMetadataUrl() {
        return resourceMetadataUrl;
    }
}
