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

import static java.util.Objects.requireNonNull;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.body.BodyConfig;
import com.networknt.config.Config;
import com.networknt.httpstring.AttachmentConstants;
import io.undertow.util.Headers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.networknt.jsonoverlay.Overlay;
import com.networknt.oas.model.Parameter;
import com.networknt.oas.model.RequestBody;
import com.networknt.oas.model.impl.RequestBodyImpl;
import com.networknt.oas.model.impl.SchemaImpl;
import com.networknt.openapi.parameter.EffectiveParameters;
import com.networknt.openapi.parameter.ParameterType;
import com.networknt.openapi.parameter.PathParameterStyle;
import com.networknt.openapi.parameter.QueryParameterDeserializer;
import com.networknt.status.Status;

import io.undertow.server.HttpServerExchange;

/**
 * Validate a request data against a given API operation defined in the OpenAPI Spec.
 * The specific operation is looked up by API endpoint (path + httpMethod)
 *
 * @author Steve Hu
 */
public class RequestValidator {

    static final Logger logger = LoggerFactory.getLogger(RequestValidator.class);
    static final String VALIDATOR_REQUEST_BODY_UNEXPECTED = "ERR11013";
    static final String VALIDATOR_REQUEST_BODY_MISSING = "ERR11014";
    static final String VALIDATOR_REQUEST_PARAMETER_HEADER_MISSING = "ERR11017";
    static final String VALIDATOR_REQUEST_PARAMETER_QUERY_MISSING = "ERR11000";
    static final String CONTENT_TYPE_MISMATCH = "ERR10015";

    private final SchemaValidator schemaValidator;
    private final ValidatorConfig config;

    /**
     * Construct a new request validator with the given schema validator.
     *
     * @param schemaValidator The schema validator to use when validating request bodies
     */
    public RequestValidator(final SchemaValidator schemaValidator, final ValidatorConfig config) {
        this.schemaValidator = requireNonNull(schemaValidator, "A schema validator is required");
        this.config = config;
    }

    /**
     * Validate the request against the given API operation
     * @param requestPath normalised path
     * @param exchange The HttpServerExchange to validate
     * @param openApiOperation OpenAPI operation
     * @return A validation report containing validation errors
     */
    public Status validateRequest(final NormalisedPath requestPath, HttpServerExchange exchange, OpenApiOperation openApiOperation) {
        requireNonNull(requestPath, "A request path is required");
        requireNonNull(exchange, "An exchange is required");
        requireNonNull(openApiOperation, "An OpenAPI operation is required");

        Status status = validateRequestParameters(exchange, requestPath, openApiOperation);
        if(status != null) return status;
        String contentType = exchange.getRequestHeaders().getFirst(Headers.CONTENT_TYPE);
        if (contentType==null || contentType.startsWith("application/json")) {
            Object body = exchange.getAttachment(AttachmentConstants.REQUEST_BODY);
            // skip the body validation if body parser is not in the request chain.
            if(body == null || config.isSkipBodyValidation()) return null;
            status = validateRequestBody(body, openApiOperation);
        }
        return status;
    }

