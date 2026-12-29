package com.networknt.openapi.parameter;

import java.util.*;
import java.util.stream.Collectors;

import com.networknt.oas.model.Parameter;
import com.networknt.openapi.NormalisedPath;
import com.networknt.openapi.OpenApiOperation;
import com.networknt.openapi.PathSegmentTemplate;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.AttachmentKey;
import org.slf4j.LoggerFactory;

public interface ParameterDeserializer {
	static Set<String> getCandidateQueryParams(HttpServerExchange exchange){
		Set<String> candidateQueryParams = new HashSet<>();

		exchange.getQueryParameters().keySet().forEach(key->{
			if (!key.contains(Delimiters.LEFT_BRACKET)) {
				candidateQueryParams.add(key);
			}else {// for deepObject serialization
				candidateQueryParams.add(key.substring(0, key.indexOf(Delimiters.LEFT_BRACKET)));
			}
		});

		return candidateQueryParams;
	}

	static void deserialize(HttpServerExchange exchange, OpenApiOperation operation) {
		deserialize(exchange, operation, null);
	}

	static void deserialize(HttpServerExchange exchange, OpenApiOperation operation, NormalisedPath requestPath) {
		var parameters = EffectiveParameters.resolve(exchange, operation);
		for (ParameterType type : ParameterType.values()) {
			var group = parameters.ofType(type);
			if (group.isEmpty()) continue;
			if (type == ParameterType.PATH && requestPath != null) {
				deserializePath(exchange, operation.getPathString(), requestPath, parameters);
				continue;
			}
			Set<String> candidates = switch (type) {
				case QUERY -> getCandidateQueryParams(exchange);
				case PATH -> exchange.getPathParameters().keySet();
				case HEADER -> exchange.getRequestHeaders().getHeaderNames().stream()
						.map(Object::toString).collect(Collectors.toSet());
				case COOKIE -> {
					Set<String> names = new HashSet<>();
					exchange.requestCookies().forEach(cookie -> names.add(cookie.getName()));
					yield names;
				}
			};
			for (Parameter parameter : group) {
				try {
					type.getDeserializer().deserialize(exchange, parameter, candidates);
				} catch (RuntimeException e) {
					logFailure(type, parameter.getName(), e);
				}
			}
		}
	}

	private static void deserializePath(HttpServerExchange exchange, NormalisedPath template,
			NormalisedPath requestPath, EffectiveParameters parameters) {
		var deserializer = ParameterType.PATH.getDeserializer();
		var names = exchange.getPathParameters().keySet();
		for (int i = 0; i < template.parts().size(); i++) {
			String segment = template.part(i);
			if (!segment.contains("{")) continue;
			var captures = PathSegmentTemplate.match(segment, requestPath.part(i));
			if (captures == null) continue;
			// Undertow's whole-segment parameters cannot supply individual captures.
			boolean composite = !template.isParam(i);
			for (var capture : captures) {
				String name = capture.name();
				Parameter parameter = parameters.path(name);
				if (parameter == null) continue;
				try {
					ValueType type = StyleParameterDeserializer.getValueType(parameter);
					PathParameterStyle style = PathParameterStyle.of(parameter.getStyle());
					// Undertow splits matrix values at commas on HTTP/1.1, losing the original boundaries.
					if (composite || type == ValueType.ARRAY || type == ValueType.OBJECT || style == PathParameterStyle.MATRIX) {
						if (style == null) continue;
						Object value = style.deserializeRawSegment(exchange, parameter, capture.rawValue());
						if (value != null) deserializer.attach(exchange, name, value);
					} else {
						deserializer.deserialize(exchange, parameter, names);
					}
				} catch (RuntimeException e) {
					logFailure(ParameterType.PATH, name, e);
				}
			}
		}
	}

	private static void logFailure(ParameterType type, String name, RuntimeException error) {
		LoggerFactory.getLogger(ParameterDeserializer.class)
				.error("Failed to deserialize {} parameter {}", type, name, error);
	}

	default boolean isApplicable(HttpServerExchange exchange, Parameter parameter, Set<String> candidateParams) {
		// HTTP header names are case insensitive (RFC 7230, https://tools.ietf.org/html/rfc7230#section-3.2)
		if(ParameterType.of(parameter.getIn()) == ParameterType.HEADER)
			return candidateParams.stream().anyMatch(s->parameter.getName().equalsIgnoreCase(s));
		else
			return candidateParams.contains(parameter.getName());
	}

	default void deserialize(HttpServerExchange exchange, Parameter parameter, Set<String> candidateParams) {
		if (!isApplicable(exchange, parameter, candidateParams)) {
			return;
		}

		StyleParameterDeserializer deserializer = getStyleDeserializer(parameter.getStyle());

		if (null==deserializer) {
			return;
		}

		Object valueObj = deserializer.deserialize(exchange, parameter);

		if (null!=valueObj) {
			attach(exchange, parameter.getName(), valueObj);
		}
	}

	StyleParameterDeserializer getStyleDeserializer(String style);

	default AttachmentKey<Map<String, Object>> getAttachmentKey(){
		return null;
	}

	default void attach(HttpServerExchange exchange, String key, Object value) {
		AttachmentKey<Map<String, Object>> paramType = getAttachmentKey();

		if (null!=paramType) {
			attach(exchange, paramType, key, value);
		}
	}

	default void attach(HttpServerExchange exchange, AttachmentKey<Map<String, Object>> paramType, String key, Object value) {
		Map<String, Object> paramMap = exchange.getAttachment(paramType);

		if (null == paramMap) {
			exchange.putAttachment(paramType, paramMap=new HashMap<>());
		}

		paramMap.put(key, value);
	}
}
