package io.github.nondirectional.nonchain.examples;

import com.mysql.cj.jdbc.MysqlDataSource;
import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.jdbc.JdbcDialect;
import io.github.nondirectional.nonchain.jdbc.JdbcStores;
import io.github.nondirectional.nonchain.model.*;
import org.h2.jdbcx.JdbcDataSource;
import org.postgresql.ds.PGSimpleDataSource;

import javax.sql.DataSource;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Function;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

/** Each scenario has a new tenant. Only the explicit local integration run selects a server. */
final class PersonalHost {
    record Mode(boolean stream, boolean trace) {}
    static final List<Mode> MODES = List.of(new Mode(false, false), new Mode(false, true),
            new Mode(true, false), new Mode(true, true));

    private final String tenant = UUID.randomUUID().toString();
    private final String engine = System.getProperty("nonchain.test.jdbc", "h2");
    final DataSource source = dataSource();
    final JdbcStores stores = reopen();
    final Mode mode;

    PersonalHost(Mode mode) {
        this.mode = mode;
        stores.createTables();
    }

    RunIdentity identity(String user) {
        return new RunIdentity(tenant, user);
    }

    JdbcStores reopen() {
        return new JdbcStores(source, engine.equals("postgres") ? JdbcDialect.POSTGRESQL : JdbcDialect.MYSQL);
    }

    AgentRuntime.Builder runtime() {
        var active = reopen();
        return AgentRuntime.builder().sessionStore(active.sessions())
                .telemetry(mode.trace ? Telemetry.metadata(active.traces()) : Telemetry.off());
    }

    Channels channels() {
        return new Channels();
    }

    final class Channels {
        final List<RunEvent> events = new CopyOnWriteArrayList<>();
        final List<ChildProgress> progress = new CopyOnWriteArrayList<>();
        final List<String> text = new CopyOnWriteArrayList<>();
        final List<String> thinking = new CopyOnWriteArrayList<>();

        RunRequest.Builder request(SessionKey key, String input) {
            var request = RunRequest.builder().identity(key.identity()).sessionId(key.sessionId()).input(input)
                    .privateContext(true).onEvent(events::add).onChildProgress(progress::add);
            if (mode.stream) request.onText(text::add).onThinking(thinking::add);
            return request;
        }

        void verify(SessionKey key, RunResult result, RunStatus status, Optional<TokenUsage> usage) {
            assertEquals(status, result.status());
            assertEquals(usage, result.usage());
            var id = result.runId();
            assertEquals(new RunEvent.Started(id), events.getFirst());
            assertEquals(new RunEvent.Terminal(id, status, result.steps().size()), events.getLast());
            assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
            assertTrue(events.stream().allMatch(event -> event.runId().equals(id)));
            assertTrue(progress.stream().allMatch(child -> child.link().parentRunId().equals(id)));
            assertFalse((events.toString() + progress).contains("secret-"));
            var responses = mode.stream ? result.steps().stream().map(Step::response).toList()
                    : List.<ModelResponse>of();
            assertEquals(responses.stream().map(ModelResponse::text).filter(s -> !s.isEmpty()).toList(), text);
            assertEquals(responses.stream().map(ModelResponse::thinking).filter(s -> !s.isEmpty()).toList(), thinking);
            var trace = verifyTrace(key, id, status, usage);
            trace.ifPresent(saved -> {
                assertEquals(result.failure(), saved.failure());
                assertEquals(result.steps().size(), saved.completedSteps());
            });
        }
    }

    Optional<RunTrace> verifyTrace(SessionKey key, RunId id, RunStatus status, Optional<TokenUsage> usage) {
        var db = reopen();
        var otherTenant = new SessionKey(new RunIdentity("other-" + key.identity().tenantId(),
                key.identity().userId()), key.agentId(), key.sessionId());
        assertEquals(Session.empty(otherTenant), db.sessions().load(otherTenant));
        assertTrue(db.traces().find(otherTenant, id).isEmpty());
        var trace = db.traces().find(key, id);
        assertEquals(mode.trace, trace.isPresent());
        trace.ifPresent(value -> {
            assertEquals(id, value.runId());
            assertEquals(status, value.status());
            assertEquals(usage, value.usage());
            var json = TraceCodec.encode(value);
            assertFalse(json.contains("secret-"));
            assertFalse(json.contains(tenant));
            assertEquals(value, TraceCodec.decode(json));
        });
        return trace;
    }

