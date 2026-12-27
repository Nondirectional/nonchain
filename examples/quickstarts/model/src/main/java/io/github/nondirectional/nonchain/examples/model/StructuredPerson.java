package io.github.nondirectional.nonchain.examples.model;

import io.github.nondirectional.nonchain.model.*;

import java.util.List;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.STRUCTURED_OUTPUT;

public final class StructuredPerson {
    private StructuredPerson() {}

    public record Person(String name, int age) {}

    static final String VALID = "{\"name\":\"张三\",\"age\":28}";
    static final String TRUNCATED = VALID.substring(0, VALID.length() - 1);
    static final String WRONG_TYPE = VALID.replace("28", "\"二十八\"");

    static Person extract(String reply) {
        var model = new AbstractChatModel(new ModelConfig("extract", ModelCapabilities.unknown(STRUCTURED_OUTPUT))) {
            @Override
            protected ModelResponse doGenerate(ModelRequest request) {
                request.throwIfCancelled();
                if (!StructuredOutput.of(Person.class).schema().equals(request.outputSchema())) {
                    throw new IllegalArgumentException("Expected a Person schema");
                }
                return ModelResponse.text(reply);
            }
        };
        return model.generate("张三今年 28 岁", Person.class);
    }

    public static void main(String[] args) {
        for (String reply : List.of(VALID, TRUNCATED, WRONG_TYPE)) {
            try {
                System.out.println(extract(reply));
            } catch (OutputParseException error) {
                System.out.println("响应不是合法 JSON");
            } catch (OutputValidationException error) {
                System.out.println("字段不符合要求 " + error.path());
            }
        }
    }
}
