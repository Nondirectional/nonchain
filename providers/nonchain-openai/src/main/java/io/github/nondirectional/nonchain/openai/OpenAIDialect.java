package io.github.nondirectional.nonchain.openai;

/** Wire-level differences between compatible Chat Completions endpoints. */
public enum OpenAIDialect {
    OPENAI, DASHSCOPE, VLLM;

    String thinkingField() {
        return this == VLLM ? "reasoning" : "reasoning_content";
    }
}
