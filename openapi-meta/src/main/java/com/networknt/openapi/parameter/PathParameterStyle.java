package com.networknt.openapi.parameter;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.networknt.oas.model.Parameter;
import com.networknt.utility.StringUtils;
import io.undertow.server.HttpServerExchange;

public enum PathParameterStyle {
	SIMPLE(new SimpleStyleDeserializer()),
	LABEL(new LabelStyleDeserializer()),
	MATRIX(new MatrixStyleDeserializer());

	private static Map<String, PathParameterStyle> lookup = new HashMap<>();
	private final PathStyleDeserializer deserializer;

	private PathParameterStyle(PathStyleDeserializer deserializer) {
		this.deserializer = deserializer;
	}

	static {
		for (PathParameterStyle style: PathParameterStyle.values()) {
			lookup.put(style.name(), style);
		}
	}

	public static PathParameterStyle of(String styleStr) {
		if (StringUtils.isBlank(styleStr)) {
			return SIMPLE;
		}

		return lookup.get(StringUtils.trimToEmpty(styleStr).toUpperCase());
	}

	public static boolean is(String styleStr, PathParameterStyle style) {
		return style == of(styleStr);
	}

	/** Split arrays and object fields before decoding their contents. */
	public Object deserializeRawSegment(HttpServerExchange exchange, Parameter parameter, String segment) {
		ValueType type = StyleParameterDeserializer.getValueType(parameter);
		if (this == MATRIX) {
			if (!segment.startsWith(Delimiters.SEMICOLON)) return null;
			boolean explode = Boolean.TRUE.equals(parameter.isExplode());
			if (explode && (type == ValueType.OBJECT || hasUntypedProperties(parameter))) {
				return MatrixStyleDeserializer.explodedObject(parameter, List.of(segment), PathParameterStyle::decode);
			}
			var values = matrixValues(segment, parameter.getName());
			if (values.isEmpty()) return null;
			segment = values.get(0);
			if (type == ValueType.ARRAY) {
				if (explode) return values.stream().map(PathParameterStyle::decode).toList();
				if (segment.isEmpty()) return List.of();
				return deserializer.asList(segment, Delimiters.COMMA).stream().map(PathParameterStyle::decode).toList();
			}
		}
		if (type == ValueType.OBJECT) {
			var fields = (Map<?, ?>) deserializeSegment(exchange, parameter, segment);
			Map<String, String> result = new HashMap<>();
			fields.forEach((key, value) -> result.put(decode(key.toString()), decode(value.toString())));
			return result;
		}
		if (type == ValueType.ARRAY) {
			var items = (List<?>) deserializeSegment(exchange, parameter, segment);
			return items.stream().map(item -> decode(item.toString())).toList();
		}
		return deserializeSegment(exchange, parameter, decode(segment));
	}

	private static boolean hasUntypedProperties(Parameter parameter) {
		var schema = parameter.getSchema();
		return schema != null && schema.getType() == null
				&& schema.getProperties() != null && !schema.getProperties().isEmpty();
	}

	private static List<String> matrixValues(String segment, String name) {
		List<String> values = new ArrayList<>();
		String[] fields = segment.split(Delimiters.SEMICOLON);
		for (int i = 1; i < fields.length; i++) {
			String field = fields[i];
			int separator = field.indexOf('=');
			if (name.equals(decode(separator < 0 ? field : field.substring(0, separator)))) {
				// A bare ;name is present with an empty value, unlike a missing name.
				values.add(separator < 0 ? "" : field.substring(separator + 1));
			}
		}
		return values;
	}

	private static String decode(String segment) {
		try {
			return URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8);
		} catch (IllegalArgumentException e) {
			return segment;
		}
	}

	/** Parse a matched OpenAPI segment when no handler template supplied a path parameter. */
	public Object deserializeSegment(HttpServerExchange exchange, Parameter parameter, String segment) {
		ValueType type = StyleParameterDeserializer.getValueType(parameter);
		if (type == null || type == ValueType.PRIMITIVE) {
			return this == LABEL && segment.startsWith(".") ? segment.substring(1) : segment;
		}
		return deserializer.deserializeValues(exchange, parameter, type, parameter.isExplode(), List.of(segment));
	}

	public StyleParameterDeserializer getDeserializer() {
		return this.deserializer;
	}
}
