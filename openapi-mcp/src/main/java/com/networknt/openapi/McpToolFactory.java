package com.networknt.openapi;

import com.networknt.config.ConfigException;
import com.networknt.jsonoverlay.Overlay;
import com.networknt.oas.model.MediaType;
import com.networknt.oas.model.OpenApi3;
import com.networknt.oas.model.Operation;
import com.networknt.oas.model.Parameter;
import com.networknt.oas.model.Path;
import com.networknt.oas.model.RequestBody;
import com.networknt.oas.model.SecurityParameter;
import com.networknt.oas.model.SecurityRequirement;
import com.networknt.oas.model.impl.MediaTypeImpl;
import com.networknt.oas.model.impl.OpenApi3Impl;
import com.networknt.oas.model.impl.ParameterImpl;
import com.networknt.oas.model.impl.RequestBodyImpl;
import com.networknt.utility.StringUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds the MCP tools for the exposed endpoints of a spec. An endpoint that cannot be exposed fails startup with
 * a {@link ConfigException} naming the endpoint and the problem.
 */
final class McpToolFactory {
    private static final String SCHEMA_REF = "#/components/schemas/";
    private static final String DEFS_REF = "#/$defs/";
    private static final Set<String> LOCATIONS = Set.of("path", "query", "header");
    private static final Set<String> RESERVED_PARAMETER_NAMES = Set.of("body");
    // Header parameters that are left out of the tools, in lowercase: the ones OpenAPI says SHALL be ignored, and the
    // hop-by-hop headers of the connection to the backend, which the HTTP client manages.
    private static final Set<String> IGNORED_HEADER_PARAMETERS = Set.of("accept", "content-type", "authorization",
            "transfer-encoding", "te", "keep-alive", "trailer", "proxy-connection");
    // Header parameters that cannot be tool arguments, in lowercase: openapi-mcp sets Accept-Encoding and the
    // X-Forwarded-* headers itself, and the JDK HTTP client refuses to send the others.
    private static final Set<String> UNSUPPORTED_HEADER_PARAMETERS = Set.of("accept-encoding", "host", "connection", "content-length", "expect", "upgrade");
    private static final String X_FORWARDED_PREFIX = "x-forwarded-";
    // A {name} in a path template.
    private static final Pattern PATH_TEMPLATE = Pattern.compile("\\{([^}]+)}");
    private static final Pattern TOOL_NAME = Pattern.compile("[A-Za-z0-9_.-]{1,128}");
    // Schema keywords whose values are data, not schemas, so a $ref key in them is not a reference.
    private static final Set<String> DATA_KEYWORDS = Set.of("example", "examples", "default", "enum", "const");
    // Schema keywords whose values map names to schemas, so every value is a schema whatever its name.
    private static final Set<String> SCHEMA_MAP_KEYWORDS = Set.of("properties", "patternProperties", "$defs", "definitions", "dependentSchemas");

    // The parsed spec.
    private final OpenApi3 openApi3;
    // The base path of the spec's first servers URL, without a trailing /.
    private final String basePath;
    // The component schemas as written, with their $refs, for copying into a tool's $defs.
    private final JsonNode schemas;
    // The names of the spec's OAuth 2.0 security schemes, whose scopes a tool requires.
    private final List<String> oauth2Names;

    /**
     * Creates a factory for the tools of a spec.
     *
     * @param helper the parsed OpenAPI specification
     */
    private McpToolFactory(OpenApiHelper helper) {
        this.openApi3 = helper.openApi3;
        this.basePath = StringUtils.stripEnd(helper.basePath, "/");
        this.schemas = Overlay.toJson((OpenApi3Impl) openApi3).path("components").path("schemas");
        this.oauth2Names = helper.oauth2Names == null ? List.of() : helper.oauth2Names;
    }

