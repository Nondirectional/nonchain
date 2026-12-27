package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ChatModel;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;

import java.util.List;

final class ChildFixtures {
    static final RunIdentity OWNER = new RunIdentity("tenant", "operator");

    record Empty() {}

    static AgentSpec.Builder child(ChatModel model) {
        return target("writer", model);
    }

    static AgentSpec.Builder target(String name, ChatModel model) {
        return AgentSpec.builder().name(name).model(model).instructions("private instruction for " + name);
    }

    static AgentSpec.Builder parent(ChatModel model) {
        return AgentSpec.builder().name("office").model(model);
    }

    static RunRequest.Builder request() {
        return RunRequest.builder().identity(OWNER).sessionId("home").input("parent input");
    }

    static ToolCall task(String id, String name, String task, boolean background) {
        return new ToolCall(id, DelegationCatalog.DELEGATE, "{\"target\":\"" + name + "\",\"task\":"
                + StoredJson.write(task) + ",\"background\":" + background + "}");
    }

    static ModelResponse delegate(boolean background) {
        return ModelResponse.tools(List.of(task("delegate", "writer", "draft", background)));
    }

    static ModelResponse foreground() {
        return ModelResponse.tools(List.of(new ToolCall("delegate", DelegationCatalog.DELEGATE,
                "{\"target\":\"writer\",\"task\":\"draft\"}")));
    }

    static ModelResponse call(String id, String name) {
        return ModelResponse.tools(List.of(new ToolCall(id, name, "{}")));
    }

    private ChildFixtures() {}
}