    private Status validateRequestBody(Object requestBody, final OpenApiOperation openApiOperation) {
        final RequestBody specBody = openApiOperation.getOperation().getRequestBody();

        if (requestBody != null && specBody == null) {
            return new Status(VALIDATOR_REQUEST_BODY_UNEXPECTED, openApiOperation.getMethod(), openApiOperation.getPathString().original());
        }

        if (specBody == null || !Overlay.isPresent((RequestBodyImpl)specBody)) {
            return null;
        }

        if (requestBody == null) {
            if (specBody.getRequired() != null && specBody.getRequired()) {
                if(BodyConfig.load().isEnabled()) {
                    // BodyHandler is enabled and there is no error returned, that means the request body is empty. This is a validation error.
                    return new Status(VALIDATOR_REQUEST_BODY_MISSING, openApiOperation.getMethod(), openApiOperation.getPathString().original());
                } else {
                    // most likely, the BodyHandler is missing from the request chain, and we cannot find the body attachment in the exchange
                    // the second scenario is that application/json is not in the request header and BodyHandler is skipped.
                    logger.warn("Body object doesn't exist in exchange attachment. Most likely the BodyHandler is not in the request chain before RequestValidator or request misses application/json content type header");
                }
            }
            return null;
        }
        // the body can be converted to JsonNode here. If not, an error is returned.
        JsonNode requestNode;
        // The body can be a string, map or list. Convert to JsonNode.
        if(requestBody instanceof String) {
            String requestBodyString = (String)requestBody;
            requestBodyString = requestBodyString.trim();
            if(requestBodyString.startsWith("{") || requestBodyString.startsWith("[")) {
                try {
                    requestNode = Config.getInstance().getMapper().readTree(requestBodyString);
                } catch (Exception e) {
                    return new Status(CONTENT_TYPE_MISMATCH, "application/json");
                }
            } else {
                return new Status(CONTENT_TYPE_MISMATCH, "application/json");
            }
        } else if (requestBody instanceof Map) {
            requestNode = Config.getInstance().getMapper().valueToTree(requestBody);
        } else if (requestBody instanceof List) {
            requestNode = Config.getInstance().getMapper().valueToTree(requestBody);
        } else {
            return new Status(CONTENT_TYPE_MISMATCH, "application/json");
        }
        return schemaValidator.validate(requestNode,
                Overlay.toJson((SchemaImpl)specBody.getContentMediaType("application/json").getSchema()),
                false, config.isHandleNullableField());
    }

    private Status validateRequestParameters(HttpServerExchange exchange, NormalisedPath requestPath,
                                             OpenApiOperation operation) {
        var parameters = EffectiveParameters.resolve(exchange, operation);
        Status status = validatePathParameters(exchange, requestPath, operation, parameters);
        if (status != null) return status;
        for (Parameter query : parameters.ofType(ParameterType.QUERY)) {
            status = validateQueryParameter(exchange, operation, query);
            if (status != null) return status;
        }
        for (Parameter header : parameters.ofType(ParameterType.HEADER)) {
            status = validateHeader(exchange, operation, header);
            if (status != null) return status;
        }
        return validateCookieParameters(exchange, operation, parameters);
    }

    private Status validatePathParameters(HttpServerExchange exchange, NormalisedPath requestPath,
                                          OpenApiOperation operation, EffectiveParameters parameters) {
        var template = operation.getPathString();
        var parsed = OpenApiHandler.getPathParameters(exchange, true);
        for (int i = 0; i < template.parts().size(); i++) {
            if (!template.part(i).contains("{")) continue;
            var captures = PathSegmentTemplate.match(template.part(i), requestPath.part(i));
            if (captures == null) {
                return new Status(SchemaValidator.VALIDATOR_SCHEMA, "Path does not match " + template.original());
            }
            for (var capture : captures) {
                String name = capture.name();
                Parameter parameter = parameters.path(name);
                if (parameter == null) continue;
                var schema = parameterSchema(parameter);
                if (schema == null) continue;
                Object value = parsed.get(name);
                if (value == null) {
                    PathParameterStyle style = PathParameterStyle.of(parameter.getStyle());
                    if (style == null) style = PathParameterStyle.SIMPLE;
                    value = style.deserializeRawSegment(exchange, parameter, capture.rawValue());
                    if (value == null) {
                        return new Status(SchemaValidator.VALIDATOR_SCHEMA, "Missing path parameter: " + name);
                    }
                }
                Status status = validateValue(value, schema, name);
                if (status != null) return status;
            }
        }
        return null;
    }

