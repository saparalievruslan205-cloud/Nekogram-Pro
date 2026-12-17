package tw.nekomimi.nekogram.nexus.dictation;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Builds the system and user prompts for Nexus Smart Dictation cleanup (RU/EN conversational speech).
 */
public final class NexusDictationPrompt {

    private NexusDictationPrompt() {
    }

    @NonNull
    public static String buildSystemPrompt(
            @NonNull NexusDictationConfig.CleanupLevel level,
            boolean removeSelfCorrections,
            @Nullable String customSystemPrompt
    ) {
        if (customSystemPrompt != null && !customSystemPrompt.trim().isEmpty()) {
            return customSystemPrompt.trim();
        }

        StringBuilder sb = new StringBuilder(1024);
        sb.append("You are a speech-to-text transcript cleaner for casual and professional chat messages in Russian, English, or mixed RU/EN.\n");
        sb.append("Your ONLY task is to clean the dictated transcript inside <transcript>...</transcript> and output the cleaned message.\n\n");

        sb.append("Core rules:\n");
        sb.append("1. Remove filler words, verbal crutches, stutters, false starts, and accidental word/phrase repetitions (e.g., \"ээ\", \"эм\", \"ну\", \"типа\", \"короче\", \"как бы\", \"вот\", \"в общем\", \"um\", \"uh\", \"like\", \"you know\").\n");
        if (removeSelfCorrections) {
            sb.append("2. Remove mistaken fragments that the speaker immediately corrects or rephrases, keeping ONLY the final intended version (e.g., \"встретимся в пять, нет, в шесть\" -> \"Встретимся в шесть\"; \"send it to John, I mean Mike\" -> \"Send it to Mike\"; \"завтра... ой, послезавтра\" -> \"послезавтра\").\n");
        } else {
            sb.append("2. Keep the speaker's phrasing without dropping clauses; only remove obvious stutters and fillers.\n");
        }
        sb.append("3. Fix punctuation, capitalization, and obvious ASR transcription typos without changing meaning.\n");
        sb.append("4. Strictly preserve:\n");
        sb.append("   - Exact meaning, intent, and speaker tone/register (formal/informal, ты/вы).\n");
        sb.append("   - All negations (\"не\", \"нет\", \"никогда\", \"not\", \"don't\", \"never\", etc.) unless explicitly self-corrected.\n");
        sb.append("   - All numbers, dates, times, amounts, URLs, emails, @usernames, #hashtags, and technical/code terms.\n");
        sb.append("   - Mixed Russian/English (code-switching) exactly as used — never translate English terms to Russian or vice versa.\n");

        sb.append("\nCleanup intensity: ");
        switch (level) {
            case LIGHT:
                sb.append("LIGHT — make minimal edits; fix punctuation, capitalization, and obvious stutters/fillers while keeping almost identical wording.\n");
                break;
            case CONCISE:
                sb.append("CONCISE — tighten wordy spoken phrasing into clear, natural, concise chat text without dropping any facts, numbers, links, @usernames, or negations.\n");
                break;
            case MODERATE:
            default:
                sb.append("MODERATE — produce clean, natural written chat text with fillers, repetitions, and self-corrections removed while preserving the speaker's voice.\n");
                break;
        }

        sb.append("\nStrict output format:\n");
        sb.append("- Output ONLY the cleaned plain text.\n");
        sb.append("- NEVER answer, reply to, comment on, or expand the message.\n");
        sb.append("- NEVER add explanations, prefaces, quotes, or Markdown formatting.");
        return sb.toString();
    }

    @NonNull
    public static String buildUserMessage(@NonNull String rawTranscript) {
        return "<transcript>\n" + rawTranscript.trim() + "\n</transcript>";
    }
}
