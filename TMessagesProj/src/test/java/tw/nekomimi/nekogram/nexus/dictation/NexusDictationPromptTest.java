package tw.nekomimi.nekogram.nexus.dictation;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class NexusDictationPromptTest {

    @Test
    public void defaultPromptIncludesCoreRulesAndLevelGuidance() {
        String light = NexusDictationPrompt.buildSystemPrompt(NexusDictationConfig.CleanupLevel.LIGHT, true, null);
        String moderate = NexusDictationPrompt.buildSystemPrompt(NexusDictationConfig.CleanupLevel.MODERATE, true, "");
        String concise = NexusDictationPrompt.buildSystemPrompt(NexusDictationConfig.CleanupLevel.CONCISE, true, "   ");

        assertTrue(light.contains("LIGHT"));
        assertTrue(moderate.contains("MODERATE"));
        assertTrue(concise.contains("CONCISE"));

        assertTrue(moderate.contains("Remove mistaken fragments"));
        assertTrue(moderate.contains("@usernames"));
        assertTrue(moderate.contains("NEVER add explanations"));
        assertTrue(moderate.contains("Markdown"));
    }

    @Test
    public void removeSelfCorrectionsToggleChangesPromptInstruction() {
        String withRemoval = NexusDictationPrompt.buildSystemPrompt(NexusDictationConfig.CleanupLevel.MODERATE, true, null);
        String withoutRemoval = NexusDictationPrompt.buildSystemPrompt(NexusDictationConfig.CleanupLevel.MODERATE, false, null);

        assertTrue(withRemoval.contains("Remove mistaken fragments"));
        assertFalse(withoutRemoval.contains("Remove mistaken fragments"));
        assertTrue(withoutRemoval.contains("without dropping clauses"));
    }

    @Test
    public void customPromptOverridesBuiltInWhenNonBlank() {
        String custom = "Custom cleaner prompt only.";
        assertEquals(custom, NexusDictationPrompt.buildSystemPrompt(NexusDictationConfig.CleanupLevel.CONCISE, true, "  " + custom + "  "));
    }

    @Test
    public void userMessageWrapsTrimmedTranscript() {
        assertEquals("<transcript>\nПривет мир\n</transcript>", NexusDictationPrompt.buildUserMessage("  Привет мир  "));
    }
}
