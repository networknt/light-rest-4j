package com.networknt.openapi.parameter;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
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
		if (this == MATRIX && type != ValueType.ARRAY) {
			if (type == ValueType.OBJECT && parameter.isExplode()) {
				return MatrixStyleDeserializer.explodedObject(parameter, List.of(segment), PathParameterStyle::decode);
			}
			segment = matrixValue(segment, parameter.getName());
			if (segment == null) return null;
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

	private static String matrixValue(String segment, String name) {
		String[] fields = segment.split(Delimiters.SEMICOLON);
		for (int i = 1; i < fields.length; i++) {
			String field = fields[i];
			int separator = field.indexOf('=');
			if (name.equals(decode(separator < 0 ? field : field.substring(0, separator)))) {
				// A bare ;name is present with an empty value, unlike a missing name.
				return separator < 0 ? "" : field.substring(separator + 1);
			}
		}
		return null;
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
