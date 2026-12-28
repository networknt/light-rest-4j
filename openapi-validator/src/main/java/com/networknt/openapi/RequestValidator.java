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
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.networknt.body.BodyConfig;
import com.networknt.config.Config;
import com.networknt.httpstring.AttachmentConstants;
import io.undertow.util.Headers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.networknt.body.BodyHandler;
import com.networknt.jsonoverlay.Overlay;
import com.networknt.oas.model.Parameter;
import com.networknt.oas.model.RequestBody;
import com.networknt.oas.model.impl.RequestBodyImpl;
import com.networknt.oas.model.impl.SchemaImpl;
import com.networknt.openapi.parameter.EffectiveParameters;
import com.networknt.openapi.parameter.ParameterType;
import com.networknt.openapi.parameter.PathParameterStyle;
import com.networknt.status.Status;
import com.networknt.utility.StringUtils;

import io.undertow.server.HttpServerExchange;
import io.undertow.util.HeaderValues;
import io.undertow.util.HttpString;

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

    private Status validateRequestParameters(final HttpServerExchange exchange, final NormalisedPath requestPath, final OpenApiOperation openApiOperation) {
        Status status = validatePathParameters(exchange, requestPath, openApiOperation);
        if(status != null) return status;

        status = validateQueryParameters(exchange, openApiOperation);
        if(status != null) return status;

        status = validateHeaderParameters(exchange, openApiOperation);
        if(status != null) return status;

        status = validateCookieParameters(exchange, openApiOperation);
        if(status != null) return status;

        return null;
    }

    private Status validatePathParameters(final HttpServerExchange exchange, final NormalisedPath requestPath, final OpenApiOperation openApiOperation) {
    	ValidationResult result = validateDeserializedValues(exchange, openApiOperation.getOperation().getParameters(), ParameterType.PATH);

    	if (null!=result.getStatus() || result.getSkippedParameters().isEmpty()) {
    		return result.getStatus();
    	}

    	// validate values that cannot be deserialized or do not need to be deserialized
        for (int i = 0; i < openApiOperation.getPathString().parts().size(); i++) {
            if (!openApiOperation.getPathString().isParam(i)) {
                continue;
            }

            final String paramName = openApiOperation.getPathString().paramName(i);
            Parameter parameter = result.getSkippedParameters().stream()
                    .filter(p -> paramName.equals(p.getName()))
                    .findFirst().orElse(null);
            if (parameter == null) continue;

            var schema = (SchemaImpl) parameter.getSchema();
            if (schema == null || !Overlay.isPresent(schema)) continue;

            String segment = requestPath.part(i);
            try {
                // URLDecoder uses form semantics, but a literal plus is data in a path.
                segment = URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                logger.info("Path parameter cannot be decoded, it will be used directly");
            }

            PathParameterStyle style = PathParameterStyle.of(parameter.getStyle());
            Object value = style == null ? segment : style.deserializeSegment(exchange, parameter, segment);
            JsonNode node = Config.getInstance().getMapper().valueToTree(value);
            Status status = schemaValidator.validate(node, Overlay.toJson(schema), paramName);
            if (status != null) return status;
        }
        return null;
    }

    private Status validateQueryParameters(final HttpServerExchange exchange,
                                           final OpenApiOperation openApiOperation) {
    	ValidationResult result = validateDeserializedValues(exchange, openApiOperation.getOperation().getParameters(), ParameterType.QUERY);

    	if (null!=result.getStatus() || result.getSkippedParameters().isEmpty()) {
    		return result.getStatus();
    	}

    	// validate values that cannot be deserialized or do not need to be deserialized
        Optional<Status> optional = result.getSkippedParameters()
        		.stream()
                .map(p -> validateQueryParameter(exchange, openApiOperation, p))
                .filter(s -> s != null)
                .findFirst();

        return optional.orElse(null);
    }


    private Status validateQueryParameter(final HttpServerExchange exchange,
                                          final OpenApiOperation openApiOperation,
                                          final Parameter queryParameter) {

        final Collection<String> queryParameterValues = exchange.getQueryParameters().get(queryParameter.getName());

        if ((queryParameterValues == null || queryParameterValues.isEmpty())) {
            if(queryParameter.getRequired() != null && queryParameter.getRequired()) {
                return new Status(VALIDATOR_REQUEST_PARAMETER_QUERY_MISSING, queryParameter.getName(), openApiOperation.getPathString().original());
            }
        // Validate the value contains by queryParameterValue, if it is the only elements inside the array deque.
        // Since if the queryParameterValue's length smaller than 2, it means the query parameter is not an array,
        // thus not necessary to apply array validation to this value.
        } else if (queryParameterValues.size() < 2) {

            Optional<Status> optional = queryParameterValues
                    .stream()
                    .map((v) -> schemaValidator.validate(new TextNode(v), Overlay.toJson((SchemaImpl)queryParameter.getSchema()), queryParameter.getName()))
                    .filter(s -> s != null)
                    .findFirst();

            return optional.orElse(null);
        // Validate the queryParameterValue directly instead of validating its elements, if the length of this array deque larger than 2.
        // Since if the queryParameterValue's length larger than 2, it means the query parameter is an array.
        // thus array validation should be applied, for example, validate the length of the array.
        } else {
            final JsonNode content = Config.getInstance().getMapper().valueToTree(queryParameterValues);
            return schemaValidator.validate(content, Overlay.toJson((SchemaImpl)queryParameter.getSchema()), queryParameter.getName());
        }
        return null;
    }

    private Status validateHeaderParameters(final HttpServerExchange exchange,
                                  final OpenApiOperation openApiOperation) {

        // validate path level parameters for headers first.
        Optional<Status> optional = validatePathLevelHeaders(exchange, openApiOperation);
        if(optional.isPresent()) {
            return optional.get();
        } else {
            // validate operation level parameter for headers second.
            optional = validateOperationLevelHeaders(exchange, openApiOperation);
            return optional.orElse(null);
        }
    }

    private Optional<Status> validatePathLevelHeaders(HttpServerExchange exchange, OpenApiOperation operation) {
        var pathParameters = operation.getPathObject().getParameters();
        if (pathParameters.isEmpty()) return Optional.empty();

        Set<String> overrides = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (Parameter parameter : operation.getOperation().getParameters()) {
            if (ParameterType.is(parameter.getIn(), ParameterType.HEADER)) overrides.add(parameter.getName());
        }
        var inherited = overrides.isEmpty() ? pathParameters : pathParameters.stream()
                .filter(p -> ParameterType.is(p.getIn(), ParameterType.HEADER) && !overrides.contains(p.getName()))
                .toList();
        ValidationResult result = validateDeserializedValues(exchange, inherited, ParameterType.HEADER);
        if (result.getStatus() != null || result.getSkippedParameters().isEmpty()) {
            return Optional.ofNullable(result.getStatus());
        }

        return result.getSkippedParameters().stream()
                .map(p -> validateHeader(exchange, operation, p))
                .filter(Objects::nonNull)
                .findFirst();
    }

    private Optional<Status> validateOperationLevelHeaders(final HttpServerExchange exchange, final OpenApiOperation openApiOperation) {
    	ValidationResult result = validateDeserializedValues(exchange, openApiOperation.getOperation().getParameters(), ParameterType.HEADER);

    	if (null!=result.getStatus() || result.getSkippedParameters().isEmpty()) {
    		return Optional.ofNullable(result.getStatus());
    	}

    	return result.getSkippedParameters().stream()
				        .map(p -> validateHeader(exchange, openApiOperation, p))
				        .filter(s -> s != null)
				        .findFirst();
    }

    private Status validateCookieParameters(HttpServerExchange exchange, OpenApiOperation operation) {
        var parsed = exchange.getAttachment(OpenApiHandler.DESERIALIZED_COOKIE_PARAMETERS);
        for (Parameter parameter : EffectiveParameters.cookies(operation)) {
            String name = parameter.getName();
            Object value = parsed == null ? null : parsed.get(name);
            var cookie = value == null ? exchange.getRequestCookie(name) : null;
            if (value == null && cookie == null) {
                if (Boolean.TRUE.equals(parameter.getRequired())) {
                    return new Status(VALIDATOR_REQUEST_PARAMETER_HEADER_MISSING, name, operation.getPathString().original());
                }
                continue;
            }

            // Parameters declared with content have no parameter schema. Only enforce presence.
            var schema = (SchemaImpl) parameter.getSchema();
            if (schema == null || !Overlay.isPresent(schema)) continue;
            if (value == null) {
                String type = schema.getType();
                value = cookieValue(cookie.getValue(), type);
                if (value == null) {
                    return new Status(SchemaValidator.VALIDATOR_SCHEMA, "Invalid " + type + " cookie: " + name);
                }
            }
            JsonNode node = Config.getInstance().getMapper().valueToTree(value);
            Status status = schemaValidator.validate(node, Overlay.toJson(schema), name);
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

    private Status validateHeader(final HttpServerExchange exchange,
                                  final OpenApiOperation openApiOperation,
                                  final Parameter headerParameter) {
        final HeaderValues headerValues = exchange.getRequestHeaders().get(new HttpString(headerParameter.getName()));
        if ((headerValues == null || headerValues.isEmpty())) {
            if(headerParameter.getRequired()) {
                return new Status(VALIDATOR_REQUEST_PARAMETER_HEADER_MISSING, headerParameter.getName(), openApiOperation.getPathString().original());
            }
        } else {
            Optional<Status> optional = headerValues
                    .stream()
                    .map((v) -> schemaValidator.validate(new TextNode(v), Overlay.toJson((SchemaImpl)headerParameter.getSchema()), headerParameter.getName()))
                    .filter(s -> s != null)
                    .findFirst();
            return optional.orElse(null);
        }
        return null;
    }


    private ValidationResult validateDeserializedValues(final HttpServerExchange exchange, final Collection<Parameter> parameters, final ParameterType type) {
    	ValidationResult validationResult = new ValidationResult();

    	parameters.stream()
		        .filter(p -> ParameterType.is(p.getIn(), type))
		        .forEach(p->{
		        	Object deserializedValue = getDeserializedValue(exchange, p.getName(), type);
		        	if (null==deserializedValue) {
		        		validationResult.addSkipped(p);
		        	}else {
		        		JsonNode jsonNode = Config.getInstance().getMapper().valueToTree(deserializedValue);
                        Status s = schemaValidator.validate(jsonNode, Overlay.toJson((SchemaImpl)(p.getSchema())), p.getName());
		        		validationResult.addStatus(s);
		        	}
		        });

    	return validationResult;
    }

    private Object getDeserializedValue(final HttpServerExchange exchange, final String name, final ParameterType type) {
    	if (null!=type && StringUtils.isNotBlank(name)) {
			switch(type){
			case QUERY:
				return OpenApiHandler.getQueryParameters(exchange,true).get(name);
			case PATH:
				return OpenApiHandler.getPathParameters(exchange,true).get(name);
			case HEADER:
				return OpenApiHandler.getHeaderParameters(exchange,true).get(name);
			}
    	}

    	return null;
    }


    class ValidationResult {
    	private Set<Parameter> skippedParameters = new HashSet<>();;
    	private List<Status> statuses = new ArrayList<>();

    	public void addSkipped(Parameter p) {
    		skippedParameters.add(p);
    	}

    	public void addStatus(Status s) {
    		if (null!=s) {
    			statuses.add(s);
    		}
    	}

    	public Set<Parameter> getSkippedParameters(){
    		return Collections.unmodifiableSet(skippedParameters);
    	}

    	public Status getStatus() {
    		return statuses.isEmpty()?null:statuses.get(0);
    	}

    	public List<Status> getAllStatueses(){
    		return Collections.unmodifiableList(statuses);
    	}
    }
}
