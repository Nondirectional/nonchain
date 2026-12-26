package com.non.chain.agent;

import com.non.chain.Message;

import java.util.List;

/** 测试辅助：把 Message / AgentEvent 的真实字段拼成可检字符串，避免依赖默认 Object.toString()。 */
final class TestText {

    private TestText() {}

    static String message(Message m) {
        StringBuilder sb = new StringBuilder();
        sb.append(m.role()).append('|').append(m.content()).append('|').append(m.toolCallId());
        if (m.contentParts() != null) sb.append('|').append(m.contentParts());
        if (m.toolCalls() != null) sb.append('|').append(m.toolCalls());
        return sb.toString();
    }

    static String messages(List<Message> messages) {
        StringBuilder sb = new StringBuilder();
        if (messages != null) {
            for (Message m : messages) {
                sb.append(message(m)).append('\n');
            }
        }
        return sb.toString();
    }

    static String allMessages(List<List<Message>> rounds) {
        StringBuilder sb = new StringBuilder();
        if (rounds != null) {
            for (List<Message> r : rounds) sb.append(messages(r)).append("\n");
        }
        return sb.toString();
    }

    static String events(List<AgentEvent> events) {
        StringBuilder sb = new StringBuilder();
        if (events != null) {
            for (AgentEvent e : events) {
                sb.append(event(e)).append('\n');
            }
        }
        return sb.toString();
    }

    static String event(AgentEvent e) {
        if (e instanceof AgentEvent.ToolDenied) {
            AgentEvent.ToolDenied d = (AgentEvent.ToolDenied) e;
            return "ToolDenied|" + d.toolCallId() + "|" + d.toolName() + "|" + d.publicCode() + "|" + d.message();
        }
        if (e instanceof AgentEvent.ToolStart) {
            AgentEvent.ToolStart t = (AgentEvent.ToolStart) e;
            return "ToolStart|" + t.toolName() + "|" + t.arguments();
        }
        if (e instanceof AgentEvent.ToolEnd) {
            AgentEvent.ToolEnd t = (AgentEvent.ToolEnd) e;
            return "ToolEnd|" + t.toolName() + "|" + t.result();
        }
        if (e instanceof AgentEvent.AgentError) {
            Throwable err = ((AgentEvent.AgentError) e).error();
            return "AgentError|" + (err != null ? err.getMessage() : null);
        }
        if (e instanceof AgentEvent.SkillActivated) {
            AgentEvent.SkillActivated s = (AgentEvent.SkillActivated) e;
            return "SkillActivated|" + s.skillName() + "|" + s.contentLength();
        }
        if (e instanceof AgentEvent.SubAgentSpawned) {
            AgentEvent.SubAgentSpawned s = (AgentEvent.SubAgentSpawned) e;
            return "SubAgentSpawned|" + s.subAgentId() + "|" + s.name() + "|" + s.task();
        }
        if (e instanceof AgentEvent.SubAgentStarted) {
            AgentEvent.SubAgentStarted s = (AgentEvent.SubAgentStarted) e;
            return "SubAgentStarted|" + s.subAgentId() + "|" + s.name();
        }
        if (e instanceof AgentEvent.SubAgentCompleted) {
            AgentEvent.SubAgentCompleted s = (AgentEvent.SubAgentCompleted) e;
            return "SubAgentCompleted|" + s.subAgentId() + "|" + s.name() + "|" + s.resultPreview();
        }
        if (e instanceof AgentEvent.SubAgentFailed) {
            AgentEvent.SubAgentFailed s = (AgentEvent.SubAgentFailed) e;
            return "SubAgentFailed|" + s.subAgentId() + "|" + s.name() + "|"
                    + (s.error() != null ? s.error().getMessage() : null);
        }
        if (e instanceof AgentEvent.SubAgentSteered) {
            AgentEvent.SubAgentSteered s = (AgentEvent.SubAgentSteered) e;
            return "SubAgentSteered|" + s.subAgentId() + "|" + s.message();
        }
        return e.getClass().getSimpleName();
    }
}
