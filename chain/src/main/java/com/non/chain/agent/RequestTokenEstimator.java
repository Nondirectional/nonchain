package com.non.chain.agent;

import com.non.chain.Message;
import com.non.chain.provider.LLM;
import com.non.chain.tool.Tool;

import java.util.List;

/** Estimates all input tokens for one prepared model request. */
@FunctionalInterface
public interface RequestTokenEstimator {

    /**
     * Receives the visible messages and authorized tool definitions that will be sent.
     * Include the adapter's encoding, request overhead and any additional input it will send.
     * A negative result or an exception rejects the request.
     */
    long estimate(LLM model, List<Message> preparedMessages, List<Tool> tools, boolean streaming);
}
