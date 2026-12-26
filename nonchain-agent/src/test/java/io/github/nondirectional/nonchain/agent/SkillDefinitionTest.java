package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

class SkillDefinitionTest {
    @Test
    void registrationFreezesOrderAndDescriptionsWithoutLoadingBodies() {
        var reads = new AtomicInteger();
        var brief = Skill.of("brief", "prepare a brief", () -> "private-" + reads.incrementAndGet());
        var fixed = Skill.of("fixed", "instructions", "private-content");
        Skill[] definitions = {fixed, brief};
        var catalog = SkillCatalog.of(definitions);
        definitions[0] = brief;
        var builder = AgentSpec.builder().name("bot").model(ScriptedChatModel.of()).skills(catalog);
        var built = builder.build();
        builder.skills(brief);
        assertEquals(List.of("fixed", "brief"), built.skills().names());
        assertEquals(List.of("brief"), builder.build().skills().names());
        assertThrows(UnsupportedOperationException.class, () -> built.skills().names().clear());
        assertSame(fixed, catalog.get("fixed"));
        assertSame(brief, catalog.get("brief"));
        assertTrue(catalog.contains("brief"));
        assertFalse(catalog.contains(null));
        assertFalse(catalog.contains("unknown"));
        assertThrows(IllegalArgumentException.class, () -> catalog.get("unknown"));
        assertEquals("brief", brief.name());
        assertEquals("prepare a brief", brief.description());
        var asUser = brief.asUserMessage();
        assertTrue(asUser.userMessage());
        assertFalse(brief.userMessage());
        assertEquals(brief.schema(), asUser.schema());
        assertEquals(0, reads.get());
        assertEquals("private-content", fixed.load());
        assertEquals("private-1", asUser.load());
        assertEquals("private-2", brief.load());
        assertFalse((catalog.toString() + fixed + brief + asUser).contains("private-"));
    }

    @Test
    void rejectsDuplicatesAndMissingFieldsAndValidatesLazyContentOnlyOnRead() {
        var fixed = Skill.of("name", "description", "body");
        var duplicate = assertThrows(IllegalStateException.class, () -> SkillCatalog.of(fixed, fixed));
        var repeated = assertThrows(IllegalStateException.class, () ->
                SkillCatalog.of(fixed, Skill.of("name", "next", () -> "x")));
        assertTrue(duplicate.getMessage().contains("'name'"));
        assertTrue(repeated.getMessage().contains("'name'"));
        assertThrows(NullPointerException.class, () -> SkillCatalog.of((Skill) null));
        assertThrows(NullPointerException.class, () -> Skill.of("name", "description", (Supplier<String>) null));
        for (String invalid : new String[] {null, "", " \t "}) {
            assertThrows(IllegalArgumentException.class, () -> Skill.of(invalid, "description", "body"));
            assertThrows(IllegalArgumentException.class, () -> Skill.of("name", invalid, () -> "body"));
            assertThrows(IllegalArgumentException.class, () -> Skill.of("name", "description", invalid));
            var lazy = Skill.of("name", "description", () -> invalid);
            assertThrows(IllegalArgumentException.class, lazy::load);
        }
    }
}