    /**
     * Builds the tools for the endpoints, in the same order.
     *
     * @param helper    the parsed OpenAPI specification
     * @param endpoints the exposed endpoints, as {path}@{method}, where the path includes the base path of the spec
     * @return the tools
     */
    static List<McpTool> create(OpenApiHelper helper, List<String> endpoints) {
        McpToolFactory factory = new McpToolFactory(helper);
        Map<String, McpTool> tools = new LinkedHashMap<>();
        for (String endpoint : endpoints) {
            McpTool tool = factory.convertEndpointToTool(endpoint);
            if (tools.putIfAbsent(tool.name(), tool) != null) {
                throw error(endpoint, "operationId " + tool.name() + " is also used by another exposed endpoint");
            }
        }
        return List.copyOf(tools.values());
    }

    /**
     * Builds the tool for an exposed endpoint.
     *
     * @param endpoint the exposed endpoint, as {path}@{method}, where the path includes the base path of the spec
     * @return the tool
     * @throws ConfigException if the endpoint cannot be exposed
     */
    private McpTool convertEndpointToTool(final String endpoint) {
        // OpenApiHelper keeps a server variable in the base path as written, and nothing fills it in.
        if (basePath.contains("{")) {
            throw error(endpoint, "the base path " + basePath + " of the spec's first servers URL has a server variable, which is not supported");
        }
        final var openapiPath = StringUtils.substringBeforeLast(endpoint, "@");
        final var openapiMethod = StringUtils.substringAfterLast(endpoint, "@").toLowerCase(Locale.ROOT);
        final var pathItem = openapiPath.startsWith(basePath) ? openApi3.getPath(openapiPath.substring(basePath.length())) : null;
        final var operation = pathItem == null ? null : pathItem.getOperation(openapiMethod);
        mcpEndpointCheck(operation, endpoint);

        McpTool tool = new OpenApiMcpToolBuilder(schemas, endpoint, openapiPath, openapiMethod, operation)
                .withRequestBody(operation.getRequestBody())
                .withParameters(parameters(pathItem, operation))
                .build(scopes(operation));
        pathTemplateCheck(endpoint, openapiPath.substring(basePath.length()), tool.parameters());
        return tool;
    }

    /**
     * The scopes an operation requires, found the way light-rest-4j's JwtVerifyHandler finds them for the REST
     * path: from the first of the operation's security requirements that names an OAuth 2.0 scheme.
     *
     * @param operation the operation
     * @return the scopes, any one of which is enough; empty if the operation requires none
     */
    private List<String> scopes(Operation operation) {
        if (operation.getSecurityRequirements() == null) return List.of();
        for (SecurityRequirement requirement : operation.getSecurityRequirements()) {
            for (String oauth2Name : oauth2Names) {
                SecurityParameter parameter = requirement.getRequirement(oauth2Name);
                if (parameter != null && parameter.getParameters() != null) return List.copyOf(parameter.getParameters());
            }
        }
        return List.of();
    }

    /**
     * Checks that every {name} in the path has a path parameter to fill it. Only the spec's path is checked; a base
     * path with a server variable fails startup before this check.
     *
     * @param endpoint   the exposed endpoint, as {path}@{method}
     * @param path       the path, as the key under paths
     * @param parameters the tool's parameters
     * @throws ConfigException if a {name} has no path parameter
     */
    private static void pathTemplateCheck(String endpoint, String path, List<McpTool.Parameter> parameters) {
        Matcher matcher = PATH_TEMPLATE.matcher(path);
        while (matcher.find()) {
            if (!parameters.contains(new McpTool.Parameter(matcher.group(1), "path")))
                throw error(endpoint, "its path has {" + matcher.group(1) + "}, but no path parameter " + matcher.group(1));
        }
    }

