package com.non.chain.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.non.chain.ContentPart;
import com.non.chain.Message;
import com.non.chain.TextPart;
import com.non.chain.memory.JtokkitTokenizer;
import com.non.chain.provider.LLM;
import com.non.chain.tool.Tool;
import com.non.chain.tool.ToolCall;

import java.util.List;

/** Text-only estimate for the framework's chat message and function schema representation. */
final class DefaultRequestTokenEstimator implements RequestTokenEstimator {

    static final DefaultRequestTokenEstimator INSTANCE = new DefaultRequestTokenEstimator();
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final int REQUEST_OVERHEAD = 12;
    private static final int MESSAGE_OVERHEAD = 4;
    private static final int FUNCTION_OVERHEAD = 8;
    private static final int CONTENT_PART_OVERHEAD = 4;
    private static final int STREAM_OVERHEAD = 4;

    private static final class Encoding {
        private static final JtokkitTokenizer TOKENIZER = JtokkitTokenizer.defaults();
    }

    @Override
    public long estimate(LLM model, List<Message> messages, List<Tool> tools, boolean streaming) {
        long estimate = REQUEST_OVERHEAD + (streaming ? STREAM_OVERHEAD : 0);
        for (Message message : messages) {
            estimate = Math.addExact(estimate, estimateMessage(message));
        }
        for (Tool tool : tools) {
            estimate = Math.addExact(estimate, FUNCTION_OVERHEAD);
            estimate = addText(estimate, "function");
            try {
                estimate = addText(estimate, JSON.writeValueAsString(tool.toFunctionDefinition()));
            } catch (JsonProcessingException e) {
                throw new IllegalArgumentException("Unable to estimate tool schema", e);
            }
        }
        return estimate;
    }

    private static long estimateMessage(Message message) {
        long count = addText(MESSAGE_OVERHEAD, message.role());
        switch (message.role()) {
            case "user":
                if (message.contentParts() != null && !message.contentParts().isEmpty()) {
                    for (ContentPart part : message.contentParts()) {
                        if (!(part instanceof TextPart)) {
                            throw new IllegalArgumentException("Unsupported content in text token estimate");
                        }
                        count = addText(Math.addExact(count, CONTENT_PART_OVERHEAD), "text");
                        count = addText(count, ((TextPart) part).text());
                    }
                    return count;
                }
                return addText(count, message.content());
            case "assistant":
                count = addText(count, message.content());
                if (message.toolCalls() != null) {
                    for (ToolCall call : message.toolCalls()) {
                        count = addText(Math.addExact(count, FUNCTION_OVERHEAD), "function");
                        count = addText(count, call.id());
                        count = addText(count, call.name());
                        count = addText(count, call.arguments());
                    }
                }
                return count;
            case "tool":
                return addText(addText(count, message.toolCallId()), message.content());
            case "system":
                return addText(count, message.content());
            default:
                throw new IllegalArgumentException("Unsupported role in text token estimate");
        }
    }

    private static long addText(long count, String text) {
        return Math.addExact(count, Encoding.TOKENIZER.estimateOrdinaryTokenCount(text));
    }
}
