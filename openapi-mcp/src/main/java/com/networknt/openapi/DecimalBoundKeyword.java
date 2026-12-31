package com.networknt.openapi;

import com.networknt.schema.ExecutionContext;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaContext;
import com.networknt.schema.SchemaException;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.keyword.BaseKeywordValidator;
import com.networknt.schema.keyword.Keyword;
import com.networknt.schema.keyword.KeywordType;
import com.networknt.schema.keyword.KeywordValidator;
import com.networknt.schema.path.NodePath;
import com.networknt.schema.utils.JsonNodeTypes;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;

/**
 * The OpenAPI 3.0 minimum or maximum keyword, with its boolean exclusiveMinimum or exclusiveMaximum, comparing
 * numbers as BigDecimal. json-schema-validator 3.0.9 compares an integer schema's bound with JsonNode.asLong(), which
 * throws for a decimal value outside the long range (e.g. 1e20), so the validation fails instead of reporting an
 * error, and the other branches of an anyOf or oneOf are not evaluated. Errors have the same messages as the
 * library's.
 */
final class DecimalBoundKeyword implements Keyword {
    static final DecimalBoundKeyword MINIMUM = new DecimalBoundKeyword(KeywordType.MINIMUM, "exclusiveMinimum", -1);
    static final DecimalBoundKeyword MAXIMUM = new DecimalBoundKeyword(KeywordType.MAXIMUM, "exclusiveMaximum", 1);

    private final KeywordType type;
    private final String exclusiveKeyword;
    // The sign of value.compareTo(bound) that is outside the bound: -1 below a minimum, 1 above a maximum.
    private final int outside;

    private DecimalBoundKeyword(KeywordType type, String exclusiveKeyword, int outside) {
        this.type = type;
        this.exclusiveKeyword = exclusiveKeyword;
        this.outside = outside;
    }

    @Override
    public String getValue() {
        return type.getValue();
    }

    @Override
    public KeywordValidator newValidator(SchemaLocation schemaLocation, JsonNode schemaNode, Schema parentSchema,
                                         SchemaContext schemaContext) {
        return new Validator(schemaLocation, schemaNode, parentSchema, schemaContext);
    }

    private final class Validator extends BaseKeywordValidator {
        private final String boundText;
        private final BigDecimal bound;
        private final boolean exclusive;

        Validator(SchemaLocation schemaLocation, JsonNode schemaNode, Schema parentSchema, SchemaContext schemaContext) {
            super(type, schemaNode, schemaLocation, parentSchema, schemaContext);
            if (!schemaNode.isNumber()) throw new SchemaException(getValue() + " value is not a number");
            boundText = schemaNode.asString();
            bound = new BigDecimal(boundText);
            exclusive = parentSchema.getSchemaNode().path(exclusiveKeyword).asBoolean(false);
        }

        @Override
        public void validate(ExecutionContext executionContext, JsonNode node, JsonNode rootNode, NodePath instanceLocation) {
            if (!JsonNodeTypes.isNumber(node, schemaContext.getSchemaRegistryConfig())) return;
            int compare = node.decimalValue().compareTo(bound);
            if (compare == outside || exclusive && compare == 0) {
                executionContext.addError(error().instanceNode(node).instanceLocation(instanceLocation)
                        .evaluationPath(executionContext.getEvaluationPath())
                        .locale(executionContext.getExecutionConfig().getLocale())
                        .arguments(boundText).build());
            }
        }
    }
}
