package com.networknt.openapi;

import com.networknt.openapi.parameter.ParameterDeserializer;
import io.undertow.server.HttpServerExchange;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;

class CompositePathTest {
    @ParameterizedTest
    @CsvSource({
            "{name}.{ext}, report.pdf,",
            "{name}.{ext}, report.v2.png,",
            "{name}.{ext}, report.exe, ext",
            "{name}.{ext}, bad.pdf, name",
            "report-{name}, report-report,",
            "report-{name}, report-bad, name",
            "{name}.json, report.json,",
            "{name}.json, bad.json, name"
    })
    void validatesEachCapture(String segment, String value, String invalid) {
        String template = "/files/" + segment;
        var helper = new OpenApiHelper("""
                openapi: 3.0.3
                info: {title: Files, version: '1'}
                paths:
                  %s:
                    get:
                      parameters:
                        - {name: name, in: path, required: true, schema: {type: string, enum: [report, report.v2]}}
                %s
                      responses:
                        '200': {description: OK}
                """.formatted(template, segment.contains("{ext}")
                ? "        - {name: ext, in: path, required: true, schema: {type: string, enum: [pdf, png]}}" : ""));
        var request = new ApiNormalisedPath("/files/" + value, "");
        var route = helper.findMatchingApiPath(request).orElseThrow();
        var path = helper.openApi3.getPath(template);
        var operation = new OpenApiOperation(route, path, "get", path.getOperation("get"));
        var validator = new RequestValidator(new SchemaValidator(helper.openApi3), ValidatorConfig.load());
        for (boolean deserialize : new boolean[]{false, true}) {
            var exchange = new HttpServerExchange(null);
            if (deserialize) ParameterDeserializer.deserialize(exchange, operation, request);
            var status = validator.validateRequest(request, exchange, operation);
            if (invalid == null) {
                assertNull(status);
            } else {
                assertNotNull(status);
                assertEquals("ERR11004", status.getCode());
                assertTrue(status.getDescription().contains(invalid), status.getDescription());
            }
            if (deserialize && segment.contains("{ext}")) {
                var parsed = OpenApiHandler.getPathParameters(exchange, true);
                assertEquals(value.substring(0, value.lastIndexOf('.')), parsed.get("name"));
                assertEquals(value.substring(value.lastIndexOf('.') + 1), parsed.get("ext"));
            }
        }
    }
}
