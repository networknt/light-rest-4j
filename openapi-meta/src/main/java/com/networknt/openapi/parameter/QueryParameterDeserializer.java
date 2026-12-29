package com.networknt.openapi.parameter;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.networknt.oas.model.Parameter;
import com.networknt.oas.model.Schema;
import com.networknt.openapi.OpenApiHandler;

import io.undertow.server.HttpServerExchange;
import io.undertow.util.AttachmentKey;

public class QueryParameterDeserializer implements ParameterDeserializer{
	public QueryParameterDeserializer() {
	}

	@Override
	public AttachmentKey<Map<String, Object>> getAttachmentKey(){
		return OpenApiHandler.DESERIALIZED_QUERY_PARAMETERS;
	}

	@Override
	public StyleParameterDeserializer getStyleDeserializer(String style) {
		QueryParameterStyle styleDef = QueryParameterStyle.of(style);

		if (null==styleDef) {
			return null;
		}

		return styleDef.getDeserializer();
	}

	@Override
	public boolean isApplicable(HttpServerExchange exchange, Parameter parameter, Set<String> candidateParams) {
		var query = exchange.getQueryParameters();
		String name = parameter.getName();
		if (isExplodedFormObject(parameter)) {
			var properties = parameter.getSchema().getProperties();
			return properties != null && properties.keySet().stream().anyMatch(query::containsKey);
		}

		// Only deepObject uses a bracketed key as a substitute for the parameter name.
		return query.containsKey(name) || (QueryParameterStyle.is(parameter.getStyle(), QueryParameterStyle.DEEPOBJECT)
				&& candidateParams.contains(name));
	}

	public static boolean isExplodedFormObject(Parameter parameter) {
		return QueryParameterStyle.is(parameter.getStyle(), QueryParameterStyle.FORM)
				&& StyleParameterDeserializer.getValueType(parameter) == ValueType.OBJECT
				&& QueryParameterStyle.FORM.getDeserializer().isExploded(parameter);
	}
}

class FormStyleDeserializer implements StyleParameterDeserializer{
	@Override
	public boolean isExploded(Parameter parameter) {
		// OpenAPI defaults explode to true for form, including the implicit query style.
		return !Boolean.FALSE.equals(parameter.getExplode());
	}

	@Override
	public Object deserialize(HttpServerExchange exchange, Parameter parameter, ValueType valueType, boolean exploade) {
		if (exploade && valueType == ValueType.ARRAY) {
			return List.copyOf(exchange.getQueryParameters().get(parameter.getName()));
		}
		if (exploade) {
			Map<String, String> result = new HashMap<>();
			for (String property : parameter.getSchema().getProperties().keySet()) {
				var supplied = exchange.getQueryParameters().get(property);
				if (supplied != null) result.put(property, getFirst(supplied, property));
			}
			return result;
		}

		var form = RawFormQuery.get(exchange, parameter.getName());
		var decode = form.decode();
		if (valueType == ValueType.ARRAY) {
			List<String> items = new ArrayList<>();
			for (String value : form.fields()) {
				for (String item : asList(value, Delimiters.COMMA)) items.add(decode.apply(item));
			}
			return items;
		}

		Map<String, String> result = new HashMap<>();
		for (String value : form.fields()) {
			asMap(value, Delimiters.COMMA).forEach((key, item) -> result.put(decode.apply(key), decode.apply(item)));
		}
		return result;
	}

	@Override
	public boolean isApplicable(ValueType valueType, boolean expload) {
		return valueType == ValueType.ARRAY || valueType == ValueType.OBJECT;
	}
}

class SpaceDelimitedStyleDeserializer implements StyleParameterDeserializer{
	@Override
	public Object deserialize(HttpServerExchange exchange, Parameter parameter, ValueType valueType, boolean exploade) {
		Collection<String> values = exchange.getQueryParameters().get(parameter.getName());

		List<String> valueList = new ArrayList<>();

		values.forEach(v->valueList.addAll(asList(v, Delimiters.SPACE)));

		return valueList;
	}

	@Override
	public boolean isApplicable(ValueType valueType, boolean expload) {
		return (valueType == ValueType.ARRAY && !expload);
	}
}

class PipeDelimitedStyleDeserializer implements StyleParameterDeserializer{
	@Override
	public Object deserialize(HttpServerExchange exchange, Parameter parameter, ValueType valueType, boolean exploade) {
		Collection<String> values = exchange.getQueryParameters().get(parameter.getName());

		List<String> valueList = new ArrayList<>();

		values.forEach(v->valueList.addAll(asList(v, Delimiters.PIPE)));

		return valueList;
	}

	@Override
	public boolean isApplicable(ValueType valueType, boolean exploade) {
		return (valueType == ValueType.ARRAY && !exploade);
	}
}

class DeepObjectStyleDeserializer implements StyleParameterDeserializer{
	@Override
	public Object deserialize(HttpServerExchange exchange, Parameter parameter, ValueType valueType, boolean exploade) {
		Map<String, String> valueMap = new HashMap<>();
		Schema schema = parameter.getSchema();
		for (String property : schema.getProperties().keySet()) {
			var supplied = exchange.getQueryParameters().get(makeKey(parameter.getName(), property));
			if (supplied != null) {
				valueMap.put(property, getFirst(supplied, property));
			}
		}

		return valueMap;
	}

	@Override
	public boolean isApplicable(ValueType valueType, boolean exploade) {
		return valueType == ValueType.OBJECT  && exploade;
	}

	private String makeKey(String paramName, String prop) {
		return String.format("%s[%s]", paramName, prop);
	}
}
