package tw.nekomimi.nekogram.nexus.dictation;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic safety validator that guards against LLM hallucinations, meta-chatter,
 * anomalous compression/expansion, and silent loss of URLs, {@code @usernames}, numbers, or negations.
 */
public final class NexusDictationResultValidator {

    private static final Pattern URL_PATTERN = Pattern.compile(
            "(?i)\\b(?:https?://\\S+|www\\.\\S+|t\\.me/\\S+)"
    );
    private static final Pattern MENTION_PATTERN = Pattern.compile(
            "(?<![\\p{L}\\p{N}_.])@[A-Za-z0-9_]{3,32}\\b"
    );
    private static final Pattern NUMBER_PATTERN = Pattern.compile(
            "(?<![\\p{L}_])\\d+(?:[.,:/-]\\d+)*"
    );
    private static final Pattern WORD_PATTERN = Pattern.compile(
            "[\\p{L}\\p{N}']+"
    );
    private static final Pattern SELF_CORRECTION_PATTERN = Pattern.compile(
            "(?iu)(?:^|[\\s,.;:!?—–-])(?:нет|ой|точнее|вернее|короче|в\\s+смысле|то\\s+есть|не\\s+так|стоп|подожди|извини|сорри|no|nope|wait|sorry|actually|i\\s+mean|rather|or\\s+rather|correction)(?:$|[\\s,.;:!?—–-])"
    );
    private static final Pattern NEGATION_PATTERN = Pattern.compile(
            "(?iu)(?:^|[\\s,.;:!?—–-])(?:не|нет|ни|никогда|ничего|никому|нигде|никак|нельзя|без|not|no|never|none|nothing|nobody|nowhere|without|cannot|can't|don't|doesn't|didn't|won't|wouldn't|shouldn't|couldn't|isn't|aren't|wasn't|weren't|haven't|hasn't|hadn't)(?:$|[\\s,.;:!?—–-])"
    );
    private static final Pattern META_PREFACE_PATTERN = Pattern.compile(
            "(?iu)^(?:here\\s+is\\s+(?:the\\s+)?(?:cleaned|edited|corrected|revised)|cleaned\\s+(?:text|transcript)|sure,?\\s+here|вот\\s+(?:исправленный|очищенный|отредактированный)\\s+текст|исправленный\\s+текст)\\s*:?"
    );

    public static final class ValidationResult {
        public final boolean valid;
        @Nullable
        public final String cleanedText;
        @Nullable
        public final String rejectReason;

        private ValidationResult(boolean valid, @Nullable String cleanedText, @Nullable String rejectReason) {
            this.valid = valid;
            this.cleanedText = cleanedText;
            this.rejectReason = rejectReason;
        }

        public static ValidationResult accept(@NonNull String cleanedText) {
            return new ValidationResult(true, cleanedText, null);
        }

        public static ValidationResult reject(@NonNull String reason) {
            return new ValidationResult(false, null, reason);
        }
    }

    private NexusDictationResultValidator() {
    }