    /**
     * Builds the tool for one operation: its definition for tools/list, and what McpToolCaller needs to call the
     * backend. Call withRequestBody and withParameters, then build. A builder builds one tool.
     */
    private static class OpenApiMcpToolBuilder {
        final JsonNode schemas;
        final Map<String, Object> toolDefinition = new LinkedHashMap<>();
        final List<McpTool.Parameter> toolParameters = new ArrayList<>();
        final String toolName;
        final String endpoint;
        final String openapiPath;
        final String openapiMethod;
        boolean hasBody = false;
        final ObjectNode toolProperties = JsonNodeFactory.instance.objectNode();
        final ArrayNode toolRequiredFields = JsonNodeFactory.instance.arrayNode();
        final ObjectNode toolDefs = JsonNodeFactory.instance.objectNode();

        /**
         * Starts a tool for an operation. The tool's name is the operationId, and its description is the operation's
         * description, if it has one.
         *
         * @param schemas       the component schemas of the spec, for copying into the tool's $defs
         * @param endpoint      the exposed endpoint, as {path}@{method}, used in error messages
         * @param openapiPath   the endpoint path, including the base path, with a {name} placeholder for each path parameter
         * @param openapiMethod the HTTP method, in lowercase
         * @param operation     the operation, which has an operationId
         */
        OpenApiMcpToolBuilder(final JsonNode schemas, final String endpoint, final String openapiPath,
                              final String openapiMethod, final Operation operation) {
            this.schemas = schemas;
            this.endpoint = endpoint;
            this.openapiPath = openapiPath;
            this.openapiMethod = openapiMethod;
            this.toolName = operation.getOperationId();
            this.toolDefinition.put("name", toolName);
            if (operation.getDescription() instanceof String description)
                this.toolDefinition.put("description", description);
        }

        /**
         * Adds the request body, if the operation has one, as the body property of the input schema.
         *
         * @param requestBody the operation's request body, which may be absent
         * @return this builder
         * @throws ConfigException if the request body does not offer application/json
         */
        OpenApiMcpToolBuilder withRequestBody(RequestBody requestBody) {
            this.hasBody = Overlay.isPresent((RequestBodyImpl) requestBody);
            if (this.hasBody) {
                this.resolveMcpToolBody(requestBody);
            }
            return this;
        }

        /**
         * Adds each parameter as a top-level property of the input schema.
         *
         * @param parameters the path item and operation parameters, merged
         * @return this builder
         * @throws ConfigException if a parameter is not in the path, query or header, is named body, has the same
         *                         name as another parameter, is a header that openapi-mcp or the HTTP client sets,
         *                         or is not serialized the OpenAPI default way
         */
        OpenApiMcpToolBuilder withParameters(Collection<Parameter> parameters) {
            for (Parameter parameter : parameters) {
                this.resolveMcpToolParameter(parameter);
            }
            return this;
        }

        /**
         * Converts the OpenAPI parameter into an MCP tool parameter.
         *
         * @param parameter the OpenAPI parameter
         */
        private void resolveMcpToolParameter(final Parameter parameter) {
            String parameterIn = parameter.getIn();
            String parameterName = parameter.getName();
            mcpParameterCheck(toolProperties, endpoint, parameterIn, parameterName);

            JsonNode written = Overlay.toJson((ParameterImpl) parameter);
            serializationCheck(endpoint, parameterIn, parameterName, written);
            JsonNode schema = written.path("schema");
            var resolvedParameter = property(schema);

            if (parameter.getDescription() instanceof String description)
                resolvedParameter.put("description", description);

            toolProperties.set(parameterName, resolvedParameter);
            if (Boolean.TRUE.equals(parameter.getRequired()))
                toolRequiredFields.add(parameterName);

            toolParameters.add(new McpTool.Parameter(parameterName, parameterIn));
        }

        /**
         * Converts the OpenAPI request body into an MCP tool body.
         * The OpenAPI request body is expected to be of type application/json.
         *
         * @param openapiRequestBody the OpenAPI request body
         */
        private void resolveMcpToolBody(final RequestBody openapiRequestBody) {

            // Right now we only support application/json body types
            MediaType json = openapiRequestBody.getContentMediaTypes().get("application/json");
            if (json == null) {
                throw error(endpoint, "its requestBody offers no application/json content type " + openapiRequestBody.getContentMediaTypes().keySet());
            }

            var schema = Overlay.toJson((MediaTypeImpl) json).path("schema");
            var resolvedBody = property(schema);

            if (openapiRequestBody.getDescription() instanceof String description)
                resolvedBody.put("description", description);

            toolProperties.set("body", resolvedBody);

            if (Boolean.TRUE.equals(openapiRequestBody.getRequired()))
                toolRequiredFields.add("body");
        }

