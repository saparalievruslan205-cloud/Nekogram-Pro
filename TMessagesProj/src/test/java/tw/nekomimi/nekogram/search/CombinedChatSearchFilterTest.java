package tw.nekomimi.nekogram.search;

import android.app.Application;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.telegram.messenger.MessageObject;
import org.telegram.tgnet.TLRPC;

import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.TimeZone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE, application = Application.class)
public class CombinedChatSearchFilterTest {

    @Test
    public void parseQueryHandlesPlainTextQuotedPhrasesTypographicQuotesAndToggle() {
        CombinedChatSearchFilter.ParsedQuery empty = CombinedChatSearchFilter.parseQuery("   ", false);
        assertEquals("", empty.serverQuery);
        assertFalse(empty.hasExactPhrases());

        CombinedChatSearchFilter.ParsedQuery plain = CombinedChatSearchFilter.parseQuery("hello   world", false);
        assertEquals("hello world", plain.serverQuery);
        assertFalse(plain.hasExactPhrases());

        CombinedChatSearchFilter.ParsedQuery toggled = CombinedChatSearchFilter.parseQuery("  точная   фраза ", true);
        assertEquals("точная фраза", toggled.serverQuery);
        assertEquals(Collections.singletonList("точная фраза"), toggled.exactPhrases);

        CombinedChatSearchFilter.ParsedQuery quoted = CombinedChatSearchFilter.parseQuery(
                "report \"quarterly revenue\" draft «итоговый баланс»",
                false
        );
        assertEquals("report quarterly revenue draft итоговый баланс", quoted.serverQuery);
        assertEquals(Arrays.asList("quarterly revenue", "итоговый баланс"), quoted.exactPhrases);

        // Duplicate phrases differing only by case are deduplicated
        CombinedChatSearchFilter.ParsedQuery dedup = CombinedChatSearchFilter.parseQuery(
                "\"Hello World\" \"hello world\"",
                false
        );
        assertEquals(Collections.singletonList("Hello World"), dedup.exactPhrases);

        // Unclosed quote is handled gracefully without crash
        CombinedChatSearchFilter.ParsedQuery unclosed = CombinedChatSearchFilter.parseQuery("\"open phrase", false);
        assertEquals("\"open phrase", unclosed.serverQuery);
        assertFalse(unclosed.hasExactPhrases());

        assertEquals("quarterly revenue draft", CombinedChatSearchFilter.stripQuotes("\"quarterly revenue\" draft"));
    }

    @Test
    public void mapsMediaTypesToExpectedMessagesFilters() {
        assertTrue(CombinedChatSearchFilter.toMessagesFilter(null) instanceof TLRPC.TL_inputMessagesFilterEmpty);
        assertTrue(CombinedChatSearchFilter.toMessagesFilter(CombinedChatSearchQuery.MediaType.ALL) instanceof TLRPC.TL_inputMessagesFilterEmpty);
        assertNull(CombinedChatSearchFilter.toNullableMessagesFilter(CombinedChatSearchQuery.MediaType.ALL));

        assertTrue(CombinedChatSearchFilter.toMessagesFilter(CombinedChatSearchQuery.MediaType.PHOTO_VIDEO) instanceof TLRPC.TL_inputMessagesFilterPhotoVideo);
        assertTrue(CombinedChatSearchFilter.toMessagesFilter(CombinedChatSearchQuery.MediaType.FILES) instanceof TLRPC.TL_inputMessagesFilterDocument);
        assertTrue(CombinedChatSearchFilter.toMessagesFilter(CombinedChatSearchQuery.MediaType.LINKS) instanceof TLRPC.TL_inputMessagesFilterUrl);
        assertTrue(CombinedChatSearchFilter.toMessagesFilter(CombinedChatSearchQuery.MediaType.VOICE_ROUND) instanceof TLRPC.TL_inputMessagesFilterRoundVoice);
        assertTrue(CombinedChatSearchFilter.toMessagesFilter(CombinedChatSearchQuery.MediaType.MUSIC) instanceof TLRPC.TL_inputMessagesFilterMusic);
        assertTrue(CombinedChatSearchFilter.toMessagesFilter(CombinedChatSearchQuery.MediaType.GIF) instanceof TLRPC.TL_inputMessagesFilterGif);
        assertTrue(CombinedChatSearchFilter.toMessagesFilter(CombinedChatSearchQuery.MediaType.LOCATION) instanceof TLRPC.TL_inputMessagesFilterGeo);
        assertTrue(CombinedChatSearchFilter.toMessagesFilter(CombinedChatSearchQuery.MediaType.MENTIONS) instanceof TLRPC.TL_inputMessagesFilterMyMentions);
    }