    static TraceSpan toolSpan(RunTrace trace, int slot) {
        return trace.spans().stream().filter(s -> s.kind() == TraceSpan.Kind.TOOL && s.step() == 1
                && s.position() == slot).findFirst().orElseThrow();
    }

    static Optional<TokenUsage> units(int n) {
        return Optional.of(new TokenUsage(7L * n, 3L * n));
    }

    static ModelResponse answer(String value) {
        return new ModelResponse(value, "secret-thinking-" + value, List.of(), StopReason.STOP, units(1));
    }

    static ModelResponse calls(ToolCall... calls) {
        return ModelResponse.tools(List.of(calls)).withUsage(units(1).orElseThrow());
    }

    static String body(List<Message> messages) {
        var text = new StringBuilder();
        for (var message : messages) {
            text.append(message.toolCallId()).append(message.text()).append('\n');
            for (var call : message.toolCalls()) {
                text.append(call.id()).append(call.name()).append(call.arguments()).append('\n');
            }
        }
        return text.toString();
    }

    ChatModel model(Function<ModelRequest, ModelResponse> script) {
        return model(mode.stream, script);
    }

    static ChatModel model(boolean streaming, Function<ModelRequest, ModelResponse> script) {
        return new AbstractChatModel(new ModelConfig("local", ModelCapabilities.of(8192, 1024,
                TOOLS, PRIVATE_CONTEXT, MEASURABLE_INPUT, MULTIPLE_SYSTEM_MESSAGES, STREAMING))) {
            @Override protected ModelResponse doGenerate(ModelRequest request) {
                assertFalse(streaming);
                request.throwIfCancelled();
                return script.apply(request);
            }

            @Override protected ModelResponse doStream(ModelRequest request, Consumer<ModelDelta> listener) {
                assertTrue(streaming);
                request.throwIfCancelled();
                var response = script.apply(request);
                if (!response.thinking().isEmpty()) listener.accept(new ModelDelta.Thinking(response.thinking()));
                if (!response.text().isEmpty()) listener.accept(new ModelDelta.Text(response.text()));
                for (int i = 0; i < response.toolCalls().size(); i++) {
                    var call = response.toolCalls().get(i);
                    listener.accept(new ModelDelta.ToolFragment(i, call.id(), call.name(), call.arguments()));
                }
                listener.accept(new ModelDelta.Finished(response.stopReason()));
                return response;
            }
        };
    }

    static void meet(CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        } catch (BrokenBarrierException | TimeoutException failure) {
            throw new AssertionError(failure);
        }
    }

    private DataSource dataSource() {
        if (engine.equals("h2")) {
            var h2 = new JdbcDataSource();
            h2.setURL("jdbc:h2:mem:personal;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
            return h2;
        }
        int port = Integer.parseInt(System.getProperty("nonchain.test.port"));
        var password = Objects.requireNonNull(System.getenv("NONCHAIN_TEST_JDBC_PASSWORD"));
        var endpoint = "127.0.0.1:" + port + "/nonchain_it";
        return switch (engine) {
            case "mysql" -> {
                var mysql = new MysqlDataSource();
                mysql.setUrl("jdbc:mysql://" + endpoint + "?sslMode=DISABLED&allowPublicKeyRetrieval=true");
                mysql.setUser("nonchain_it");
                mysql.setPassword(password);
                yield mysql;
            }
            case "postgres" -> {
                var postgres = new PGSimpleDataSource();
                postgres.setUrl("jdbc:postgresql://" + endpoint + "?sslmode=disable");
                postgres.setUser("nonchain_it");
                postgres.setPassword(password);
                yield postgres;
            }
            default -> throw new IllegalArgumentException("Unknown test engine");
        };
    }
}
