package com.non.chain.agent;

import com.non.chain.ChatChunk;
import com.non.chain.ChatResult;
import com.non.chain.Message;
import com.non.chain.OutputFormat;
import com.non.chain.provider.LLM;
import com.non.chain.tool.Tool;
import com.non.chain.tool.ToolCall;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/** 测试用 fake 模型：按预设顺序返回响应，并记录每次实际收到的消息与工具定义。 */
final class FakeRunLlm implements LLM {

    private final List<ChatResult> responses;
    private int index = 0;
    private final List<List<Message>> capturedMessages = new ArrayList<>();
    private final List<List<Tool>> capturedTools = new ArrayList<>();

    FakeRunLlm(List<ChatResult> responses) {
        this.responses = new ArrayList<>(responses);
    }

    FakeRunLlm(ChatResult... responses) {
        this.responses = new ArrayList<>();
        Collections.addAll(this.responses, responses);
    }

    List<List<Message>> capturedMessages() {
        return capturedMessages;
    }

    List<List<Tool>> capturedTools() {
        return capturedTools;
    }

    List<Tool> lastTools() {
        return capturedTools.isEmpty() ? Collections.emptyList() : capturedTools.get(capturedTools.size() - 1);
    }

    private ChatResult next(List<Message> messages, List<Tool> tools) {
        capturedMessages.add(new ArrayList<>(messages));
        capturedTools.add(tools == null ? Collections.emptyList() : new ArrayList<>(tools));
        return responses.get(Math.min(index++, responses.size() - 1));
    }

    @Override
    public ChatResult chat(String systemMessage, String userMessage, OutputFormat outputFormat) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ChatResult chat(List<Message> messages, OutputFormat outputFormat) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ChatResult chat(String systemMessage, String userMessage, List<Tool> tools, OutputFormat outputFormat) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ChatResult chat(List<Message> messages, List<Tool> tools, OutputFormat outputFormat) {
        return next(messages, tools);
    }

    @Override
    public ChatResult streamChat(String systemMessage, String userMessage, OutputFormat outputFormat, Consumer<ChatChunk> callback) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ChatResult streamChat(List<Message> messages, OutputFormat outputFormat, Consumer<ChatChunk> callback) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ChatResult streamChat(String systemMessage, String userMessage, List<Tool> tools, OutputFormat outputFormat, Consumer<ChatChunk> callback) {
        throw new UnsupportedOperationException();
    }

    @Override
    public ChatResult streamChat(List<Message> messages, List<Tool> tools, OutputFormat outputFormat, Consumer<ChatChunk> callback) {
        ChatResult response = next(messages, tools);
        if (response.content() != null && !response.content().isEmpty()) {
            callback.accept(new ChatChunk(response.content(), null, null, null));
        }
        if (response.hasToolCalls()) {
            List<ChatChunk.DeltaToolCall> deltas = new ArrayList<>();
            for (int i = 0; i < response.toolCalls().size(); i++) {
                ToolCall tc = response.toolCalls().get(i);
                deltas.add(new ChatChunk.DeltaToolCall(i, tc.id(), tc.name(), tc.arguments()));
            }
            callback.accept(new ChatChunk(null, null, deltas, null));
        }
        callback.accept(new ChatChunk(null, null, null, "stop"));
        return response;
    }

    static ChatResult toolCalls(ToolCall... calls) {
        List<ToolCall> list = new ArrayList<>();
        Collections.addAll(list, calls);
        return new ChatResult(null, null, list);
    }
}