        /**
         * A property of the input schema for a parameter or request body schema.
         *
         * @param schema the schema, or a missing node if there is none
         * @return a copy of the schema, or an empty schema if there is none
         */
        private ObjectNode property(JsonNode schema) {
            return schema.isObject() ? copy(schema) : JsonNodeFactory.instance.objectNode();
        }

        /**
         * Copies a schema as written, except that each #/components/schemas/X reference becomes #/$defs/X, and X
         * (with whatever it references) is copied into toolDefs. OpenAPI limits schema names to A-Z, a-z, 0-9, ., -
         * and _, so X needs no JSON pointer escaping.
         *
         * @param schema the schema to copy
         * @return the copy
         * @throws ConfigException if the schema has a $ref that is not to a component schema
         */
        private ObjectNode copy(JsonNode schema) {
            ObjectNode copy = (ObjectNode) schema.deepCopy();
            rewriteRefs(copy);
            return copy;
        }

        /**
         * Rewrites the $refs of a schema and of the schemas in it, after adapting each schema to a request (see
         * {@link #dropReadOnlyRequired} and {@link #expandDiscriminator}). The values of {@link #DATA_KEYWORDS} and
         * of x- extensions are data, so they are left as they are.
         *
         * @param schema the schema, which is changed
         */
        private void rewriteRefs(ObjectNode schema) {
            dropReadOnlyRequired(schema);
            expandDiscriminator(schema);
            JsonNode ref = schema.get("$ref");
            if (ref != null && ref.isString()) schema.put("$ref", defsRef(ref.stringValue()));
            for (Map.Entry<String, JsonNode> field : schema.properties()) {
                String keyword = field.getKey();
                if (keyword.equals("$ref") || DATA_KEYWORDS.contains(keyword) || keyword.startsWith("x-")) continue;
                if (SCHEMA_MAP_KEYWORDS.contains(keyword)) {
                    field.getValue().values().forEach(this::rewriteRefsIn);
                } else {
                    rewriteRefsIn(field.getValue());
                }
            }
        }

        /**
         * Removes readOnly properties from a schema's required list: OpenAPI 3.0 applies required to them only in
         * responses, and tool arguments are a request. The required list is removed if nothing is left in it.
         *
         * @param schema the schema as written, which is changed
         */
        private void dropReadOnlyRequired(ObjectNode schema) {
            if (!(schema.get("required") instanceof ArrayNode required)) return;
            JsonNode properties = schema.path("properties");
            for (int i = required.size() - 1; i >= 0; i--) {
                JsonNode property = properties.path(required.get(i).stringValue(""));
                if (find(property, s -> s.path("readOnly").asBoolean(false) ? Boolean.TRUE : null) != null)
                    required.remove(i);
            }
            if (required.isEmpty()) schema.remove("required");
        }

        /**
         * The first non-null result of a function applied to a schema and then, in order, to each schema in its
         * allOf, following component schema $refs. A $ref's siblings are ignored in OpenAPI 3.0, and a schema is the
         * combination of its allOf schemas, so a keyword found in any of them applies to it.
         *
         * @param schema   the schema, as written in the spec
         * @param function the function, which returns null if the schema does not have what is looked for
         * @param <T>      the result type
         * @return the result, or null if no schema has it
         */
        private <T> T find(JsonNode schema, Function<JsonNode, T> function) {
            return find(schema, function, Collections.newSetFromMap(new IdentityHashMap<>()));
        }

