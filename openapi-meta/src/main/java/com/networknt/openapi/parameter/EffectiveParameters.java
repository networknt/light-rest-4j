package com.networknt.openapi.parameter;

import com.networknt.oas.model.Parameter;
import com.networknt.openapi.OpenApiOperation;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.AttachmentKey;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The parameter declarations for one matched operation, shared by parsing and validation. */
public final class EffectiveParameters {
    private static final AttachmentKey<EffectiveParameters> KEY = AttachmentKey.create(EffectiveParameters.class);
    private final OpenApiOperation operation;
    private final Map<ParameterType, Map<String, Parameter>> parameters = new EnumMap<>(ParameterType.class);

    private EffectiveParameters(OpenApiOperation operation) {
        this.operation = operation;
        add(operation.getPathObject().getParameters());
        add(operation.getOperation().getParameters());
    }

    public static EffectiveParameters resolve(HttpServerExchange exchange, OpenApiOperation operation) {
        var current = exchange.getAttachment(KEY);
        if (current == null || current.operation != operation) {
            current = new EffectiveParameters(operation);
            exchange.putAttachment(KEY, current);
        }
        return current;
    }

    private void add(Collection<Parameter> declarations) {
        for (Parameter parameter : declarations) {
            ParameterType type = ParameterType.of(parameter.getIn());
            if (type == null) continue;
            // Only header names ignore case. Replace the whole declaration, including its schema and style.
            String key = type == ParameterType.HEADER ? parameter.getName().toLowerCase(Locale.ROOT) : parameter.getName();
            parameters.computeIfAbsent(type, ignored -> new LinkedHashMap<>()).put(key, parameter);
        }
    }

    public Collection<Parameter> ofType(ParameterType type) {
        var group = parameters.get(type);
        return group == null ? List.of() : Collections.unmodifiableCollection(group.values());
    }

    public Parameter path(String name) {
        return parameters.getOrDefault(ParameterType.PATH, Map.of()).get(name);
    }

    public static Collection<Parameter> cookies(OpenApiOperation operation) {
        return new EffectiveParameters(operation).ofType(ParameterType.COOKIE);
    }
}
