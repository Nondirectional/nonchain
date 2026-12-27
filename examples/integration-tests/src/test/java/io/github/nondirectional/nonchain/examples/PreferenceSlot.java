package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.core.RunId;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.VersionedText.Update.*;

/** Test host with exactly one pre-provisioned, write-once preference. No general memory service. */
final class PreferenceSlot implements LongTermMemory {
    static final ResourceKey<String> CONSENT = ResourceKey.of("approved-drink", String.class);

    private final DataSource source;
    private final String slot;
    private final RunIdentity identity;
    private final String agent;
    final AtomicInteger updates = new AtomicInteger();
    final AtomicInteger deletions = new AtomicInteger();

    private PreferenceSlot(DataSource source, String slot, RunIdentity identity, String agent) {
        this.source = source;
        this.slot = slot;
        this.identity = identity;
        this.agent = agent;
    }

    static PreferenceSlot create(DataSource source, SessionKey owner) throws SQLException {
        var id = UUID.randomUUID().toString();
        try (var connection = source.getConnection(); var ddl = connection.createStatement()) {
            ddl.execute("""
                    CREATE TABLE IF NOT EXISTS nonchain_it_preferences (
                        slot VARCHAR(36) PRIMARY KEY, revision BIGINT NOT NULL,
                        tenant_id VARCHAR(64) NOT NULL, user_id VARCHAR(64) NOT NULL, agent_id VARCHAR(64) NOT NULL,
                        drink VARCHAR(64), from_session VARCHAR(64), from_run VARCHAR(36))
                    """);
            try (var insert = connection.prepareStatement("""
                    INSERT INTO nonchain_it_preferences (slot, revision, tenant_id, user_id, agent_id)
                    VALUES (?, 0, ?, ?, ?)
                    """)) {
                insert.setString(1, id);
                insert.setString(2, owner.identity().tenantId());
                insert.setString(3, owner.identity().userId());
                insert.setString(4, owner.agentId());
                if (insert.executeUpdate() != 1) throw new IllegalStateException("Missing preference slot");
            }
        }
        return new PreferenceSlot(source, id, owner.identity(), owner.agentId());
    }

    PreferenceSlot reopen() {
        return new PreferenceSlot(source, slot, identity, agent);
    }

    VersionedText stored() {
        try (var connection = source.getConnection(); var query = connection.prepareStatement("""
                SELECT tenant_id, user_id, agent_id, revision, drink, from_session, from_run
                FROM nonchain_it_preferences WHERE slot=?
                """)) {
            query.setString(1, slot);
            try (var row = query.executeQuery()) {
                if (!row.next()) throw new IllegalStateException("Missing preference slot");
                long version = row.getLong("revision");
                var content = version == 0 ? Optional.<VersionedText.Content>empty()
                        : Optional.of(new VersionedText.Content(row.getString("drink"),
                                row.getString("from_session"), RunId.parse(row.getString("from_run"))));
                return new VersionedText(new RunIdentity(row.getString("tenant_id"), row.getString("user_id")),
                        row.getString("agent_id"), "drink", version, content);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Preference read failed");
        }
    }

    private boolean owns(RunContext context, String key) {
        return key.equals("drink") && identity.equals(context.identity()) && agent.equals(context.session().agentId());
    }

    @Override public VersionedText recall(RunContext context, String key) {
        context.cancellation().throwIfCancelled();
        if (!owns(context, key) || !context.canReadPersonalData()) throw new SecurityException();
        var value = stored();
        context.cancellation().throwIfCancelled();
        if (!value.identity().equals(identity) || !value.agentId().equals(agent) || !context.canReadPersonalData()) {
            throw new SecurityException();
        }
        return value;
    }

    @Override public VersionedText.Update remember(ToolContext context, String key, long expected, String value) {
        updates.incrementAndGet();
        if (!owns(context, key) || expected != 0 || context.get(CONSENT).filter(value::equals).isEmpty()
                || !context.canUpdatePersonalData()) return DENIED;
        try (var connection = source.getConnection(); var update = connection.prepareStatement("""
                UPDATE nonchain_it_preferences SET revision=1, drink=?, from_session=?, from_run=?
                WHERE slot=? AND revision=0
                """)) {
            update.setString(1, value);
            update.setString(2, context.session().sessionId());
            update.setString(3, context.runId().toString());
            update.setString(4, slot);
            if (context.cancellation().isCancelled() || !context.canUpdatePersonalData()) return DENIED;
            return update.executeUpdate() == 1 ? APPLIED : CONFLICT;
        } catch (SQLException failure) {
            throw new IllegalStateException("Unconfirmed preference write");
        }
    }

    @Override public VersionedText.Update forget(ToolContext context, String key, long expected) {
        deletions.incrementAndGet();
        return DENIED;
    }
}