        private <T> T find(JsonNode schema, Function<JsonNode, T> function, Set<JsonNode> visited) {
            schema = resolve(schema);
            if (!visited.add(schema)) return null;
            T result = function.apply(schema);
            for (JsonNode part : schema.path("allOf").values()) {
                if (result != null) break;
                result = find(part, function, visited);
            }
            return result;
        }

        /**
         * A schema with its chain of component schema $refs followed, as written in the spec.
         *
         * @param schema the schema
         * @return the schema the chain ends at, or the last one before a $ref that repeats
         */
        private JsonNode resolve(JsonNode schema) {
            Set<String> visited = new HashSet<>();
            String ref = schema.path("$ref").stringValue("");
            while (ref.startsWith(SCHEMA_REF) && visited.add(ref)) {
                JsonNode target = schemas.path(ref.substring(SCHEMA_REF.length()));
                if (target.isMissingNode()) break;
                schema = target;
                ref = schema.path("$ref").stringValue("");
            }
            return schema;
        }

        /**
         * Expands a oneOf or anyOf with a discriminator into a oneOf whose branches each require the discriminator
         * property to have one of that branch's values, so that the branch is selected by the discriminator, as in
         * OpenAPI, even when the subschemas overlap. A subschema's values are its mapping keys or, if it has none,
         * its schema name unless that is a mapping key of another subschema, so that the model is offered only the
         * values the backend maps; a subschema left without values cannot be selected and is left out. The values
         * have the discriminator property's declared type (string if none is declared). Each branch requires an
         * object, so that a value without the discriminator property cannot match a subschema with no type. The
         * discriminator is removed, since the branches express it. A discriminator that is not next to a oneOf or
         * anyOf of component schema $refs (e.g. on a base schema) is left as it is.
         *
         * @param schema the schema as written, which is changed
         * @throws ConfigException if the discriminator property is not a string, integer, number or boolean, a
         *                         value is not of its type, or two subschemas have equal values (e.g. 1 and 1.0)
         */
        private void expandDiscriminator(ObjectNode schema) {
            String keyword = schema.has("oneOf") ? "oneOf" : "anyOf";
            String property = schema.path("discriminator").path("propertyName").stringValue(null);
            if (property == null || !schema.path(keyword).isArray()) return;
            Map<String, Set<String>> values = new LinkedHashMap<>(); // by $ref
            for (JsonNode option : schema.get(keyword)) {
                String ref = option.path("$ref").stringValue("");
                if (!ref.startsWith(SCHEMA_REF)) return;
                values.put(ref, new LinkedHashSet<>());
            }
            Set<String> mappingKeys = new HashSet<>();
            for (Map.Entry<String, JsonNode> mapping : schema.get("discriminator").path("mapping").properties()) {
                mappingKeys.add(mapping.getKey());
                // A mapping value is a $ref or a schema name.
                String target = mapping.getValue().stringValue("");
                Set<String> refValues = values.get(target.startsWith("#") ? target : SCHEMA_REF + target);
                if (refValues != null) refValues.add(mapping.getKey());
            }
            ArrayNode branches = JsonNodeFactory.instance.arrayNode();
            Map<String, String> nameByValue = new HashMap<>(); // the subschema name of each value, as compared
            for (Map.Entry<String, Set<String>> entry : values.entrySet()) {
                String ref = entry.getKey();
                String name = ref.substring(SCHEMA_REF.length());
                Set<String> names = entry.getValue();
                if (names.isEmpty() && !mappingKeys.contains(name)) names.add(name);
                if (names.isEmpty()) continue;
                String type = declaredType(schemas.path(name), property);
                if (type == null) type = declaredType(schema, property);
                ObjectNode branch = branches.addObject().put("type", "object");
                branch.putArray("required").add(property);
                ArrayNode allowed = branch.putObject("properties").putObject(property).putArray("enum");
                for (String value : names) {
                    JsonNode node = discriminatorValue(property, type, value);
                    // Numbers are equal in an enum if their values are, e.g. 1 and 1.0.
                    String compared = node.isNumber() ? node.decimalValue().stripTrailingZeros().toString() : node.toString();
                    String other = nameByValue.putIfAbsent(compared, name);
                    if (other == null) allowed.add(node);
                    else if (!other.equals(name)) throw error(endpoint, "its discriminator value " + value + " for "
                            + name + " equals a value for " + other + ", so it cannot select one of them");
                }
                branch.putArray("allOf").addObject().put("$ref", ref);
            }
            if (branches.isEmpty()) return;
            schema.remove(List.of(keyword, "discriminator"));
            schema.set("oneOf", branches);
        }