    @Test
    public void matchesExactPhrasesInTextAndCaptionCaseInsensitively() {
        MessageObject textMsg = makeTextMessage(1, 1000, 42L, "Привет, это Точная Фраза внутри текста", false);
        CombinedChatSearchQuery quotedQuery = CombinedChatSearchQuery.EMPTY.withRawText("\"точная фраза\"");
        assertTrue(CombinedChatSearchFilter.matches(textMsg, quotedQuery));

        CombinedChatSearchQuery toggledQuery = CombinedChatSearchQuery.EMPTY.withRawText("точная фраза").withExactPhrase(true);
        assertTrue(CombinedChatSearchFilter.matches(textMsg, toggledQuery));

        // Same words separated by another word must NOT match exact phrase
        MessageObject splitWordsMsg = makeTextMessage(2, 1000, 42L, "Точная очень фраза", false);
        assertFalse(CombinedChatSearchFilter.matches(splitWordsMsg, quotedQuery));

        // Matches inside media caption as well
        MessageObject photoWithCaption = makePhotoMessage(3, 1000, 42L, "Release Notes v2.0 final");
        CombinedChatSearchQuery captionQuery = CombinedChatSearchQuery.EMPTY.withRawText("\"notes v2.0\"");
        assertTrue(CombinedChatSearchFilter.matches(photoWithCaption, captionQuery));

        // Multiple quoted phrases require logical AND
        CombinedChatSearchQuery twoPhrases = CombinedChatSearchQuery.EMPTY.withRawText("\"release notes\" \"final\"");
        assertTrue(CombinedChatSearchFilter.matches(photoWithCaption, twoPhrases));
        CombinedChatSearchQuery missingSecond = CombinedChatSearchQuery.EMPTY.withRawText("\"release notes\" \"beta\"");
        assertFalse(CombinedChatSearchFilter.matches(photoWithCaption, missingSecond));
    }

    @Test
    public void matchesDateRangeForwardedSenderAndMediaTypesTogether() {
        MessageObject target = makePhotoMessage(10, 1_700_050_000, 777L, "Quarterly chart \"final\"");
        target.messageOwner.fwd_from = new TLRPC.TL_messageFwdHeader();

        CombinedChatSearchQuery matching = new CombinedChatSearchQuery(
                "quarterly chart",
                true,
                777L,
                "Ivan",
                CombinedChatSearchQuery.MediaType.PHOTO_VIDEO,
                1_700_000_000,
                1_700_100_000,
                true
        );
        assertTrue(CombinedChatSearchFilter.matches(target, matching));
        assertEquals(5, matching.getActiveFilterCount());
        assertTrue(matching.requiresClientFiltering());

        // Inclusive date bounds
        assertTrue(CombinedChatSearchFilter.matches(target, matching.withDateRange(1_700_050_000, 1_700_050_000)));
        assertFalse(CombinedChatSearchFilter.matches(target, matching.withDateRange(1_700_050_001, 1_700_100_000)));
        assertFalse(CombinedChatSearchFilter.matches(target, matching.withDateRange(1_700_000_000, 1_700_049_999)));

        // Wrong sender
        assertFalse(CombinedChatSearchFilter.matches(target, matching.withFromPeer(888L, "Other")));

        // Wrong media type
        assertFalse(CombinedChatSearchFilter.matches(target, matching.withMediaType(CombinedChatSearchQuery.MediaType.FILES)));

        // Non-forwarded fails forwardedOnly
        MessageObject notForwarded = makePhotoMessage(11, 1_700_050_000, 777L, "Quarterly chart");
        assertFalse(CombinedChatSearchFilter.matches(notForwarded, matching));
        assertTrue(CombinedChatSearchFilter.matches(notForwarded, matching.withForwardedOnly(false)));
    }

