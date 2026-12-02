package tw.nekomimi.nekogram.helpers;

import org.junit.Test;

import java.util.Locale;

import static org.junit.Assert.assertEquals;

public class UserHelperNotFoundTest {

    @Test
    public void returnsRussianMessagesForRussianLocale() {
        Locale ru = Locale.forLanguageTag("ru-RU");
        assertEquals("Пользователь не найден в кэше", UserHelper.getNotFoundMessage(false, ru));
        assertEquals("Чат не найден в кэше", UserHelper.getNotFoundMessage(true, ru));
    }

    @Test
    public void returnsEnglishMessagesForOtherOrNullLocale() {
        assertEquals("User not found in cache", UserHelper.getNotFoundMessage(false, Locale.US));
        assertEquals("Chat not found in cache", UserHelper.getNotFoundMessage(true, Locale.US));
        assertEquals("User not found in cache", UserHelper.getNotFoundMessage(false, null));
        assertEquals("Chat not found in cache", UserHelper.getNotFoundMessage(true, null));
    }
}
