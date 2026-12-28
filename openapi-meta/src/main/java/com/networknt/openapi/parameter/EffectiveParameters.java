package com.networknt.openapi.parameter;

import com.networknt.oas.model.Parameter;
import com.networknt.openapi.OpenApiOperation;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class EffectiveParameters {
    private EffectiveParameters() {
    }

    /** Cookie names are case-sensitive. An operation replaces the entire path-level definition. */
    public static Collection<Parameter> cookies(OpenApiOperation operation) {
        var path = operation.getPathObject().getParameters();
        var local = operation.getOperation().getParameters();
        if (path.isEmpty() && local.isEmpty()) return List.of();

        var cookies = new LinkedHashMap<String, Parameter>();
        addCookies(cookies, path);
        addCookies(cookies, local);
        return cookies.values();
    }

    private static void addCookies(Map<String, Parameter> cookies, Collection<Parameter> parameters) {
        for (Parameter parameter : parameters) {
            if (ParameterType.is(parameter.getIn(), ParameterType.COOKIE)) {
                cookies.put(parameter.getName(), parameter);
            }
        }
    }
}