    @Test
    public void distinguishesPhotoVideoGifRoundVoiceMusicFilesAndLinks() {
        MessageObject photo = makePhotoMessage(1, 1000, 1L, "");
        assertTrue(CombinedChatSearchFilter.matchesMediaType(photo, CombinedChatSearchQuery.MediaType.PHOTO_VIDEO));
        assertFalse(CombinedChatSearchFilter.matchesMediaType(photo, CombinedChatSearchQuery.MediaType.GIF));

        MessageObject gif = makeDocumentMessage(2, MessageObject.TYPE_GIF, "video/mp4", new TLRPC.TL_documentAttributeAnimated());
        assertTrue(CombinedChatSearchFilter.matchesMediaType(gif, CombinedChatSearchQuery.MediaType.GIF));
        assertFalse(CombinedChatSearchFilter.matchesMediaType(gif, CombinedChatSearchQuery.MediaType.PHOTO_VIDEO));
        assertFalse(CombinedChatSearchFilter.matchesMediaType(gif, CombinedChatSearchQuery.MediaType.FILES));

        TLRPC.TL_documentAttributeVideo roundAttr = new TLRPC.TL_documentAttributeVideo();
        roundAttr.round_message = true;
        MessageObject roundVideo = makeDocumentMessage(3, MessageObject.TYPE_ROUND_VIDEO, "video/mp4", roundAttr);
        assertTrue(CombinedChatSearchFilter.matchesMediaType(roundVideo, CombinedChatSearchQuery.MediaType.VOICE_ROUND));
        assertFalse(CombinedChatSearchFilter.matchesMediaType(roundVideo, CombinedChatSearchQuery.MediaType.PHOTO_VIDEO));

        TLRPC.TL_documentAttributeAudio voiceAttr = new TLRPC.TL_documentAttributeAudio();
        voiceAttr.voice = true;
        MessageObject voice = makeDocumentMessage(4, MessageObject.TYPE_VOICE, "audio/ogg", voiceAttr);
        assertTrue(CombinedChatSearchFilter.matchesMediaType(voice, CombinedChatSearchQuery.MediaType.VOICE_ROUND));
        assertFalse(CombinedChatSearchFilter.matchesMediaType(voice, CombinedChatSearchQuery.MediaType.MUSIC));

        TLRPC.TL_documentAttributeAudio musicAttr = new TLRPC.TL_documentAttributeAudio();
        musicAttr.voice = false;
        musicAttr.title = "Track";
        MessageObject music = makeDocumentMessage(5, MessageObject.TYPE_MUSIC, "audio/mpeg", musicAttr);
        assertTrue(CombinedChatSearchFilter.matchesMediaType(music, CombinedChatSearchQuery.MediaType.MUSIC));
        assertFalse(CombinedChatSearchFilter.matchesMediaType(music, CombinedChatSearchQuery.MediaType.FILES));

        TLRPC.TL_documentAttributeFilename fileAttr = new TLRPC.TL_documentAttributeFilename();
        fileAttr.file_name = "archive.zip";
        MessageObject file = makeDocumentMessage(6, MessageObject.TYPE_FILE, "application/zip", fileAttr);
        assertTrue(CombinedChatSearchFilter.matchesMediaType(file, CombinedChatSearchQuery.MediaType.FILES));

        MessageObject link = makeTextMessage(7, 1000, 1L, "Check https://example.org", false);
        assertTrue(CombinedChatSearchFilter.matchesMediaType(link, CombinedChatSearchQuery.MediaType.LINKS));

        TLRPC.TL_message emptyWebpageMsg = new TLRPC.TL_message();
        emptyWebpageMsg.id = 8;
        emptyWebpageMsg.message = "No url here";
        TLRPC.TL_messageMediaWebPage emptyWp = new TLRPC.TL_messageMediaWebPage();
        emptyWp.webpage = new TLRPC.TL_webPageEmpty();
        emptyWebpageMsg.media = emptyWp;
        MessageObject notALink = new MessageObject(0, emptyWebpageMsg, "", "", "", false, false, false, false);
        assertFalse(CombinedChatSearchFilter.matchesMediaType(notALink, CombinedChatSearchQuery.MediaType.LINKS));
    }

