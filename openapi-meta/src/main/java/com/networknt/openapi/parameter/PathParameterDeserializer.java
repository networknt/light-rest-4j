package com.networknt.openapi.parameter;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import com.networknt.oas.model.Parameter;
import com.networknt.openapi.OpenApiHandler;
import com.networknt.utility.StringUtils;

import io.undertow.server.HttpServerExchange;
import io.undertow.util.AttachmentKey;

public class PathParameterDeserializer implements ParameterDeserializer{
	@Override
	public AttachmentKey<Map<String, Object>> getAttachmentKey(){
		return OpenApiHandler.DESERIALIZED_PATH_PARAMETERS;
	}

	@Override
	public StyleParameterDeserializer getStyleDeserializer(String style) {
		PathParameterStyle styleDef = PathParameterStyle.of(style);

		if (null==styleDef) {
			return null;
		}

		return styleDef.getDeserializer();
	}
}

interface PathStyleDeserializer extends StyleParameterDeserializer {
	@Override
	default Object deserialize(HttpServerExchange exchange, Parameter parameter, ValueType valueType, boolean explode) {
		return deserializeValues(exchange, parameter, valueType, explode, exchange.getPathParameters().get(parameter.getName()));
	}

	Object deserializeValues(HttpServerExchange exchange, Parameter parameter, ValueType valueType,
			boolean explode, Collection<String> values);
}

class SimpleStyleDeserializer implements PathStyleDeserializer {

	@Override
	public Object deserializeValues(HttpServerExchange exchange, Parameter parameter, ValueType valueType,
			boolean exploade, Collection<String> values) {
		if (ValueType.ARRAY == valueType) {
			List<String> valueList = new ArrayList<>();

			values.forEach(v->valueList.addAll(asList(v, Delimiters.COMMA)));

			return valueList;
		}else if (ValueType.OBJECT == valueType) {
			Map<String, String> valueMap = new HashMap<>();
			values.forEach(v->valueMap.putAll(exploade?asExploadeMap(v, Delimiters.COMMA):asMap(v, Delimiters.COMMA)));

			return valueMap;
		}

		return null;
	}
}

class LabelStyleDeserializer implements PathStyleDeserializer {

	@Override
	public Object deserializeValues(HttpServerExchange exchange, Parameter parameter, ValueType valueType,
			boolean exploade, Collection<String> values) {
		String delimiter = exploade?Delimiters.DOT:Delimiters.COMMA;

		if (ValueType.ARRAY == valueType) {
			List<String> valueList = new ArrayList<>();

			values.forEach(v->valueList.addAll(asList(trimStart(v, Delimiters.DOT), delimiter)));

			return valueList;
		}else if (ValueType.OBJECT == valueType) {
			Map<String, String> valueMap = new HashMap<>();
			values.forEach(v->valueMap.putAll(exploade?asExploadeMap(trimStart(v, Delimiters.DOT), delimiter):asMap(trimStart(v, Delimiters.DOT), delimiter)));

			return valueMap;
		}

		return null;
	}
}

class MatrixStyleDeserializer implements PathStyleDeserializer {
	@Override
	public Object deserializeValues(HttpServerExchange exchange, Parameter parameter, ValueType valueType,
			boolean exploade, Collection<String> values) {
		String delimiter = exploade?Delimiters.SEMICOLON:Delimiters.COMMA;
		String start = String.format("%s%s=", Delimiters.SEMICOLON, parameter.getName());

		if (ValueType.PRIMITIVE == valueType) {
			return trimStart(joinMatrixValues(values), start);
		}else if (ValueType.ARRAY == valueType) {
			List<String> valueList = new ArrayList<>();

			if (!exploade) {
				values.forEach(v->valueList.addAll(asList(trimStart(v, start), delimiter)));
			}else {
				String prefix = String.format("%s=", parameter.getName());
				values.forEach(v->valueList.addAll(asList(replace(trimStart(v, Delimiters.SEMICOLON), prefix,StringUtils.EMPTY), delimiter)));
			}

			if (!valueList.isEmpty() && StringUtils.isBlank(valueList.get(valueList.size()-1))) {
				// this is a undertow-specific trick.
				// undertow parses matrix style path parameters and removes path parameters from request path
				// as a result, a space is added by com.networknt.handler.Handler.start()

				valueList.remove(valueList.size()-1);
			}

			return valueList;
		}else if (ValueType.OBJECT == valueType) {
			if (exploade) {
				return explodedObject(parameter, values, UnaryOperator.identity());
			}
			return asMap(joinMatrixValues(values), delimiter);
		}

		return null;
	}

	// Callers without a matched raw path only have Undertow's decoded pieces.
	private static String joinMatrixValues(Collection<String> values) {
		if (values.size() == 1) return values.iterator().next();
		var parts = new ArrayList<>(values);
		// Without the raw segment a blank item is indistinguishable from a template
		// placeholder. Remove at most one, preferring the end used by Handler.start.
		int last = parts.size() - 1;
		if (last >= 0 && StringUtils.isBlank(parts.get(last))) parts.remove(last);
		else if (!parts.isEmpty() && StringUtils.isBlank(parts.get(0))) parts.remove(0);
		return String.join(Delimiters.COMMA, parts);
	}

	static Map<String, String> explodedObject(Parameter parameter, Collection<String> segments,
			UnaryOperator<String> decode) {
		var properties = parameter.getSchema().getProperties();
		Map<String, String> result = new HashMap<>();
		for (String segment : segments) {
			String[] fields = segment.split(Delimiters.SEMICOLON);
			for (int i = 1; i < fields.length; i++) {
				String field = fields[i];
				int separator = field.indexOf('=');
				if (field.isEmpty() || separator == 0) continue;
				// A bare matrix field such as ;mode represents a present, empty string.
				String name = decode.apply(separator < 0 ? field : field.substring(0, separator));
				if (properties.containsKey(name)) {
					result.putIfAbsent(name, separator < 0 ? "" : decode.apply(field.substring(separator + 1)));
				}
			}
		}
		return result;
	}

	@Override
	public boolean isApplicable(ValueType valueType, boolean exploade) {
		return null!=valueType;
	}
}
