package com.networknt.openapi;

import com.networknt.config.Config;
import com.networknt.config.ConfigException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpSecurityConfigTest {
    private static final Map<String, Object> ANY = Map.of("methods", List.of("*"));

    @AfterEach
    void clear() {
        Config.getInstance().clearConfigCache(McpSecurityConfig.CONFIG_NAME);
    }

    private static McpSecurityConfig load(Object methodAuths) {
        Config.getInstance().putInConfigCache(McpSecurityConfig.CONFIG_NAME, Map.of("methodAuths", methodAuths));
        return McpSecurityConfig.load();
    }

    // methodAuths, and the end of the error message.
    static Stream<Arguments> invalidConfig() {
        return Stream.of(
                Arguments.of(List.of(Map.of("methods", List.of())), "every rule must list methods"),
                Arguments.of(List.of(Map.of("methods", List.of("tools/list")), Map.of("methods", List.of("tools/list", "*"))),
                        "method tools/list is in more than one rule"),
                Arguments.of(List.of(Map.of("methods", List.of("tools/list"))), "a rule for * is required"),
                Arguments.of(List.of(Map.of("methods", List.of("tools/call"), "anonymous", true), ANY),
                        "tools/call and * cannot be anonymous: [tools/call]"),
                Arguments.of(List.of(Map.of("methods", List.of("*"), "anonymous", true)), "tools/call and * cannot be anonymous: [*]"),
                Arguments.of(List.of(Map.of("methods", List.of("tools/list"), "anonymous", true, "audiences", List.of("a")), ANY),
                        "anonymous rule [tools/list] cannot have jwkServiceIds, audiences or issuers"),
                Arguments.of(List.of(Map.of("methods", List.of("*"), "anonymous", "yes")), "anonymous must be true or false: yes"),
                Arguments.of(List.of(Map.of("methods", List.of(List.of("tools/list", "server/discover"))), ANY), "methods"),
                Arguments.of(List.of(Map.of("methods", List.of("*"), "jwkServiceIds", List.of(Map.of("id", "a")))), "jwkServiceIds"),
                Arguments.of(List.of(Map.of("methods", List.of("*"), "audiences", Arrays.asList("aud", null))), "audiences"),
                Arguments.of(List.of(Map.of("methods", List.of("*"), "issuers", List.of(42))), "issuers"),
                Arguments.of(List.of(Map.of("methods", List.of("*"), "audiences", "[\"aud\",false]")), "audiences"),
                Arguments.of(List.of(Map.of("methods", List.of("*"), "audience", "api")), "audience"),
                Arguments.of(List.of(Map.of("methods", List.of("*"), "audiences", List.of())), "audiences"),
                Arguments.of(List.of(Map.of("methods", List.of("*"), "issuers", " ")), "issuers"),
                Arguments.of(List.of(Map.of("methods", List.of("*"), "audiences", List.of("api", " "))), "audiences"),
                Arguments.of("[{\"methods\":[\"*\"],\"issuers\":null}]", "issuers"),
                Arguments.of(List.of("*"), "every rule must be an object: *"),
                Arguments.of("[{\"methods\":", "is not a list of rules or a valid JSON array of rules"));
    }

    @ParameterizedTest
    @MethodSource
    void invalidConfig(Object methodAuths, String message) {
        ConfigException e = assertThrows(ConfigException.class, () -> load(methodAuths));
        assertTrue(e.getMessage().contains(message), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {" garbage", " []"})
    void rejectsTrailingContentInJsonSettings(String suffix) {
        assertThrows(ConfigException.class, () -> load("[{\"methods\":[\"*\"]}]" + suffix));
        assertThrows(ConfigException.class, () -> McpSecurityConfig.toList("audiences", "[\"aud\"]" + suffix));
    }

    @Test
    void rulesFromAJsonStringWithCommaSeparatedLists() {
        McpSecurityConfig config = load("[{\"methods\":\"initialize, tools/list\",\"anonymous\":\"true\"},"
                + "{\"methods\":[\"*\"],\"jwkServiceIds\":\"a,b\",\"audiences\":[\"aud\"],\"verifyScopes\":false}]");
        McpMethodAuth any = config.ruleFor("tools/call");
        assertEquals(List.of("a", "b"), any.getJwkServiceIds());
        assertEquals(List.of("aud"), any.getAudiences());
        assertEquals(false, any.isVerifyScopes());
        assertTrue(config.ruleFor("tools/list").isAnonymous());
        assertSame(any, config.ruleFor(null));
    }

    @Test
    void checksEveryConfiguredKeyServerAtStartup() {
        var rules = load(List.of(Map.of("methods", List.of("initialize"), "anonymous", true),
                Map.of("methods", List.of("*"), "jwkServiceIds", List.of("first", "second"))));
        var error = assertThrows(ConfigException.class,
                () -> McpSecurityHandler.requireJwkServiceIds(rules, Map.of("first", "configured")));
        assertTrue(error.getMessage().contains("second"));
        McpSecurityHandler.requireJwkServiceIds(rules, Map.of("first", "configured", "second", "configured"));
    }

    @Test
    void rejectsUnknownTopLevelSettings() {
        Config.getInstance().putInConfigCache(McpSecurityConfig.CONFIG_NAME, Map.of("methodAuth", List.of(ANY)));
        ConfigException error = assertThrows(ConfigException.class, McpSecurityConfig::load);
        assertTrue(error.getMessage().contains("methodAuth"));
    }

    @Test
    void emptyNeedsATokenForEveryRequest() {
        McpSecurityConfig config = load("");
        McpMethodAuth rule = config.ruleFor("initialize");
        assertEquals(List.of("*"), rule.getMethods());
        assertEquals(false, rule.isAnonymous());
        assertEquals(true, rule.isVerifyScopes());
    }
}