        /**
         * The declared type of a property of a schema, found through allOf and component schema $refs, both in the
         * schema and in the property's own schema.
         *
         * @param schema   the schema, as written in the spec
         * @param property the property name
         * @return the type, or null if none is declared
         */
        private String declaredType(JsonNode schema, String property) {
            return find(schema, s -> find(s.path("properties").path(property), p -> p.path("type").stringValue(null)));
        }

        /**
         * A discriminator value as a JSON value of the discriminator property's type.
         *
         * @param property the discriminator property
         * @param type     its declared type, or null for string
         * @param value    the value, a mapping key or schema name
         * @return the value
         * @throws ConfigException if the type is not supported, or the value is not of the type
         */
        private JsonNode discriminatorValue(String property, String type, String value) {
            if (type == null || type.equals("string")) return JsonNodeFactory.instance.stringNode(value);
            if (!Set.of("integer", "number", "boolean").contains(type)) {
                throw error(endpoint, "its discriminator property " + property + " has type " + type
                        + "; only string, integer, number and boolean are supported");
            }
            // Parsed as tools/call arguments are, so that the value equals an argument with the same JSON text.
            JsonNode parsed;
            try {
                parsed = OpenApiMcpHandler.MAPPER.readTree(value);
            } catch (JacksonException e) {
                parsed = null;
            }
            boolean valid = parsed != null && switch (type) {
                case "integer" -> parsed.isIntegralNumber();
                case "number" -> parsed.isNumber();
                default -> parsed.isBoolean();
            };
            if (!valid) throw error(endpoint, "its discriminator value " + value + " is not a valid " + type + " for property " + property);
            return parsed;
        }

        /**
         * Rewrites the $refs of a schema, or of each schema in an array (e.g. allOf); other values have none.
         *
         * @param node the schema or array, which is changed
         */
        private void rewriteRefsIn(JsonNode node) {
            if (node.isObject()) rewriteRefs((ObjectNode) node);
            else if (node.isArray()) node.values().forEach(this::rewriteRefsIn);
        }

        /**
         * The $defs reference for a component schema reference, copying the schema into toolDefs the first time.
         *
         * @param ref the $ref value
         * @return #/$defs/X for #/components/schemas/X
         * @throws ConfigException if the $ref is not to a component schema, e.g. to a property inside one
         */
        private String defsRef(String ref) {
            String name = ref.startsWith(SCHEMA_REF) ? ref.substring(SCHEMA_REF.length()) : "";
            if (name.contains("/") || !schemas.has(name)) {
                throw error(endpoint, "its schema $ref " + ref + " is not a reference to a component schema (" + SCHEMA_REF + "<name>)");
            }
            if (!toolDefs.has(name)) {
                toolDefs.putNull(name); // stops recursive schemas from being copied again
                toolDefs.set(name, copy(schemas.get(name)));
            }
            return DEFS_REF + name;
        }

        /**
         * Finishes the input schema and builds the tool. The input schema's required list and $defs are left out if
         * they are empty.
         *
         * @param scopes the scopes the endpoint requires
         * @return the tool
         */
        McpTool build(List<String> scopes) {
            ObjectNode inputSchema = JsonNodeFactory.instance.objectNode()
                    .put("type", "object")
                    .set("properties", toolProperties);
            if (!toolRequiredFields.isEmpty())
                inputSchema.set("required", toolRequiredFields);
            if (!toolDefs.isEmpty())
                inputSchema.set("$defs", toolDefs);
            sameValueCycleCheck();
            toolDefinition.put("inputSchema", inputSchema);
            return new McpTool(toolName, openapiMethod.toUpperCase(Locale.ROOT), openapiPath, toolParameters, hasBody, toolDefinition, scopes);
        }

