package io.github.nondirectional.nonchain.openai;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ToolCall;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MessageNormalizationTest {
    private static final Message SYSTEM = Message.system("role");
    private static final Message USER = Message.user("hi");
    private static final Message INSTRUCTION = Message.system("skill");
    private static final Message CONVERTED = Message.user("[Framework System Instruction]\nskill");

    @Test
    void supportedRolesAndOrderingArePreserved() {
        var messages = new ArrayList<>(List.of(SYSTEM, USER, INSTRUCTION, Message.assistant("answer")));
        var prepared = MessageNormalizer.normalize(messages, true);
        assertEquals(messages, prepared);
        messages.clear();
        assertEquals(4, prepared.size());
        assertThrows(UnsupportedOperationException.class, prepared::clear);
        assertTrue(MessageNormalizer.normalize(List.of(), true).isEmpty());
        assertTrue(MessageNormalizer.normalize(List.of(), false).isEmpty());
    }

    @Test
    void keepsOnlyTheLeadingSystemAndIsIdempotent() {
        var messages = List.of(SYSTEM, USER, INSTRUCTION);
        var once = MessageNormalizer.normalize(messages, false);
        assertEquals(List.of(SYSTEM, USER, CONVERTED), once);
        assertEquals(once, MessageNormalizer.normalize(once, false));
        assertEquals(Message.Role.SYSTEM, messages.getLast().role());
        assertEquals(List.of(USER, Message.user("[Framework System Instruction]\nrole"), CONVERTED),
                MessageNormalizer.normalize(List.of(USER, SYSTEM, INSTRUCTION), false));
    }

    @Test
    void defersInstructionsUntilAllParallelResultsHaveBeenPaired() {
        var assistant = Message.assistant("", List.of(new ToolCall("a", "first", "{}"),
                new ToolCall("b", "second", "{}")));
        var first = Message.toolResult("a", "one");
        var second = Message.toolResult("b", "two");
        var messages = List.of(SYSTEM, assistant, INSTRUCTION, first, Message.system("next"), second);
        assertEquals(List.of(SYSTEM, assistant, first, second, CONVERTED,
                Message.user("[Framework System Instruction]\nnext")), MessageNormalizer.normalize(messages, false));
        assertEquals(List.of(SYSTEM, assistant, first, second, INSTRUCTION, Message.system("next")),
                MessageNormalizer.normalize(messages, true));
    }

    @Test
    void validatesDialectSpecificOptionsBeforeAnyRequest() {
        assertThrows(IllegalArgumentException.class,
                () -> new ChatRequestEncoder("m", OpenAIDialect.OPENAI, false, 5, null));
        assertThrows(IllegalArgumentException.class,
                () -> new ChatRequestEncoder("m", OpenAIDialect.VLLM, true, -1, null));
        assertThrows(IllegalArgumentException.class,
                () -> new ChatRequestEncoder("m", OpenAIDialect.OPENAI, false, null, 3));
        assertThrows(IllegalArgumentException.class,
                () -> new ChatRequestEncoder("m", OpenAIDialect.DASHSCOPE, false, null, 0));
    }
}
