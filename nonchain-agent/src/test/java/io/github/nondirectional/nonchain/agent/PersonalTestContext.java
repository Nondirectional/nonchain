package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;

final class PersonalTestContext {
    static final RunIdentity ALICE = new RunIdentity("tenant", "alice");
    static final SessionKey HOME = new SessionKey(ALICE, "reader", "home");

    private PersonalTestContext() {}

    static ToolContext editor(SessionKey session) {
        return context(session, true, true);
    }

    static ToolContext context(SessionKey session, boolean privateContext, boolean sideEffect) {
        var spec = AgentSpec.builder().name(session.agentId()).model(ScriptedChatModel.of()).build();
        var request = RunRequest.builder().identity(session.identity()).sessionId(session.sessionId())
                .privateContext(privateContext).input("question").build();
        var run = new Run(spec, request, Session.empty(session));
        return sideEffect
                ? new ToolContext(run, new ToolEffect(run.id, 1, 1, "edit", ToolEffect.Status.PENDING),
                        new ToolContext.PersonalAccess(() -> null))
                : new ToolContext(run);
    }
}