        /**
         * Checks that no $defs schema leads back to itself through $refs and the allOf, anyOf, oneOf and not
         * keywords alone. These apply to the same value, so validating it would recurse without end. A schema may
         * refer to itself through a property or an array item, which applies to a smaller value.
         *
         * @throws ConfigException if a schema leads back to itself without a property or array item in between
         */
        private void sameValueCycleCheck() {
            Set<String> checked = new HashSet<>();
            for (String name : toolDefs.propertyNames()) sameValueCycleCheck(name, new ArrayList<>(), checked);
        }

        private void sameValueCycleCheck(String name, List<String> path, Set<String> checked) {
            if (path.contains(name)) {
                List<String> cycle = new ArrayList<>(path.subList(path.indexOf(name), path.size()));
                cycle.add(name);
                throw error(endpoint, "its schema " + name + " refers to itself through " + String.join(" -> ", cycle)
                        + " without a property or array item in between");
            }
            if (!checked.add(name)) return;
            path.add(name);
            sameValueRefs(toolDefs.get(name), next -> sameValueCycleCheck(next, path, checked));
            path.remove(path.size() - 1);
        }

        /**
         * Calls an action with the $defs name of each $ref that applies to the same value as a schema: its own $ref,
         * and those in its allOf, anyOf, oneOf and not schemas.
         *
         * @param schema the schema, with its $refs rewritten to #/$defs/X
         * @param action the action
         */
        private static void sameValueRefs(JsonNode schema, Consumer<String> action) {
            String ref = schema.path("$ref").stringValue("");
            if (ref.startsWith(DEFS_REF)) action.accept(ref.substring(DEFS_REF.length()));
            for (String keyword : List.of("allOf", "anyOf", "oneOf")) {
                for (JsonNode part : schema.path(keyword).values()) sameValueRefs(part, action);
            }
            if (schema.has("not")) sameValueRefs(schema.get("not"), action);
        }
    }

    /**
     * Checks to see if a given operation is able to convert to an MCP schema.
     * Any additional endpoint checks should be here.
     *
     * @param operation - The operation being validated
     * @param endpoint - The OpenAPI endpoint the operation belongs to.
     */
    private static void mcpEndpointCheck(final Operation operation, final String endpoint) {

        if (operation == null) {
            throw error(endpoint, "it is not in the spec");
        }

        if (operation.getOperationId() == null) {
            throw error(endpoint, "it has no operationId");
        }

        // The MCP tool name rules; they also keep the name a plain ASCII Mcp-Name header value.
        if (!TOOL_NAME.matcher(operation.getOperationId()).matches()) {
            throw error(endpoint, "operationId " + operation.getOperationId()
                    + " is not a valid tool name: it must be 1 to 128 characters of A-Z, a-z, 0-9, _, - and .");
        }
    }

