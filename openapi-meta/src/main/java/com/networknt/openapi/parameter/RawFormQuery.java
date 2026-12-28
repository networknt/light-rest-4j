package com.networknt.openapi.parameter;

import io.undertow.server.HttpServerExchange;
import io.undertow.util.AttachmentKey;
import io.undertow.util.QueryParameterUtils;

import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/** Retain literal comma boundaries lost in Undertow's decoded query parameters. */
final class RawFormQuery {
    private static final AttachmentKey<RawFormQuery> KEY = AttachmentKey.create(RawFormQuery.class);

    record Values(Collection<String> fields, UnaryOperator<String> decode) {}

    private final Map<String, List<String>> values;
    private final Charset charset;

    private RawFormQuery(HttpServerExchange exchange) {
        String query = exchange.getQueryString();
        if (query == null || (!query.contains("%2C") && !query.contains("%2c"))) {
            charset = null;
            values = Map.of();
            return;
        }
        String encoding = exchange.getConnection() == null ? StandardCharsets.UTF_8.name()
                : QueryParameterUtils.getQueryParamEncoding(exchange);
        charset = encoding == null ? null : Charset.forName(encoding);
        if (charset == null) {
            values = Map.of(); // Undertow URL decoding is disabled.
            return;
        }
        values = new HashMap<>();
        for (String pair : query.split("&")) {
            int separator = pair.indexOf('=');
            String name = decode(separator < 0 ? pair : pair.substring(0, separator));
            String value = separator < 0 ? "" : pair.substring(separator + 1);
            values.computeIfAbsent(name, ignored -> new ArrayList<>()).add(value);
        }
    }

    static Values get(HttpServerExchange exchange, String name) {
        var query = exchange.getAttachment(KEY);
        if (query == null) {
            query = new RawFormQuery(exchange);
            exchange.putAttachment(KEY, query);
        }
        var current = exchange.getQueryParameters().get(name);
        var raw = query.values.get(name);
        // An earlier handler may have replaced or added values since the URI was parsed.
        if (raw != null && query.matches(raw, current)) {
            return new Values(raw, query::decode);
        }
        return new Values(current, UnaryOperator.identity());
    }

    private boolean matches(List<String> raw, Collection<String> current) {
        if (raw.size() != current.size()) return false;
        int i = 0;
        for (String value : current) {
            if (!decode(raw.get(i++)).equals(value)) return false;
        }
        return true;
    }

    private String decode(String token) {
        return URLDecoder.decode(token, charset);
    }
}