    @NonNull
    public static ValidationResult validate(
            @Nullable String rawText,
            @Nullable String candidateText,
            @NonNull NexusDictationConfig.CleanupLevel level,
            boolean removeSelfCorrections
    ) {
        if (rawText == null || rawText.trim().isEmpty()) {
            return ValidationResult.reject("empty_raw");
        }
        if (candidateText == null) {
            return ValidationResult.reject("empty_candidate");
        }
        String raw = rawText.trim();
        String candidate = stripTranscriptTags(candidateText.trim());
        if (candidate.isEmpty()) {
            return ValidationResult.reject("empty_candidate");
        }

        // 1. Reject Markdown code fences or LLM meta-prefaces not present in raw text
        if (candidate.contains("```") && !raw.contains("```")) {
            return ValidationResult.reject("markdown_fence");
        }
        if (META_PREFACE_PATTERN.matcher(candidate).find() && !META_PREFACE_PATTERN.matcher(raw).find()) {
            return ValidationResult.reject("meta_preface");
        }

        // 2. Reject runaway expansion (e.g. LLM answered the message instead of cleaning it)
        int maxAllowedLen = Math.max((int) Math.ceil(raw.length() * 2.2) + 40, 120);
        if (candidate.length() > maxAllowedLen) {
            return ValidationResult.reject("anomalous_expansion");
        }

        // 3. Reject anomalous compression (dropped most of the message)
        int rawWords = countWords(raw);
        int candidateWords = countWords(candidate);
        boolean hasSelfCorrection = removeSelfCorrections && SELF_CORRECTION_PATTERN.matcher(raw).find();
        if (rawWords >= 8) {
            double minCharRatio;
            if (hasSelfCorrection) {
                minCharRatio = level == NexusDictationConfig.CleanupLevel.CONCISE ? 0.18 : 0.22;
            } else {
                minCharRatio = level == NexusDictationConfig.CleanupLevel.CONCISE ? 0.28 : 0.35;
            }
            if (candidate.length() < (int) Math.floor(raw.length() * minCharRatio) || candidateWords < 2) {
                return ValidationResult.reject("anomalous_compression");
            }
        }

        // 4. Preserve all URLs
        List<String> rawUrls = extractNormalizedUrls(raw);
        if (!rawUrls.isEmpty()) {
            Set<String> candidateUrls = new HashSet<>(extractNormalizedUrls(candidate));
            for (String url : rawUrls) {
                if (!candidateUrls.contains(url)) {
                    return ValidationResult.reject("missing_url");
                }
            }
        }

        // 5. Preserve @usernames (and prevent hallucinated @usernames)
        List<String> rawMentions = extractLowerMatches(MENTION_PATTERN, raw);
        List<String> candidateMentions = extractLowerMatches(MENTION_PATTERN, candidate);
        if (!rawMentions.isEmpty()) {
            Set<String> candidateMentionSet = new HashSet<>(candidateMentions);
            if (hasSelfCorrection && rawMentions.size() >= 2) {
                // Keep at least the last @username after a self-correction
                String lastMention = rawMentions.get(rawMentions.size() - 1);
                if (!candidateMentionSet.contains(lastMention)) {
                    return ValidationResult.reject("missing_mention");
                }
            } else {
                for (String mention : rawMentions) {
                    if (!candidateMentionSet.contains(mention)) {
                        return ValidationResult.reject("missing_mention");
                    }
                }
            }
        }
        if (!candidateMentions.isEmpty()) {
            Set<String> rawMentionSet = new HashSet<>(rawMentions);
            for (String mention : candidateMentions) {
                if (!rawMentionSet.contains(mention)) {
                    return ValidationResult.reject("hallucinated_mention");
                }
            }
        }

        // 6. Preserve numbers
        List<String> rawNumbers = extractNumbers(raw);
        if (!rawNumbers.isEmpty()) {
            Set<String> candidateNumbers = new HashSet<>(extractNumbers(candidate));
            if (hasSelfCorrection && rawNumbers.size() >= 2) {
                String lastNumber = rawNumbers.get(rawNumbers.size() - 1);
                if (!candidateNumbers.contains(lastNumber)) {
                    return ValidationResult.reject("missing_number");
                }
            } else {
                for (String num : rawNumbers) {
                    if (!candidateNumbers.contains(num)) {
                        return ValidationResult.reject("missing_number");
                    }
                }
            }
        }

        // 7. Preserve negations when not part of a self-correction
        if (!hasSelfCorrection && NEGATION_PATTERN.matcher(raw).find()) {
            if (!NEGATION_PATTERN.matcher(candidate).find()) {
                return ValidationResult.reject("missing_negation");
            }
        }

        return ValidationResult.accept(candidate);
    }

    private static String stripTranscriptTags(String text) {
        String s = text;
        if (s.startsWith("<transcript>") && s.endsWith("</transcript>")) {
            s = s.substring("<transcript>".length(), s.length() - "</transcript>".length()).trim();
        }
        return s;
    }

    private static int countWords(String text) {
        Matcher m = WORD_PATTERN.matcher(text);
        int count = 0;
        while (m.find()) {
            count++;
        }
        return count;
    }

    private static List<String> extractNormalizedUrls(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = URL_PATTERN.matcher(text);
        while (m.find()) {
            String url = m.group();
            while (!url.isEmpty()) {
                char last = url.charAt(url.length() - 1);
                if (last == '.' || last == ',' || last == ';' || last == ':' || last == '!' || last == '?' || last == ')' || last == ']' || last == '"' || last == '\'') {
                    url = url.substring(0, url.length() - 1);
                } else {
                    break;
                }
            }
            if (!url.isEmpty()) {
                out.add(url.toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    private static List<String> extractLowerMatches(Pattern pattern, String text) {
        List<String> out = new ArrayList<>();
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            out.add(m.group().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    private static List<String> extractNumbers(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = NUMBER_PATTERN.matcher(text);
        while (m.find()) {
            // Normalize comma vs dot decimal separators so "3,5" and "3.5" match
            out.add(m.group().replace(',', '.'));
        }
        return out;
    }
}
