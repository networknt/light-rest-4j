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

import com.networknt.config.ConfigException;
import com.networknt.schema.Schema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpToolFactoryTest {

    // Each kind of endpoint that fails startup, plus an endpoint that is not in the spec.
    // Each case is the /pets@post operation and the exposed endpoint; /pets@get (listPets) is also exposed.
    static Stream<Arguments> endpointsThatFailStartup() {
        return Stream.of(
                Arguments.of("{}", "/pets@post", "has no operationId"),
                Arguments.of("{'operationId': ''}", "/pets@post", "operationId  is not a valid tool name"),
                Arguments.of("{'operationId': 'create pet'}", "/pets@post", "operationId create pet is not a valid tool name"),
                Arguments.of("{'operationId': 'créerAnimal'}", "/pets@post", "operationId créerAnimal is not a valid tool name"),
                Arguments.of("{'operationId': '" + "a".repeat(129) + "'}", "/pets@post", "is not a valid tool name: it must be 1 to 128 characters"),
                Arguments.of("{'operationId': 'listPets'}", "/pets@post", "operationId listPets is also used by another exposed endpoint"),
                Arguments.of("{'operationId': 'createPet', 'requestBody': {'content': {'application/xml': {}}}}",
                        "/pets@post", "its requestBody offers no application/json content type [application/xml]"),
                Arguments.of("{'operationId': 'createPet', 'parameters': [{'name': 'body', 'in': 'query'}]}",
                        "/pets@post", "parameter name body is reserved"),
                Arguments.of("{'operationId': 'createPet', 'parameters': [{'name': 'id', 'in': 'path'}, {'name': 'id', 'in': 'query'}]}",
                        "/pets@post", "two parameters are named id"),
                Arguments.of("{'operationId': 'createPet', 'parameters': [{'name': 'session', 'in': 'cookie'}]}",
                        "/pets@post", "cookie parameter session is not supported"),
                Arguments.of("{'operationId': 'createPet', 'parameters': [{'name': 'Accept-Encoding', 'in': 'header'}]}",
                        "/pets@post", "header parameter Accept-Encoding is not supported: the header is set by openapi-mcp or the HTTP client"),
                Arguments.of("{'operationId': 'createPet', 'parameters': [{'name': 'X-Forwarded-For', 'in': 'header'}]}",
                        "/pets@post", "header parameter X-Forwarded-For is not supported"),
                Arguments.of("{'operationId': 'createPet', 'parameters': [{'name': 'host', 'in': 'header'}]}",
                        "/pets@post", "header parameter host is not supported"),
                Arguments.of("{'operationId': 'createPet', 'parameters': [{'name': 'ids', 'in': 'query', 'explode': false}]}",
                        "/pets@post", "query parameter ids has explode false; only the default explode true is supported"),
                Arguments.of("{'operationId': 'createPet', 'parameters': [{'name': 'ids', 'in': 'query', 'style': 'pipeDelimited'}]}",
                        "/pets@post", "query parameter ids has style pipeDelimited; only the default style form is supported"),
                Arguments.of("{'operationId': 'createPet', 'parameters': [{'name': 'X-Ids', 'in': 'header', 'explode': true}]}",
                        "/pets@post", "header parameter X-Ids has explode true; only the default explode false is supported"),
                Arguments.of("{'operationId': 'createPet', 'parameters': [{'name': 'filter', 'in': 'query', 'content': {'application/json': {}}}]}",
                        "/pets@post", "query parameter filter defines content, which is not supported"),
                Arguments.of("{'operationId': 'createPet'}", "/pets/{id}@get", "it is not in the spec"));
    }

    @ParameterizedTest(name = "{2}")
    @MethodSource
    void endpointsThatFailStartup(String operation, String endpoint, String problem) {
        OpenApiHelper spec = spec("{'paths': {'/pets': {'get': {'operationId': 'listPets'}, 'post': " + operation + "}}}");
        ConfigException e = assertThrows(ConfigException.class,
                () -> McpToolFactory.create(spec, List.of("/pets@get", endpoint)));
        assertTrue(e.getMessage().startsWith("openapi-mcp cannot expose " + endpoint + ": "), e.getMessage());
        assertTrue(e.getMessage().contains(problem), e.getMessage());
    }

    @Test
    void endpointWithBasePathAndParameterRefs() {
        OpenApiHelper spec = spec("""
                {'servers': [{'url': 'https://pets.example.com/v1/'}],
                 'paths': {'/pets/{petId}': {
                   'parameters': [{'$ref': '#/components/parameters/PetId'}, {'name': 'X-Trace', 'in': 'header', 'schema': {'type': 'string'}}],
                   'put': {'operationId': 'updatePet',
                           'parameters': [{'name': 'X-Trace', 'in': 'header', 'required': true, 'schema': {'type': 'integer'}}],
                           'requestBody': {'description': 'The pet.', 'content': {'application/json': {'schema': {'type': 'object'}}}}}}},
                 'components': {'parameters': {'PetId': {'name': 'petId', 'in': 'path', 'required': true, 'schema': {'type': 'string'}}}}}""");
        McpTool tool = McpToolFactory.create(spec, List.of("/v1/pets/{petId}@PUT")).get(0);

        assertEquals("PUT", tool.method());
        assertEquals("/v1/pets/{petId}", tool.path());
        assertEquals(List.of(new McpTool.Parameter("petId", "path"), new McpTool.Parameter("X-Trace", "header")), tool.parameters());
        assertTrue(tool.hasBody());
        assertEquals(json("""
                {'type': 'object',
                 'properties': {'petId': {'type': 'string'}, 'X-Trace': {'type': 'integer'}, 'body': {'type': 'object', 'description': 'The pet.'}},
                 'required': ['petId', 'X-Trace']}"""), tool.definition().get("inputSchema"));
    }

    @Test
    void onlyHeaderOverridesIgnoreCase() {
        OpenApiHelper spec = spec("""
                {'paths': {'/pets': {
                   'parameters': [
                     {'name': 'X-Tenant', 'in': 'header', 'required': true, 'schema': {'type': 'string'}},
                     {'name': 'Tag', 'in': 'query', 'schema': {'type': 'string'}}],
                   'get': {'operationId': 'listPets', 'parameters': [
                     {'name': 'x-tenant', 'in': 'header', 'required': false, 'schema': {'type': 'integer'}},
                     {'name': 'tag', 'in': 'query', 'schema': {'type': 'boolean'}}]}}}}""");
        McpTool tool = McpToolFactory.create(spec, List.of("/pets@get")).get(0);

        assertEquals(json("""
                {'type': 'object', 'properties': {
                   'x-tenant': {'type': 'integer'}, 'Tag': {'type': 'string'}, 'tag': {'type': 'boolean'}}}"""),
                tool.definition().get("inputSchema"));
        assertEquals(List.of(new McpTool.Parameter("x-tenant", "header"), new McpTool.Parameter("Tag", "query"),
                new McpTool.Parameter("tag", "query")), tool.parameters());
    }

    @Test
    void serverVariableInBasePath() {
        OpenApiHelper spec = spec("""
                {'servers': [{'url': 'https://api.example.com/{version}', 'variables': {'version': {'default': 'v1'}}}],
                 'paths': {'/pets': {'get': {'operationId': 'listPets'}}}}""");
        ConfigException e = assertThrows(ConfigException.class, () -> McpToolFactory.create(spec, List.of("/{version}/pets@get")));
        assertEquals("openapi-mcp cannot expose /{version}/pets@get: the base path /{version} of the spec's first servers URL "
                + "has a server variable, which is not supported", e.getMessage());
    }

    @Test
    void longestToolName() {
        String name = "admin.pets-v2_" + "x".repeat(114);
        OpenApiHelper spec = spec("{'paths': {'/pets': {'get': {'operationId': '" + name + "'}}}}");
        assertEquals(name, McpToolFactory.create(spec, List.of("/pets@get")).get(0).name());
    }

    @Test
    void pathTemplateWithoutPathParameter() {
        OpenApiHelper spec = spec("""
                {'paths': {'/pets/{petId}/photos/{photoId}': {'get': {'operationId': 'getPhoto', 'parameters': [
                   {'name': 'petId', 'in': 'path', 'required': true, 'schema': {'type': 'string'}},
                   {'name': 'photoId', 'in': 'query', 'schema': {'type': 'string'}}]}}}}""");
        ConfigException e = assertThrows(ConfigException.class,
                () -> McpToolFactory.create(spec, List.of("/pets/{petId}/photos/{photoId}@get")));
        assertEquals("openapi-mcp cannot expose /pets/{petId}/photos/{photoId}@get: its path has {photoId}, but no path parameter photoId",
                e.getMessage());
    }

    @Test
    void defaultSerializationWrittenOut() {
        OpenApiHelper spec = spec("""
                {'paths': {'/pets/{petId}': {'get': {'operationId': 'getPet', 'parameters': [
                   {'name': 'petId', 'in': 'path', 'required': true, 'style': 'simple', 'explode': false, 'schema': {'type': 'string'}},
                   {'name': 'tags', 'in': 'query', 'style': 'form', 'explode': true, 'schema': {'type': 'array', 'items': {'type': 'string'}}},
                   {'name': 'X-Ids', 'in': 'header', 'style': 'simple', 'explode': false, 'schema': {'type': 'string'}}]}}}}""");
        McpTool tool = McpToolFactory.create(spec, List.of("/pets/{petId}@get")).get(0);
        assertEquals(List.of(new McpTool.Parameter("petId", "path"), new McpTool.Parameter("tags", "query"), new McpTool.Parameter("X-Ids", "header")),
                tool.parameters());
    }

    @Test
    void ignoredHeaderParameters() {
        OpenApiHelper spec = spec("""
                {'paths': {'/pets': {'get': {'operationId': 'listPets', 'parameters': [
                   {'name': 'Authorization', 'in': 'header', 'required': true, 'schema': {'type': 'string'}},
                   {'name': 'accept', 'in': 'header', 'schema': {'type': 'string'}},
                   {'name': 'Content-Type', 'in': 'header', 'schema': {'type': 'string'}},
                   {'name': 'Transfer-Encoding', 'in': 'header', 'schema': {'type': 'string'}},
                   {'name': 'te', 'in': 'header', 'schema': {'type': 'string'}},
                   {'name': 'Keep-Alive', 'in': 'header', 'schema': {'type': 'string'}},
                   {'name': 'Trailer', 'in': 'header', 'schema': {'type': 'string'}},
                   {'name': 'Proxy-Connection', 'in': 'header', 'schema': {'type': 'string'}},
                   {'name': 'Authorization', 'in': 'query', 'schema': {'type': 'string'}},
                   {'name': 'X-Locale', 'in': 'header', 'schema': {'type': 'string'}}]}}}}""");
        McpTool tool = McpToolFactory.create(spec, List.of("/pets@get")).get(0);

        assertEquals(List.of(new McpTool.Parameter("Authorization", "query"), new McpTool.Parameter("X-Locale", "header")), tool.parameters());
        assertEquals(json("{'type': 'object', 'properties': {'Authorization': {'type': 'string'}, 'X-Locale': {'type': 'string'}}}"),
                tool.definition().get("inputSchema"));
    }

    @Test
    void schemaRefs() {
        OpenApiHelper spec = spec("""
                {'paths': {'/pets': {'post': {'operationId': 'createPet', 'requestBody': {'content': {'application/json': {'schema': {
                   'type': 'object',
                   'example': {'$ref': 'x.json'},
                   'x-note': {'$ref': 'y.json'},
                   'properties': {
                     '$ref': {'type': 'string', 'default': {'$ref': 'z.json'}},
                     'example': {'$ref': '#/components/schemas/A'},
                     'tags': {'type': 'array', 'items': {'$ref': '#/components/schemas/A'}, 'enum': [{'$ref': 'w.json'}]}}}}}}}}},
                 'components': {'schemas': {'A': {'allOf': [{'$ref': '#/components/schemas/B'}]}, 'B': {'type': 'string'}}}}""");
        McpTool tool = McpToolFactory.create(spec, List.of("/pets@post")).get(0);

        assertEquals(json("""
                {'type': 'object',
                 'properties': {'body': {
                   'type': 'object',
                   'example': {'$ref': 'x.json'},
                   'x-note': {'$ref': 'y.json'},
                   'properties': {
                     '$ref': {'type': 'string', 'default': {'$ref': 'z.json'}},
                     'example': {'$ref': '#/$defs/A'},
                     'tags': {'type': 'array', 'items': {'$ref': '#/$defs/A'}, 'enum': [{'$ref': 'w.json'}]}}}},
                 '$defs': {'A': {'allOf': [{'$ref': '#/$defs/B'}]}, 'B': {'type': 'string'}}}"""), tool.definition().get("inputSchema"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"#/components/schemas/A/properties/n", "#/components/schemas/Missing", "#/components/parameters/P"})
    void schemaRefsThatFailStartup(String ref) {
        OpenApiHelper spec = spec("""
                {'paths': {'/pets': {'post': {'operationId': 'createPet', 'requestBody': {'content': {'application/json': {'schema': {
                   'type': 'object', 'properties': {'n': {'$ref': '%s'}}}}}}}}},
                 'components': {'schemas': {'A': {'type': 'object', 'properties': {'n': {'type': 'string'}}}},
                                'parameters': {'P': {'name': 'p', 'in': 'query'}}}}""".formatted(ref));
        ConfigException e = assertThrows(ConfigException.class, () -> McpToolFactory.create(spec, List.of("/pets@post")));
        assertEquals("openapi-mcp cannot expose /pets@post: its schema $ref " + ref
                + " is not a reference to a component schema (#/components/schemas/<name>)", e.getMessage());
    }

    @Test
    void readOnlyPropertiesAreNotRequired() {
        OpenApiHelper spec = spec("""
                {'paths': {'/pets': {'post': {'operationId': 'createPet', 'requestBody': {'required': true, 'content': {'application/json': {'schema': {
                   '$ref': '#/components/schemas/Pet'}}}}}}},
                 'components': {'schemas': {
                   'Pet': {'type': 'object', 'required': ['id', 'name', 'owner'], 'properties': {
                     'id': {'type': 'integer', 'readOnly': true}, 'name': {'type': 'string'}, 'tag': {'type': 'string', 'format': 'uuid'}, 'owner': {'$ref': '#/components/schemas/Owner'}}},
                   'Owner': {'type': 'object', 'readOnly': true, 'required': ['id'], 'properties': {'id': {'type': 'integer', 'readOnly': true}}}}}}""");
        McpTool tool = McpToolFactory.create(spec, List.of("/pets@post")).get(0);

        JsonNode defs = ((JsonNode) tool.definition().get("inputSchema")).get("$defs");
        assertEquals(json("['name']"), defs.get("Pet").get("required"));
        assertFalse(defs.get("Owner").has("required"));
        Schema schema = OpenApiMcpHandler.compileInputSchema(tool);
        assertEquals(List.of(), schema.validate(json("{'body': {'name': 'Rex'}}")));
        assertEquals(List.of(), schema.validate(json("{'body': {'id': 1, 'name': 'Rex', 'owner': {}}}")));
        // format is not checked, as on the REST path.
        assertEquals(List.of(), schema.validate(json("{'body': {'name': 'Rex', 'tag': 'not-a-uuid'}}")));
    }

    @Test
    void discriminatorSelectsTheBranch() {
        OpenApiHelper spec = spec("""
                {'paths': {'/pets': {'post': {'operationId': 'createPet', 'requestBody': {'content': {'application/json': {'schema': {
                   'oneOf': [{'$ref': '#/components/schemas/Cat'}, {'$ref': '#/components/schemas/Dog'}],
                   'discriminator': {'propertyName': 'petType', 'mapping': {'cat': '#/components/schemas/Cat', 'kitty': 'Cat'}}}}}}}}},
                 'components': {'schemas': {
                   'Pet': {'type': 'object', 'required': ['petType'], 'properties': {'petType': {'type': 'string'}}},
                   'Cat': {'allOf': [{'$ref': '#/components/schemas/Pet'}, {'type': 'object', 'properties': {'meow': {'type': 'boolean'}}}]},
                   'Dog': {'allOf': [{'$ref': '#/components/schemas/Pet'}, {'type': 'object', 'properties': {'bark': {'type': 'boolean'}}}]}}}}""");
        McpTool tool = McpToolFactory.create(spec, List.of("/pets@post")).get(0);

        assertEquals(json("""
                {'oneOf': [
                  {'type': 'object', 'required': ['petType'], 'properties': {'petType': {'enum': ['cat', 'kitty']}}, 'allOf': [{'$ref': '#/$defs/Cat'}]},
                  {'type': 'object', 'required': ['petType'], 'properties': {'petType': {'enum': ['Dog']}}, 'allOf': [{'$ref': '#/$defs/Dog'}]}]}"""),
                ((JsonNode) tool.definition().get("inputSchema")).get("properties").get("body"));
        Schema schema = OpenApiMcpHandler.compileInputSchema(tool);
        // Cat and Dog overlap, so without the discriminator a body that is valid for both would fail the oneOf.
        assertEquals(List.of(), schema.validate(json("{'body': {'petType': 'cat'}}")));
        assertEquals(List.of(), schema.validate(json("{'body': {'petType': 'Dog', 'bark': true}}")));
        // Valid for Dog, but petType selects Cat.
        assertFalse(schema.validate(json("{'body': {'petType': 'cat', 'meow': 'x'}}")).isEmpty());
        // Cat has mapping keys, so its schema name is not a value.
        assertFalse(schema.validate(json("{'body': {'petType': 'Cat'}}")).isEmpty());
        assertFalse(schema.validate(json("{'body': {'petType': 'Fish'}}")).isEmpty());
    }

    @Test
    void readOnlyThroughRefChainsAndAllOf() {
        OpenApiHelper spec = spec("""
                {'paths': {'/pets': {'post': {'operationId': 'createPet', 'requestBody': {'content': {'application/json': {'schema': {
                   'type': 'object', 'required': ['id', 'wrapped', 'name'],
                   'properties': {
                     'id': {'$ref': '#/components/schemas/Alias'},
                     'wrapped': {'allOf': [{'$ref': '#/components/schemas/Id'}], 'description': 'An ID.'},
                     'name': {'type': 'string'}}}}}}}}},
                 'components': {'schemas': {'Alias': {'$ref': '#/components/schemas/Id'}, 'Id': {'type': 'integer', 'readOnly': true}}}}""");
        McpTool tool = McpToolFactory.create(spec, List.of("/pets@post")).get(0);

        assertEquals(json("['name']"), ((JsonNode) tool.definition().get("inputSchema")).get("properties").get("body").get("required"));
    }

    @ParameterizedTest(name = "{1}")
    @MethodSource
    void sameValueCyclesFailStartup(String schemas, String cycle) {
        OpenApiHelper spec = spec("""
                {'paths': {'/pets': {'post': {'operationId': 'createPet', 'requestBody': {'content': {'application/json': {'schema': {
                   'type': 'object', 'properties': {'a': {'$ref': '#/components/schemas/A'}}}}}}}}},
                 'components': {'schemas': %s}}""".formatted(schemas));
        ConfigException e = assertThrows(ConfigException.class, () -> McpToolFactory.create(spec, List.of("/pets@post")));
        assertEquals("openapi-mcp cannot expose /pets@post: its schema A refers to itself through " + cycle
                + " without a property or array item in between", e.getMessage());
    }

    static Stream<Arguments> sameValueCyclesFailStartup() {
        return Stream.of(
                Arguments.of("{'A': {'$ref': '#/components/schemas/B'}, 'B': {'$ref': '#/components/schemas/A'}}", "A -> B -> A"),
                Arguments.of("{'A': {'allOf': [{'$ref': '#/components/schemas/B'}]}, 'B': {'anyOf': [{'not': {'$ref': '#/components/schemas/A'}}]}}", "A -> B -> A"));
    }

    @Test
    void recursionThroughPropertiesAndItems() {
        OpenApiHelper spec = spec("""
                {'paths': {'/pets': {'post': {'operationId': 'createPet', 'requestBody': {'content': {'application/json': {'schema': {
                   '$ref': '#/components/schemas/Node'}}}}}}},
                 'components': {'schemas': {'Node': {'type': 'object', 'properties': {
                   'next': {'$ref': '#/components/schemas/Node'}, 'children': {'type': 'array', 'items': {'$ref': '#/components/schemas/Node'}}}}}}}""");
        Schema schema = OpenApiMcpHandler.compileInputSchema(McpToolFactory.create(spec, List.of("/pets@post")).get(0));

        assertEquals(List.of(), schema.validate(json("{'body': {'next': {'children': [{}, {'next': {}}]}}}")));
        assertFalse(schema.validate(json("{'body': {'next': {'children': [1]}}}")).isEmpty());
    }

    @Test
    void numbersOutsideTheLongRange() {
        OpenApiHelper spec = spec("""
                {'paths': {'/pets': {'post': {'operationId': 'createPet', 'requestBody': {'content': {'application/json': {'schema': {
                   'type': 'object', 'properties': {
                     'n': {'anyOf': [{'type': 'integer', 'minimum': 0}, {'type': 'number'}]},
                     'm': {'type': 'integer', 'maximum': 10, 'exclusiveMaximum': true}}}}}}}}}}""");
        Schema schema = OpenApiMcpHandler.compileInputSchema(McpToolFactory.create(spec, List.of("/pets@post")).get(0));

        // json-schema-validator's own minimum throws for 1e20 against an integer bound, which aborted the anyOf.
        assertEquals(List.of(), schema.validate(OpenApiMcpHandler.MAPPER.readTree("{\"body\": {\"n\": 1e20}}")));
        assertEquals(List.of(), schema.validate(OpenApiMcpHandler.MAPPER.readTree("{\"body\": {\"n\": -1e400, \"m\": 9}}")));
        assertEquals("[$.body.m: must have a maximum value of 10]",
                schema.validate(OpenApiMcpHandler.MAPPER.readTree("{\"body\": {\"m\": 10}}")).toString());
        assertEquals("[$.body.m: must have a maximum value of 10]",
                schema.validate(OpenApiMcpHandler.MAPPER.readTree("{\"body\": {\"m\": 100000000000000000000}}")).toString());
    }

    @Test
    void discriminatorMappingKeysAreReserved() {
        // The mapping gives Cat the key Dog, so the Dog schema has no value left and cannot be selected.
        OpenApiHelper spec = spec(discriminatorSpec("'mapping': {'Dog': '#/components/schemas/Cat'}", "{'type': 'string'}"));
        McpTool tool = McpToolFactory.create(spec, List.of("/pets@post")).get(0);

        assertEquals(json("""
                {'oneOf': [{'type': 'object', 'required': ['kind'], 'properties': {'kind': {'enum': ['Dog']}}, 'allOf': [{'$ref': '#/$defs/Cat'}]}]}"""),
                ((JsonNode) tool.definition().get("inputSchema")).get("properties").get("body"));
        Schema schema = OpenApiMcpHandler.compileInputSchema(tool);
        assertEquals(List.of(), schema.validate(json("{'body': {'kind': 'Dog'}}")));
        // Cat declares no type, so without the branch's type a value that is not an object would match it.
        assertFalse(schema.validate(json("{'body': 'Dog'}")).isEmpty());
        assertFalse(schema.validate(json("{'body': null}")).isEmpty());
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"{'type': 'integer'}", "{'allOf': [{'$ref': '#/components/schemas/Kind'}]}", "{'$ref': '#/components/schemas/Kind'}"})
    void discriminatorValuesHaveThePropertyType(String kind) {
        OpenApiHelper spec = spec(discriminatorSpec("'mapping': {'1': '#/components/schemas/Cat', '2': 'Dog'}", kind));
        McpTool tool = McpToolFactory.create(spec, List.of("/pets@post")).get(0);

        JsonNode branches = ((JsonNode) tool.definition().get("inputSchema")).get("properties").get("body").get("oneOf");
        assertEquals(json("[1]"), branches.get(0).get("properties").get("kind").get("enum"));
        assertEquals(json("[2]"), branches.get(1).get("properties").get("kind").get("enum"));
        Schema schema = OpenApiMcpHandler.compileInputSchema(tool);
        assertEquals(List.of(), schema.validate(json("{'body': {'kind': 2}}")));
        assertFalse(schema.validate(json("{'body': {'kind': '2'}}")).isEmpty());
    }

    @ParameterizedTest(name = "{2}")
    @MethodSource
    void discriminatorsThatFailStartup(String mapping, String kind, String problem) {
        OpenApiHelper spec = spec(discriminatorSpec(mapping, kind));
        ConfigException e = assertThrows(ConfigException.class, () -> McpToolFactory.create(spec, List.of("/pets@post")));
        assertEquals("openapi-mcp cannot expose /pets@post: " + problem, e.getMessage());
    }

    static Stream<Arguments> discriminatorsThatFailStartup() {
        return Stream.of(
                Arguments.of("'mapping': {'1': '#/components/schemas/Cat'}", "{'type': 'integer'}",
                        "its discriminator value Dog is not a valid integer for property kind"),
                Arguments.of("'mapping': {'1': '#/components/schemas/Cat'}", "{'type': 'object'}",
                        "its discriminator property kind has type object; only string, integer, number and boolean are supported"),
                Arguments.of("'mapping': {'1': '#/components/schemas/Cat', '1.0': '#/components/schemas/Dog'}", "{'type': 'number'}",
                        "its discriminator value 1.0 for Dog equals a value for Cat, so it cannot select one of them"));
    }

    /**
     * A spec whose createPet body is a oneOf of Cat and Dog with a discriminator on kind. Cat declares kind itself,
     * with no type, and Dog declares it through allOf a base schema.
     */
    private static String discriminatorSpec(String mapping, String kind) {
        return """
                {'paths': {'/pets': {'post': {'operationId': 'createPet', 'requestBody': {'content': {'application/json': {'schema': {
                   'oneOf': [{'$ref': '#/components/schemas/Cat'}, {'$ref': '#/components/schemas/Dog'}],
                   'discriminator': {'propertyName': 'kind', %s}}}}}}}},
                 'components': {'schemas': {
                   'Kind': {'type': 'integer'},
                   'Pet': {'type': 'object', 'required': ['kind'], 'properties': {'kind': %s}},
                   'Cat': {'required': ['kind'], 'properties': {'kind': %s}},
                   'Dog': {'allOf': [{'$ref': '#/components/schemas/Pet'}]}}}}""".formatted(mapping, kind, kind);
    }

    private static OpenApiHelper spec(String json) {
        return new OpenApiHelper("{'openapi': '3.0.0', 'info': {'title': 't', 'version': '1'}, ".replace('\'', '"') + json.substring(1).replace('\'', '"'));
    }

    private static JsonNode json(String json) {
        return JsonMapper.builder().build().readTree(json.replace('\'', '"'));
    }
}