    @Test
    public void queryNormalizesInvertedDateRangeAndClearFiltersKeepsUnquotedText() {
        CombinedChatSearchQuery inverted = CombinedChatSearchQuery.EMPTY.withDateRange(2000, 1000);
        assertEquals(1000, inverted.dateFromSec);
        assertEquals(2000, inverted.dateToSec);

        CombinedChatSearchQuery full = new CombinedChatSearchQuery(
                "\"exact text\" extra",
                true,
                123L,
                "Alice",
                CombinedChatSearchQuery.MediaType.LINKS,
                1000,
                2000,
                true
        );
        CombinedChatSearchQuery cleared = full.clearFiltersKeepingText();
        assertEquals("exact text extra", cleared.rawText);
        assertEquals(0, cleared.getActiveFilterCount());
        assertFalse(cleared.requiresClientFiltering());
    }

    @Test
    public void calculatesDatePresetsDeterministicallyInUtc() {
        TimeZone utc = TimeZone.getTimeZone("UTC");
        Calendar cal = Calendar.getInstance(utc);
        cal.set(2026, Calendar.MARCH, 15, 14, 30, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long nowMs = cal.getTimeInMillis();

        int[] today = CombinedChatSearchFilter.presetToday(nowMs, utc);
        assertEquals(86399, today[1] - today[0]);

        int[] last7 = CombinedChatSearchFilter.presetLastDays(7, nowMs, utc);
        Calendar start7 = Calendar.getInstance(utc);
        start7.setTimeInMillis(last7[0] * 1000L);
        assertEquals(2026, start7.get(Calendar.YEAR));
        assertEquals(Calendar.MARCH, start7.get(Calendar.MONTH));
        assertEquals(9, start7.get(Calendar.DAY_OF_MONTH));
        assertEquals(today[1], last7[1]);

        int[] thisYear = CombinedChatSearchFilter.presetThisYear(nowMs, utc);
        Calendar jan1 = Calendar.getInstance(utc);
        jan1.setTimeInMillis(thisYear[0] * 1000L);
        assertEquals(2026, jan1.get(Calendar.YEAR));
        assertEquals(Calendar.JANUARY, jan1.get(Calendar.MONTH));
        assertEquals(1, jan1.get(Calendar.DAY_OF_MONTH));
        assertEquals(today[1], thisYear[1]);
    }

    @Test
    public void paginationGuardStopsAtEndLimitTargetOrOlderThanDateFrom() {
        CombinedChatSearchQuery dateQuery = CombinedChatSearchQuery.EMPTY.withDateRange(5000, 9000);

        // Should continue when under target, under page limit, not ended, and still within date range
        assertTrue(CombinedChatSearchFilter.shouldAutoFetchNextPage(0, 1, 1, 6, false, 6000, dateQuery));
        // Stop when burst page limit reached
        assertFalse(CombinedChatSearchFilter.shouldAutoFetchNextPage(0, 1, 6, 6, false, 6000, dateQuery));
        // Stop when target reached
        assertFalse(CombinedChatSearchFilter.shouldAutoFetchNextPage(12, 12, 1, 6, false, 6000, dateQuery));
        // Stop when end reached
        assertFalse(CombinedChatSearchFilter.shouldAutoFetchNextPage(0, 1, 1, 6, true, 6000, dateQuery));
        // Stop early when raw server messages are already older than dateFromSec
        assertFalse(CombinedChatSearchFilter.shouldAutoFetchNextPage(0, 1, 1, 6, false, 4999, dateQuery));
    }

    @Test
    public void requiresClientFilteringIncludesMediaTypeAndFromPeer() {
        assertFalse(CombinedChatSearchQuery.EMPTY.requiresClientFiltering());
        assertFalse(CombinedChatSearchQuery.EMPTY.withRawText("plain").requiresClientFiltering());

        assertTrue(CombinedChatSearchQuery.EMPTY.withMediaType(CombinedChatSearchQuery.MediaType.PHOTO_VIDEO).requiresClientFiltering());
        assertTrue(CombinedChatSearchQuery.EMPTY.withFromPeer(42L, "Ivan").requiresClientFiltering());
        assertTrue(CombinedChatSearchQuery.EMPTY.withDateRange(1000, 2000).requiresClientFiltering());
        assertTrue(CombinedChatSearchQuery.EMPTY.withForwardedOnly(true).requiresClientFiltering());
    }

    @Test
    public void photoVideoMatchesPhotoVideoAlbumButExcludesGifRoundAndWebPagePreview() {
        MessageObject photo = makePhotoMessage(10, 1000, 1L, "");
        assertTrue(CombinedChatSearchFilter.matchesMediaType(photo, CombinedChatSearchQuery.MediaType.PHOTO_VIDEO));

        // Album photo (with grouped_id) still matches PHOTO_VIDEO
        MessageObject albumPhoto = makePhotoMessage(11, 1000, 1L, "");
        albumPhoto.messageOwner.grouped_id = 987654321L;
        assertTrue(CombinedChatSearchFilter.matchesMediaType(albumPhoto, CombinedChatSearchQuery.MediaType.PHOTO_VIDEO));

        // Regular video matches PHOTO_VIDEO
        TLRPC.TL_documentAttributeVideo videoAttr = new TLRPC.TL_documentAttributeVideo();
        videoAttr.round_message = false;
        videoAttr.duration = 15;
        MessageObject video = makeDocumentMessage(12, MessageObject.TYPE_VIDEO, "video/mp4", videoAttr);
        assertTrue(CombinedChatSearchFilter.matchesMediaType(video, CombinedChatSearchQuery.MediaType.PHOTO_VIDEO));

        // WebPage with preview photo belongs to LINKS, NOT PHOTO_VIDEO
        TLRPC.TL_message wpMsg = new TLRPC.TL_message();
        wpMsg.id = 13;
        wpMsg.date = 1000;
        wpMsg.message = "https://example.com/article";
        TLRPC.TL_messageMediaWebPage wpMedia = new TLRPC.TL_messageMediaWebPage();
        TLRPC.TL_webPage wp = new TLRPC.TL_webPage();
        wp.url = "https://example.com/article";
        wp.photo = new TLRPC.TL_photo();
        wpMedia.webpage = wp;
        wpMsg.media = wpMedia;
        MessageObject webPageWithPhoto = new MessageObject(0, wpMsg, "", "", "", false, false, false, false);
        assertFalse(CombinedChatSearchFilter.matchesMediaType(webPageWithPhoto, CombinedChatSearchQuery.MediaType.PHOTO_VIDEO));
        assertTrue(CombinedChatSearchFilter.matchesMediaType(webPageWithPhoto, CombinedChatSearchQuery.MediaType.LINKS));
    }

    @Test
    public void fallbackOnServerErrorAndIgnoredMaxDateAndPageEndDecisions() {
        CombinedChatSearchQuery mediaDateQuery = CombinedChatSearchQuery.EMPTY
                .withMediaType(CombinedChatSearchQuery.MediaType.PHOTO_VIDEO)
                .withDateRange(1_700_000_000, 1_700_100_000);
        CombinedChatSearchQuery textOnlyQuery = CombinedChatSearchQuery.EMPTY.withRawText("hello");

        // Fallback to empty filter only on first page error when a media filter is active
        assertTrue(CombinedChatSearchFilter.shouldFallbackToEmptyFilterOnError(true, false, mediaDateQuery, 1));
        assertFalse(CombinedChatSearchFilter.shouldFallbackToEmptyFilterOnError(true, true, mediaDateQuery, 1));
        assertFalse(CombinedChatSearchFilter.shouldFallbackToEmptyFilterOnError(true, false, mediaDateQuery, 2));
        assertFalse(CombinedChatSearchFilter.shouldFallbackToEmptyFilterOnError(true, false, textOnlyQuery, 1));
        assertFalse(CombinedChatSearchFilter.shouldFallbackToEmptyFilterOnError(false, false, mediaDateQuery, 1));

        // Server ignored max_date when every message in the page is strictly newer than dateToSec
        assertTrue(CombinedChatSearchFilter.didServerIgnoreMaxDate(1_700_500_000, 1_700_200_000, 50, mediaDateQuery, false));
        // Not triggered once already aligned via getHistory
        assertFalse(CombinedChatSearchFilter.didServerIgnoreMaxDate(1_700_500_000, 1_700_200_000, 50, mediaDateQuery, true));
        // Not triggered if page overlaps dateToSec
        assertFalse(CombinedChatSearchFilter.didServerIgnoreMaxDate(1_700_500_000, 1_700_050_000, 50, mediaDateQuery, false));
        // Not triggered for empty page or query without dateToSec
        assertFalse(CombinedChatSearchFilter.didServerIgnoreMaxDate(1_700_500_000, 1_700_200_000, 0, mediaDateQuery, false));
        assertFalse(CombinedChatSearchFilter.didServerIgnoreMaxDate(1_700_500_000, 1_700_200_000, 50, textOnlyQuery, false));

        // Media & fallback searches get higher auto-page budget
        assertEquals(CombinedChatSearchEngine.MAX_AUTO_PAGES_MEDIA, CombinedChatSearchFilter.maxAutoPagesForQuery(mediaDateQuery, false));
        assertEquals(CombinedChatSearchEngine.MAX_AUTO_PAGES_MEDIA, CombinedChatSearchFilter.maxAutoPagesForQuery(textOnlyQuery, true));
        assertEquals(CombinedChatSearchEngine.MAX_AUTO_PAGES_PER_BURST, CombinedChatSearchFilter.maxAutoPagesForQuery(textOnlyQuery, false));

        // Page end detection without limit + 1
        assertFalse(CombinedChatSearchFilter.isPageEndReached(50, 50, false, 100, 200));
        assertTrue(CombinedChatSearchFilter.isPageEndReached(49, 50, false, 100, 200));
        assertTrue(CombinedChatSearchFilter.isPageEndReached(50, 50, true, 100, 200));
        assertTrue(CombinedChatSearchFilter.isPageEndReached(0, 50, false, 0, 200));
        assertTrue(CombinedChatSearchFilter.isPageEndReached(50, 50, false, 200, 200));
    }

    private static MessageObject makeTextMessage(int id, int dateSec, long fromUserId, String text, boolean forwarded) {
        TLRPC.TL_message msg = new TLRPC.TL_message();
        msg.id = id;
        msg.date = dateSec;
        msg.message = text;
        TLRPC.TL_peerUser peer = new TLRPC.TL_peerUser();
        peer.user_id = fromUserId;
        msg.from_id = peer;
        if (forwarded) {
            msg.fwd_from = new TLRPC.TL_messageFwdHeader();
        }
        return new MessageObject(0, msg, "", "", "", false, false, false, false);
    }

    private static MessageObject makePhotoMessage(int id, int dateSec, long fromUserId, String caption) {
        TLRPC.TL_message msg = new TLRPC.TL_message();
        msg.id = id;
        msg.date = dateSec;
        msg.message = caption;
        TLRPC.TL_peerUser peer = new TLRPC.TL_peerUser();
        peer.user_id = fromUserId;
        msg.from_id = peer;
        TLRPC.TL_messageMediaPhoto media = new TLRPC.TL_messageMediaPhoto();
        media.photo = new TLRPC.TL_photo();
        msg.media = media;
        MessageObject obj = new MessageObject(0, msg, "", "", "", false, false, false, false);
        obj.type = MessageObject.TYPE_PHOTO;
        obj.caption = caption;
        return obj;
    }

    private static MessageObject makeDocumentMessage(int id, int type, String mime, TLRPC.DocumentAttribute attr) {
        TLRPC.TL_message msg = new TLRPC.TL_message();
        msg.id = id;
        msg.date = 1000;
        TLRPC.TL_messageMediaDocument media = new TLRPC.TL_messageMediaDocument();
        media.document = new TLRPC.TL_document();
        media.document.mime_type = mime;
        if (attr != null) {
            media.document.attributes.add(attr);
        }
        msg.media = media;
        MessageObject obj = new MessageObject(0, msg, "", "", "", false, false, false, false);
        obj.type = type;
        return obj;
    }
}
