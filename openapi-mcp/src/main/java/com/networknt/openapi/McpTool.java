package com.networknt.openapi;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * An exposed endpoint: its MCP tool definition, and what is needed to call the backend for it.
 *
 * @param name            the tool name, which is the endpoint's operationId
 * @param method          the HTTP method, in uppercase
 * @param path            the endpoint path, with a {name} placeholder for each path parameter
 * @param parameters      the path, query and header parameters that tool arguments are mapped to
 * @param hasBody         whether the endpoint has an application/json request body
 * @param definition      the tool definition returned by tools/list
 * @param scopes          the OAuth 2.0 scopes the endpoint requires in the spec, any one of which is enough; empty
 *                        if the spec requires none
 */
record McpTool(String name, String method, String path, List<Parameter> parameters, boolean hasBody,
               Map<String, Object> definition, List<String> scopes) {

    /**
     * The endpoint in light-4j's {path}@{method} format, e.g. /v1/pets/{petId}@get, as the REST path records it in
     * the audit info.
     *
     * @return the endpoint
     */
    String endpoint() {
        return path + "@" + method.toLowerCase(Locale.ROOT);
    }

    /**
     * A path, query or header parameter.
     *
     * @param name the parameter name, which is also the tool argument name
     * @param in   path, query or header
     */
    record Parameter(String name, String in) { }
}