    /**
     * Checks to see if a given parameter name is able to convert to an MCP schema.
     * Any additional parameter checks should be here.
     *
     * @param existingProperties - Existing properties already added to the new MCP tool.
     * @param newParameterEndpoint - The OpenAPI endpoint the parameter can be found in.
     * @param newParameterLocation - Location of where the new parameter is found (i.e. path, query, etc.)
     * @param newPropertyName - The parameter name we are validating.
     */
    private static void mcpParameterCheck(
            final ObjectNode existingProperties,
            final String newParameterEndpoint,
            final String newParameterLocation,
            final String newPropertyName
    ) {
        // We only support a set of locations for parameters
        if (!LOCATIONS.contains(newParameterLocation))
            throw error(newParameterEndpoint, newParameterLocation + " parameter " + newPropertyName + " is not supported");

        // Headers that openapi-mcp sets itself, or that the HTTP client cannot send.
        String lowerCaseName = newPropertyName.toLowerCase(Locale.ROOT);
        if (newParameterLocation.equals("header")
                && (UNSUPPORTED_HEADER_PARAMETERS.contains(lowerCaseName) || lowerCaseName.startsWith(X_FORWARDED_PREFIX)))
            throw error(newParameterEndpoint, "header parameter " + newPropertyName + " is not supported: the header is set by openapi-mcp or the HTTP client");

        // Make sure we are not using any reserved field names.
        if (RESERVED_PARAMETER_NAMES.contains(newPropertyName))
            throw error(newParameterEndpoint, "parameter name " + newPropertyName + " is reserved for the request body");

        // No duplicates
        if (existingProperties.has(newPropertyName))
            throw error(newParameterEndpoint, "two parameters are named " + newPropertyName);
    }

    /**
     * Checks that a parameter is serialized the OpenAPI default way, which is the only way McpToolCaller serializes
     * arguments: style simple with explode false for path and header parameters, and style form with explode true
     * for query parameters. A parameter defined with content instead of a schema is not supported either.
     *
     * @param endpoint  the OpenAPI endpoint the parameter is in
     * @param in        the parameter location: path, query or header
     * @param name      the parameter name
     * @param parameter the parameter as written
     * @throws ConfigException if the parameter has a non-default style or explode, or a content
     */
    private static void serializationCheck(String endpoint, String in, String name, JsonNode parameter) {
        boolean query = in.equals("query");
        String defaultStyle = query ? "form" : "simple";
        if (parameter.has("content"))
            throw error(endpoint, in + " parameter " + name + " defines content, which is not supported; use a schema");
        if (parameter.has("style") && !defaultStyle.equals(parameter.get("style").stringValue(null)))
            throw error(endpoint, in + " parameter " + name + " has style " + parameter.get("style").asString() + "; only the default style " + defaultStyle + " is supported");
        if (parameter.has("explode") && parameter.get("explode").asBoolean() != query)
            throw error(endpoint, in + " parameter " + name + " has explode " + parameter.get("explode") + "; only the default explode " + query + " is supported");
    }


    /**
     * The parameters of an operation. An operation parameter replaces a path item parameter with the same name and
     * location. Only header names ignore case.
     * Header parameters named Accept, Content-Type or Authorization are left out, because
     * OpenAPI says they SHALL be ignored; Authorization in particular is the forwarded token. So are the hop-by-hop
     * headers Transfer-Encoding, TE, Keep-Alive, Trailer and Proxy-Connection, which describe the connection to the
     * backend; a Transfer-Encoding argument next to the client's Content-Length would garble the request framing.
     *
     * @param pathItem  the path item
     * @param operation the operation
     * @return the parameters, path item parameters first
     */
    private static Collection<Parameter> parameters(Path pathItem, Operation operation) {
        Map<String, Parameter> parameters = new LinkedHashMap<>();
        for (List<Parameter> list : List.of(pathItem.getParameters(), operation.getParameters())) {
            for (Parameter parameter : list) {
                String name = parameter.getName();
                if ("header".equals(parameter.getIn())) name = name.toLowerCase(Locale.ROOT);
                parameters.put(parameter.getIn() + " " + name, parameter);
            }
        }
        parameters.values().removeIf(parameter -> "header".equals(parameter.getIn())
                && IGNORED_HEADER_PARAMETERS.contains(parameter.getName().toLowerCase(Locale.ROOT)));
        return parameters.values();
    }

    /**
     * The startup error for an endpoint that cannot be exposed.
     *
     * @param endpoint the exposed endpoint, as {path}@{method}
     * @param problem  why it cannot be exposed
     * @return the exception to throw
     */
    private static ConfigException error(String endpoint, String problem) {
        return new ConfigException("openapi-mcp cannot expose " + endpoint + ": " + problem);
    }

}
