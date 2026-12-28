package com.networknt.openapi;

import io.undertow.server.HttpServerExchange;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;

class PathParameterValidationTest {
    private static final String TEMPLATE = "/users/{id}/orders/{orderId}";
    private static final String SPEC = """
            openapi: 3.0.3
            info: {title: Path validation, version: '1'}
            paths:
              /users/{id}/orders/{orderId}:
                get:
                  parameters:
                    - {name: id, in: path, required: true, schema: {type: string, pattern: '^u[0-9]+$'}}
                    - {name: orderId, in: path, required: true, schema: {type: string, pattern: '^o[0-9]+$'}}
                  responses:
                    '200': {description: OK}
            """;

    @ParameterizedTest
    @CsvSource({
            "/users/u1/orders/o2,",
            "/users/u1/orders/bad, orderId",
            "/users/bad/orders/o2, id",
            "/users/bad/orders/bad, id"
    })
    void validatesEachParameterUntilTheFirstError(String uri, String invalidParameter) {
        var helper = new OpenApiHelper(SPEC);
        var path = helper.openApi3.getPath(TEMPLATE);
        var operation = new OpenApiOperation(new ApiNormalisedPath(TEMPLATE, ""), path, "get", path.getOperation("get"));
        var validator = new RequestValidator(new SchemaValidator(helper.openApi3), ValidatorConfig.load());
        var status = validator.validateRequest(new ApiNormalisedPath(uri, ""), new HttpServerExchange(null), operation);

        if (invalidParameter == null) {
            assertNull(status);
        } else {
            assertNotNull(status);
            assertEquals("ERR11004", status.getCode());
            assertTrue(status.getDescription().contains(invalidParameter), status.getDescription());
        }
    }
}