    private Status validateQueryParameter(HttpServerExchange exchange, OpenApiOperation operation, Parameter parameter) {
        String name = parameter.getName();
        Object value = OpenApiHandler.getQueryParameters(exchange, true).get(name);
        var values = exchange.getQueryParameters().get(name);
        // An exploded object is supplied by its properties. Its raw parameter name is not a fallback.
        if (value == null && (values == null || values.isEmpty() || QueryParameterDeserializer.isExplodedFormObject(parameter))) {
            return missingParameter(parameter, operation, VALIDATOR_REQUEST_PARAMETER_QUERY_MISSING);
        }
        var schema = parameterSchema(parameter);
        if (schema == null) return null;
        if (value == null) {
            value = values.size() == 1 && !"array".equals(schema.getType()) ? values.getFirst() : values;
        }
        return validateValue(value, schema, name);
    }

    private Status validateHeader(HttpServerExchange exchange, OpenApiOperation operation, Parameter parameter) {
        String name = parameter.getName();
        Object parsed = OpenApiHandler.getHeaderParameters(exchange, true).get(name);
        var values = exchange.getRequestHeaders().get(name);
        if (parsed == null && (values == null || values.isEmpty())) {
            return missingParameter(parameter, operation, VALIDATOR_REQUEST_PARAMETER_HEADER_MISSING);
        }
        var schema = parameterSchema(parameter);
        if (schema == null) return null;
        if (parsed != null) return validateValue(parsed, schema, name);
        for (String value : values) {
            Status status = validateValue(value, schema, name);
            if (status != null) return status;
        }
        return null;
    }

    private static Status missingParameter(Parameter parameter, OpenApiOperation operation, String code) {
        return Boolean.TRUE.equals(parameter.getRequired())
                ? new Status(code, parameter.getName(), operation.getPathString().original()) : null;
    }

    // A parameter declared with content has no parameter schema. Only enforce presence.
    private static SchemaImpl parameterSchema(Parameter parameter) {
        var schema = (SchemaImpl) parameter.getSchema();
        return schema != null && Overlay.isPresent(schema) ? schema : null;
    }

    private Status validateValue(Object value, SchemaImpl schema, String name) {
        JsonNode node = Config.getInstance().getMapper().valueToTree(value);
        return schemaValidator.validate(node, Overlay.toJson(schema), name);
    }

    private Status validateCookieParameters(HttpServerExchange exchange, OpenApiOperation operation,
                                            EffectiveParameters parameters) {
        var parsed = exchange.getAttachment(OpenApiHandler.DESERIALIZED_COOKIE_PARAMETERS);
        for (Parameter parameter : parameters.ofType(ParameterType.COOKIE)) {
            String name = parameter.getName();
            Object value = parsed == null ? null : parsed.get(name);
            var cookie = value == null ? exchange.getRequestCookie(name) : null;
            if (value == null && cookie == null) {
                if (Boolean.TRUE.equals(parameter.getRequired())) {
                    return new Status(VALIDATOR_REQUEST_PARAMETER_HEADER_MISSING, name, operation.getPathString().original());
                }
                continue;
            }

            var schema = parameterSchema(parameter);
            if (schema == null) continue;
            if (value == null) {
                String type = schema.getType();
                value = cookieValue(cookie.getValue(), type);
                if (value == null) {
                    return new Status(SchemaValidator.VALIDATOR_SCHEMA, "Invalid " + type + " cookie: " + name);
                }
            }
            Status status = validateValue(value, schema, name);
            if (status != null) return status;
        }
        return null;
    }

    private static Object cookieValue(String raw, String type) {
        if ("boolean".equals(type)) {
            if ("true".equals(raw)) return Boolean.TRUE;
            if ("false".equals(raw)) return Boolean.FALSE;
            return null;
        }
        try {
            if ("integer".equals(type)) return new BigInteger(raw);
            if ("number".equals(type)) return new BigDecimal(raw);
        } catch (NumberFormatException invalid) {
            return null;
        }
        return raw;
    }
}
