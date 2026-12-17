package tw.nekomimi.nekogram.nexus.dictation;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class NexusDictationResultValidatorTest {

    @Test
    public void acceptsNormalRuEnCleanupAndSelfCorrection() {
        NexusDictationResultValidator.ValidationResult res1 = NexusDictationResultValidator.validate(
                "ээ ну короче давай встретимся завтра в 18:30 у метро",
                "Давай встретимся завтра в 18:30 у метро.",
                NexusDictationConfig.CleanupLevel.MODERATE,
                true
        );
        assertTrue(res1.valid);
        assertEquals("Давай встретимся завтра в 18:30 у метро.", res1.cleanedText);

        NexusDictationResultValidator.ValidationResult res2 = NexusDictationResultValidator.validate(
                "давай созвонимся в 5, нет, в 6 вечера с @ivan, точнее с @petr",
                "Давай созвонимся в 6 вечера с @petr.",
                NexusDictationConfig.CleanupLevel.MODERATE,
                true
        );
        assertTrue(res2.valid);
    }

    @Test
    public void rejectsEmptyMarkdownFenceAndMetaPreface() {
        assertFalse(NexusDictationResultValidator.validate("hello", "   ", NexusDictationConfig.CleanupLevel.MODERATE, true).valid);

        NexusDictationResultValidator.ValidationResult fence = NexusDictationResultValidator.validate(
                "проверь deploy в prod",
                "```\nПроверь deploy в prod.\n```",
                NexusDictationConfig.CleanupLevel.MODERATE,
                true
        );
        assertFalse(fence.valid);
        assertEquals("markdown_fence", fence.rejectReason);

        NexusDictationResultValidator.ValidationResult prefaceEn = NexusDictationResultValidator.validate(
                "hello there",
                "Here is the cleaned text: Hello there.",
                NexusDictationConfig.CleanupLevel.MODERATE,
                true
        );
        assertFalse(prefaceEn.valid);
        assertEquals("meta_preface", prefaceEn.rejectReason);

        NexusDictationResultValidator.ValidationResult prefaceRu = NexusDictationResultValidator.validate(
                "привет как дела",
                "Вот исправленный текст: Привет, как дела?",
                NexusDictationConfig.CleanupLevel.MODERATE,
                true
        );
        assertFalse(prefaceRu.valid);
        assertEquals("meta_preface", prefaceRu.rejectReason);
    }

    @Test
    public void rejectsAnomalousExpansionAndCompression() {
        NexusDictationResultValidator.ValidationResult expanded = NexusDictationResultValidator.validate(
                "Как дела?",
                "Привет! У меня всё отлично, спасибо что спросил! Я могу помочь тебе с любым вопросом, просто напиши что именно тебя интересует и мы разберёмся вместе.",
                NexusDictationConfig.CleanupLevel.MODERATE,
                true
        );
        assertFalse(expanded.valid);
        assertEquals("anomalous_expansion", expanded.rejectReason);

        NexusDictationResultValidator.ValidationResult compressed = NexusDictationResultValidator.validate(
                "Я сегодня весь день занимался настройкой сервера и проверкой логов после обновления базы данных",
                "Ок.",
                NexusDictationConfig.CleanupLevel.MODERATE,
                false
        );
        assertFalse(compressed.valid);
        assertEquals("anomalous_compression", compressed.rejectReason);
    }

    @Test
    public void enforcesUrlMentionNumberAndNegationPreservation() {
        NexusDictationResultValidator.ValidationResult missingUrl = NexusDictationResultValidator.validate(
                "открой https://example.com/docs/v2 пожалуйста",
                "Открой документацию, пожалуйста.",
                NexusDictationConfig.CleanupLevel.MODERATE,
                true
        );
        assertFalse(missingUrl.valid);
        assertEquals("missing_url", missingUrl.rejectReason);

        NexusDictationResultValidator.ValidationResult missingMention = NexusDictationResultValidator.validate(
                "напиши @alex_dev насчет релиза",
                "Напиши насчёт релиза.",
                NexusDictationConfig.CleanupLevel.MODERATE,
                true
        );
        assertFalse(missingMention.valid);
        assertEquals("missing_mention", missingMention.rejectReason);

        NexusDictationResultValidator.ValidationResult hallucinatedMention = NexusDictationResultValidator.validate(
                "напиши Алексу насчет релиза",
                "Напиши @alex_random насчёт релиза.",
                NexusDictationConfig.CleanupLevel.MODERATE,
                true
        );
        assertFalse(hallucinatedMention.valid);
        assertEquals("hallucinated_mention", hallucinatedMention.rejectReason);

        NexusDictationResultValidator.ValidationResult missingNumber = NexusDictationResultValidator.validate(
                "переведи 1500 рублей за доставку",
                "Переведи деньги за доставку.",
                NexusDictationConfig.CleanupLevel.MODERATE,
                true
        );
        assertFalse(missingNumber.valid);
        assertEquals("missing_number", missingNumber.rejectReason);

        NexusDictationResultValidator.ValidationResult missingNegation = NexusDictationResultValidator.validate(
                "пожалуйста не приходи завтра утром",
                "Пожалуйста, приходи завтра утром.",
                NexusDictationConfig.CleanupLevel.MODERATE,
                true
        );
        assertFalse(missingNegation.valid);
        assertEquals("missing_negation", missingNegation.rejectReason);
    }

    @Test
    public void allowsDecimalSeparatorNormalization() {
        NexusDictationResultValidator.ValidationResult res = NexusDictationResultValidator.validate(
                "версия 3,5 уже вышла",
                "Версия 3.5 уже вышла.",
                NexusDictationConfig.CleanupLevel.LIGHT,
                true
        );
        assertTrue(res.valid);
    }
}
