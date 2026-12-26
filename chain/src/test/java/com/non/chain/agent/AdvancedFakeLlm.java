package com.non.chain.agent;

import com.non.chain.ChatChunk;
import com.non.chain.ChatResult;
import com.non.chain.Message;
import com.non.chain.OutputFormat;
import com.non.chain.provider.AgentRequestOptions;
import com.non.chain.tool.Tool;
import com.non.chain.tool.ToolCall;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;

final class AdvancedFakeLlm extends FakeRunLlm {

    static final class Request {
        final List<Message> messages;
        final List<Tool> tools;
        final AgentRequestOptions options;
        final boolean streaming;

        Request(List<Message> messages, List<Tool> tools, AgentRequestOptions options, boolean streaming) {
            this.messages = List.copyOf(messages);
            this.tools = List.copyOf(tools);
            this.options = options;
            this.streaming = streaming;
        }

        boolean contains(String text) {
            return messages.stream().anyMatch(message -> message.content() != null && message.content().contains(text));
        }

        String lastContent() {
            return messages.get(messages.size() - 1).content();
        }
    }

    final List<Request> requests = new CopyOnWriteArrayList<>();
    private final long window;
    private final boolean multipleSystem;
    private final Function<Request, ChatResult> reply;

    AdvancedFakeLlm(long window, Function<Request, ChatResult> reply) {
        this(window, true, reply);
    }

    AdvancedFakeLlm(long window, boolean multipleSystem, Function<Request, ChatResult> reply) {
        this.window = window;
        this.multipleSystem = multipleSystem;
        this.reply = reply;
    }

    @Override
    public long contextWindow() {
        return window;
    }

    @Override
    public boolean supportsMultipleSystemMessages() {
        return multipleSystem;
    }

    @Override
    public boolean supportsAgentRequestOptions() {
        return true;
    }

    @Override
    public ChatResult chat(List<Message> messages, List<Tool> tools, OutputFormat format) {
        return respond(messages, tools, null, null);
    }

    @Override
    public ChatResult streamChat(List<Message> messages, List<Tool> tools, OutputFormat format,
                                 Consumer<ChatChunk> chunks) {
        return respond(messages, tools, null, chunks);
    }

    @Override
    public ChatResult executeAgentRequest(List<Message> messages, List<Tool> tools,
                                          AgentRequestOptions options, Consumer<ChatChunk> chunks) {
        return respond(messages, tools, options, chunks);
    }

    private ChatResult respond(List<Message> messages, List<Tool> tools, AgentRequestOptions options,
                               Consumer<ChatChunk> chunks) {
        Request request = new Request(messages, tools, options, chunks != null);
        requests.add(request);
        ChatResult result = reply.apply(request);
        if (chunks != null) {
            if (result.content() != null) {
                int middle = result.content().length() / 2;
                chunks.accept(new ChatChunk(result.content().substring(0, middle), result.thinkingContent(), null, null));
                chunks.accept(new ChatChunk(result.content().substring(middle), null, null, null));
            }
            for (ToolCall call : result.toolCalls()) {
                chunks.accept(new ChatChunk(null, null,
                        List.of(new ChatChunk.DeltaToolCall(0, call.id(), call.name(), call.arguments())), null));
            }
        }
        return result;
    }
}
