package com.networknt.openapi;

import com.networknt.status.Status;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.ServerConnection;
import io.undertow.util.HttpString;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.xnio.OptionMap;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ParameterOverrideTest {
    private static final String SPEC = """
            openapi: 3.0.3
            info: {title: parameter overrides, version: '1'}
            paths:
              /items:
                parameters:
                  - name: X-Tenant
                    in: %s
                    required: true
                    schema: {type: string, enum: [original]}
                  %s
                get:
                  parameters:
                    - name: %s
                      in: %s
                      required: false
                      schema: {type: string, enum: [replacement]}
                  responses:
                    '200': {description: OK}
            """;

    @ParameterizedTest
    @CsvSource({"header, x-tenant", "cookie, X-Tenant"})
    void operationCanMakeRequiredParameterOptional(String location, String name) {
        assertNull(validate(location, name, location, exchange()));
    }

    @ParameterizedTest
    @CsvSource({
            "header, X-Other, header",
            "cookie, Other, cookie",
            "cookie, x-tenant, cookie",
            "header, X-Tenant, cookie",
            "cookie, X-Tenant, header"
    })
    void unrelatedOperationParametersLeavePathRequirementInForce(String location, String name, String otherLocation) {
        Status status = validate(location, name, otherLocation, exchange());
        assertNotNull(status);
        assertEquals("ERR11017", status.getCode());
    }

    @ParameterizedTest
    @CsvSource({"replacement, true", "original, false"})
    void suppliedHeaderUsesOnlyTheOperationSchema(String value, boolean valid) {
        var exchange = exchange();
        exchange.getRequestHeaders().put(new HttpString("X-Tenant"), value);
        Status status = validate("header", "x-tenant", "header", exchange);
        assertEquals(valid, status == null);
    }

    @ParameterizedTest
    @CsvSource({"replacement, true", "original, false"})
    void deserializedCookieUsesOnlyTheOperationSchema(String value, boolean valid) {
        var exchange = exchange();
        exchange.putAttachment(OpenApiHandler.DESERIALIZED_COOKIE_PARAMETERS, Map.of("X-Tenant", value));
        Status status = validate("cookie", "X-Tenant", "cookie", exchange);
        assertEquals(valid, status == null);
    }

    @ParameterizedTest
    @CsvSource({"header", "cookie"})
    void overridingOneParameterKeepsOtherRequirements(String location) {
        String region = "- {name: X-Region, in: %s, required: true, schema: {type: string}}".formatted(location);
        String spec = SPEC.formatted(location, region, "X-Tenant", location);
        Status status = validate(spec, exchange());
        assertNotNull(status);
        assertEquals("ERR11017", status.getCode());
        assertTrue(status.getDescription().contains("X-Region"));
    }

    private static HttpServerExchange exchange() {
        var connection = mock(ServerConnection.class);
        when(connection.getUndertowOptions()).thenReturn(OptionMap.EMPTY);
        return new HttpServerExchange(connection);
    }

    private static Status validate(String location, String name, String otherLocation, HttpServerExchange exchange) {
        return validate(SPEC.formatted(location, "", name, otherLocation), exchange);
    }

    private static Status validate(String spec, HttpServerExchange exchange) {
        var helper = new OpenApiHelper(spec);
        var path = helper.openApi3.getPath("/items");
        var normalized = new ApiNormalisedPath("/items", "");
        var operation = new OpenApiOperation(normalized, path, "get", path.getOperation("get"));
        var validator = new RequestValidator(new SchemaValidator(helper.openApi3), ValidatorConfig.load());
        return validator.validateRequest(normalized, exchange, operation);
    }
}
