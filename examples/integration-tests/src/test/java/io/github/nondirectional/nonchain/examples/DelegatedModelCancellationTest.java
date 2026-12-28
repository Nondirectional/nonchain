package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.model.*;
import io.github.nondirectional.nonchain.openai.OpenAICompatibleModel;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class DelegatedModelCancellationTest {
    private static final ModelCapabilities LIMITS = ModelCapabilities.of(100, 50, PRIVATE_CONTEXT, TOOLS,
            STREAMING, MEASURABLE_INPUT);

    private record Empty() {}

    @ParameterizedTest(name = "stream={0}")
    @ValueSource(booleans = {false, true})
    void parentLimitStopsASecondPreparedChildInsideBothTransportsBeforeTheSdkSend(boolean stream) throws Exception {
        var parentCalls = new AtomicInteger();
        var parent = new AbstractChatModel(new ModelConfig("office", LIMITS)) {
            @Override protected ModelResponse doGenerate(ModelRequest input) {
                parentCalls.incrementAndGet();
                return ModelResponse.tools(List.of(new ToolCall("spawn", DelegationCatalog.DELEGATE, """
                        {"target":"worker","task":"private-draft","background":true}
                        """)));
            }
            @Override protected ModelResponse doStream(ModelRequest input, Consumer<ModelDelta> listener) {
                return doGenerate(input);
            }
        };
        var atSend = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var prepared = new AtomicInteger();
        var childWorker = new AtomicReference<Thread>();
        var secondRequest = new AtomicReference<ModelRequest>();
        var observed = new AtomicInteger();
        var toolCalls = new AtomicInteger();
        try (var server = ChatEndpoint.firstTool("fixture");
             var adapter = OpenAICompatibleModel.builder().endpoint(server.url()).apiKey("fixture")
                     .model("worker").capabilities(LIMITS).onRequest(r -> observed.incrementAndGet())
                     .onResponse(r -> observed.incrementAndGet()).build();
             var app = AgentRuntime.builder().authorization(a -> true)
                     .contextProvider(ctx -> ContextSnapshot.of("parent-policy", List.of("private-reference")))
                     .tokenBudget(TokenBudget.reserveOutput(10, (model, config, request, streaming) -> {
                         if (model == adapter) {
                             if (prepared.incrementAndGet() == 2) {
                                 childWorker.set(Thread.currentThread());
                                 secondRequest.set(request);
                             }
                         } else if (request.messages().stream().anyMatch(m -> "spawn".equals(m.toolCallId()))) {
                             await(atSend);
                             return 91;
                         }
                         return 1;
                     })).build()) {
            var tool = Tool.define("fixture", "fixture", Empty.class, String.class, (ctx, input) -> {
                toolCalls.incrementAndGet();
                return "private-tool-reply";
            });
            var child = AgentSpec.builder().name("worker").model(adapter).instructions("draft only").tools(tool).build();
            var agent = AgentSpec.builder().name("office").model(parent)
                    .delegations(Delegation.to(child).inheritContext().build()).build();
            var input = RunRequest.builder().identity(new RunIdentity("tenant", "owner")).sessionId("home")
                    .input("parent input").cancellation(() -> {
                        // Stop only at the real transport's post-encoding cancellation check. No provider observer
                        // or production test hook can be enabled for a private request.
                        if (childWorker.get() == Thread.currentThread() && atSend.getCount() > 0
                                && checkedByTransport()) {
                            atSend.countDown();
                            await(release);
                        }
                        return false;
                    });
            if (stream) {
                input.onText(ignored -> {});
            }
            var handle = app.start(agent, input.build(), event -> {});
            try {
                assertTrue(atSend.await(8, TimeUnit.SECONDS));
                var request = secondRequest.get();
                assertEquals(Message.toolResult("wire", "private-tool-reply"), request.messages().getLast());
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!request.cancellation().isCancelled() && System.nanoTime() < deadline) {
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
                }
                assertTrue(request.cancellation().isCancelled());
                assertFalse(handle.status().terminal());
                assertEquals(1, server.requests().size(), "The check must precede the second wire request");
            } finally {
                release.countDown();
            }
            var result = handle.await();
            assertTrue(childWorker.get().join(Duration.ofSeconds(5)));
            assertEquals(RunStatus.BUDGET_EXCEEDED, result.status());
            assertEquals(RunStatus.CANCELLED, result.children().getFirst().status());
            assertEquals(1, parentCalls.get());
            assertEquals(2, prepared.get());
            assertEquals(1, toolCalls.get());
            assertEquals(0, observed.get());
            assertEquals(1, server.requests().size());
            var first = server.requests().getFirst();
            assertEquals(stream, first.path("stream").asBoolean());
            assertEquals(10, first.path("max_completion_tokens").asInt());
            var messages = first.path("messages");
            assertEquals("user", messages.get(1).path("role").asText());
            assertTrue(messages.get(1).path("content").asText().contains("private-reference"));
            assertEquals("private-draft", messages.get(2).path("content").asText());
            assertFalse(messages.toString().contains("parent-policy"));
        }
    }

    private static boolean checkedByTransport() {
        // The adapter directly checks ModelRequest after encoding. Preparation checks from the base class come first.
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames
                .dropWhile(frame -> frame.getDeclaringClass() != ModelRequest.class)
                .skip(1).findFirst().map(frame -> frame.getDeclaringClass() == OpenAICompatibleModel.class)
                .orElse(false));
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out at adapter boundary");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }
}
