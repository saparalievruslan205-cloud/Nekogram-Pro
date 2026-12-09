package tw.nekomimi.nekogram.bookmarks;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

import android.util.Base64;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.MessageObject;
import org.telegram.tgnet.TLRPC;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE, application = Application.class)
public class LocalBookmarksManagerTest {

    private static final long DIALOG_A = -1001234567890L;
    private static final long DIALOG_B = 5550001L;

    private Context previousContext;
    private SharedPreferences prefsAccount0;
    private SharedPreferences prefsAccount1;
    private LocalBookmarksManager manager;

    @Before
    public void setUp() {
        previousContext = ApplicationLoader.applicationContext;
        Application app = RuntimeEnvironment.getApplication();
        ApplicationLoader.applicationContext = app;
        prefsAccount0 = app.getSharedPreferences("test_bookmarks_0", Context.MODE_PRIVATE);
        prefsAccount1 = app.getSharedPreferences("test_bookmarks_1", Context.MODE_PRIVATE);
        prefsAccount0.edit().clear().commit();
        prefsAccount1.edit().clear().commit();
        manager = LocalBookmarksManager.createForTesting(0, prefsAccount0);
    }

    @After
    public void tearDown() {
        ApplicationLoader.applicationContext = previousContext;
    }

    @Test
    public void addToggleRemoveAndPersistenceAcrossReload() {
        LocalBookmarkEntry entry = new LocalBookmarkEntry(
                0, DIALOG_A, 0L, 101, 1_700_000_000_000L, 1_700_000_000,
                "Alice", "Important contract details", LocalBookmarkEntry.ContentType.TEXT, "legal"
        );

        assertFalse(manager.isBookmarked(DIALOG_A, 0L, 101));
        assertTrue(manager.toggle(entry));
        assertTrue(manager.isBookmarked(DIALOG_A, 0L, 101));
        assertEquals(1, manager.getCountForChat(DIALOG_A, 0L));

        // Fresh manager backed by same SharedPreferences must load persisted entry.
        LocalBookmarksManager reloaded = LocalBookmarksManager.createForTesting(0, prefsAccount0);
        LocalBookmarkEntry loaded = reloaded.getBookmark(DIALOG_A, 0L, 101);
        assertNotNull(loaded);
        assertEquals(entry, loaded);

        // Toggle again removes it.
        assertFalse(reloaded.toggle(entry));
        assertFalse(reloaded.isBookmarked(DIALOG_A, 0L, 101));
        assertEquals(0, reloaded.getCountForChat(DIALOG_A, 0L));
    }

    @Test
    public void scopesIsolateAccountsDialogsAndForumTopics() {
        LocalBookmarksManager otherAccount = LocalBookmarksManager.createForTesting(1, prefsAccount1);

        LocalBookmarkEntry eDialogATopic0 = makeEntry(0, DIALOG_A, 0L, 10, 1000L, 100, "A0", "msg", LocalBookmarkEntry.ContentType.TEXT, "");
        LocalBookmarkEntry eDialogATopic7 = makeEntry(0, DIALOG_A, 7L, 10, 2000L, 200, "A7", "topic msg", LocalBookmarkEntry.ContentType.MEDIA, "");
        LocalBookmarkEntry eDialogB = makeEntry(0, DIALOG_B, 0L, 10, 3000L, 300, "B", "dm", LocalBookmarkEntry.ContentType.FILE, "");
        LocalBookmarkEntry eOtherAcc = makeEntry(1, DIALOG_A, 0L, 10, 4000L, 400, "Acc1", "other", LocalBookmarkEntry.ContentType.LINK, "");

        manager.addOrUpdate(eDialogATopic0);
        manager.addOrUpdate(eDialogATopic7);
        manager.addOrUpdate(eDialogB);
        otherAccount.addOrUpdate(eOtherAcc);

        assertEquals(1, manager.getCountForChat(DIALOG_A, 0L));
        assertEquals(1, manager.getCountForChat(DIALOG_A, 7L));
        assertEquals(1, manager.getCountForChat(DIALOG_B, 0L));
        assertEquals(1, otherAccount.getCountForChat(DIALOG_A, 0L));
        assertEquals("A0", manager.getBookmark(DIALOG_A, 0L, 10).senderName);
        assertEquals("A7", manager.getBookmark(DIALOG_A, 7L, 10).senderName);
        assertEquals("Acc1", otherAccount.getBookmark(DIALOG_A, 0L, 10).senderName);

        // Forum all-topics aggregation returns both topics of DIALOG_A but excludes DIALOG_B.
        List<LocalBookmarkEntry> allTopics = manager.getBookmarksForDialogAllTopics(
                DIALOG_A, null, null, LocalBookmarksManager.SortOrder.ADDED_DESC
        );
        assertEquals(2, allTopics.size());
        assertEquals(7L, allTopics.get(0).topicId);
        assertEquals(0L, allTopics.get(1).topicId);

        assertEquals(1, manager.clearChatBookmarks(DIALOG_A, 0L));
        assertEquals(0, manager.getCountForChat(DIALOG_A, 0L));
        assertEquals(1, manager.getCountForChat(DIALOG_A, 7L));
        assertEquals(1, otherAccount.getCountForChat(DIALOG_A, 0L));
    }

    @Test
    public void updateNoteModifiesNoteWithoutChangingCreatedAt() {
        LocalBookmarkEntry original = makeEntry(0, DIALOG_A, 0L, 55, 123456L, 500, "Ivan", "Check receipt", LocalBookmarkEntry.ContentType.FILE, "");
        manager.addOrUpdate(original);

        LocalBookmarkEntry updated = manager.updateNote(DIALOG_A, 0L, 55, "  #taxes   2026 ");
        assertNotNull(updated);
        assertEquals("#taxes 2026", updated.note);
        assertEquals(123456L, updated.createdAt);

        LocalBookmarkEntry persisted = LocalBookmarksManager.createForTesting(0, prefsAccount0).getBookmark(DIALOG_A, 0L, 55);
        assertNotNull(persisted);
        assertEquals("#taxes 2026", persisted.note);

        assertNull(manager.updateNote(DIALOG_A, 0L, 999, "missing"));
    }

    @Test
    public void filtersByQueryContentTypeAndSortsCorrectly() {
        manager.addOrUpdate(makeEntry(0, DIALOG_A, 0L, 1, 100L, 3000, "Иван Петров", "Отчёт за квартал", LocalBookmarkEntry.ContentType.FILE, "работа"));
        manager.addOrUpdate(makeEntry(0, DIALOG_A, 0L, 2, 300L, 1000, "Maria", "https://example.com/docs", LocalBookmarkEntry.ContentType.LINK, "API guide"));
        manager.addOrUpdate(makeEntry(0, DIALOG_A, 0L, 3, 200L, 2000, "Bob", "Vacation sunset", LocalBookmarkEntry.ContentType.MEDIA, "отпуск"));

        // Default ADDED_DESC: 2 (300), 3 (200), 1 (100)
        List<LocalBookmarkEntry> addedDesc = manager.getBookmarksForChat(DIALOG_A, 0L);
        assertEquals(3, addedDesc.size());
        assertEquals(2, addedDesc.get(0).messageId);
        assertEquals(3, addedDesc.get(1).messageId);
        assertEquals(1, addedDesc.get(2).messageId);

        // ADDED_ASC: 1, 3, 2
        List<LocalBookmarkEntry> addedAsc = manager.getBookmarksForChat(DIALOG_A, 0L, null, null, LocalBookmarksManager.SortOrder.ADDED_ASC);
        assertEquals(1, addedAsc.get(0).messageId);
        assertEquals(3, addedAsc.get(1).messageId);
        assertEquals(2, addedAsc.get(2).messageId);

        // MESSAGE_DATE_DESC: 1 (3000), 3 (2000), 2 (1000)
        List<LocalBookmarkEntry> msgDesc = manager.getBookmarksForChat(DIALOG_A, 0L, null, null, LocalBookmarksManager.SortOrder.MESSAGE_DATE_DESC);
        assertEquals(1, msgDesc.get(0).messageId);
        assertEquals(3, msgDesc.get(1).messageId);
        assertEquals(2, msgDesc.get(2).messageId);

        // MESSAGE_DATE_ASC: 2, 3, 1
        List<LocalBookmarkEntry> msgAsc = manager.getBookmarksForChat(DIALOG_A, 0L, null, null, LocalBookmarksManager.SortOrder.MESSAGE_DATE_ASC);
        assertEquals(2, msgAsc.get(0).messageId);
        assertEquals(3, msgAsc.get(1).messageId);
        assertEquals(1, msgAsc.get(2).messageId);

        // Case-insensitive search across previewText, senderName, and note (including Cyrillic)
        assertEquals(1, manager.getBookmarksForChat(DIALOG_A, 0L, "КВАРТАЛ", null, null).size());
        assertEquals(1, manager.getBookmarksForChat(DIALOG_A, 0L, "иван", null, null).size());
        assertEquals(1, manager.getBookmarksForChat(DIALOG_A, 0L, "api GUIDE", null, null).size());
        assertEquals(1, manager.getBookmarksForChat(DIALOG_A, 0L, "ОТПУСК", LocalBookmarkEntry.ContentType.MEDIA, null).size());
        assertEquals(0, manager.getBookmarksForChat(DIALOG_A, 0L, "ОТПУСК", LocalBookmarkEntry.ContentType.TEXT, null).size());

        Map<LocalBookmarkEntry.ContentType, Integer> counts = manager.getTypeCountsForChat(DIALOG_A, 0L);
        assertEquals(Integer.valueOf(1), counts.get(LocalBookmarkEntry.ContentType.FILE));
        assertEquals(Integer.valueOf(1), counts.get(LocalBookmarkEntry.ContentType.LINK));
        assertEquals(Integer.valueOf(1), counts.get(LocalBookmarkEntry.ContentType.MEDIA));
        assertEquals(Integer.valueOf(0), counts.get(LocalBookmarkEntry.ContentType.VOICE_AUDIO));
    }

    @Test
    public void corruptedJsonIsIgnoredSafely() {
        prefsAccount0.edit().putString(LocalBookmarksManager.scopeKey(DIALOG_A, 0L), "{not-valid-json").commit();
        LocalBookmarksManager fresh = LocalBookmarksManager.createForTesting(0, prefsAccount0);
        assertEquals(0, fresh.getCountForChat(DIALOG_A, 0L));
        assertTrue(fresh.getBookmarksForChat(DIALOG_A, 0L).isEmpty());
    }

    @Test
    public void nullPreferencesWorksInMemoryWithoutCrash() {
        LocalBookmarksManager memOnly = LocalBookmarksManager.createForTesting(0, null);
        LocalBookmarkEntry entry = makeEntry(0, DIALOG_A, 0L, 7, 100L, 100, "User", "Text", LocalBookmarkEntry.ContentType.TEXT, "");
        memOnly.addOrUpdate(entry);
        assertTrue(memOnly.isBookmarked(DIALOG_A, 0L, 7));
        assertTrue(memOnly.remove(DIALOG_A, 0L, 7));
        assertFalse(memOnly.isBookmarked(DIALOG_A, 0L, 7));
    }

    @Test
    public void enforcesPerChatLimitByEvictingOldest() {
        for (int i = 1; i <= LocalBookmarksManager.MAX_BOOKMARKS_PER_CHAT + 5; i++) {
            manager.addOrUpdate(makeEntry(0, DIALOG_A, 0L, i, i * 10L, i, "U", "M" + i, LocalBookmarkEntry.ContentType.TEXT, ""));
        }
        assertEquals(LocalBookmarksManager.MAX_BOOKMARKS_PER_CHAT, manager.getCountForChat(DIALOG_A, 0L));
        assertFalse(manager.isBookmarked(DIALOG_A, 0L, 1));
        assertFalse(manager.isBookmarked(DIALOG_A, 0L, 5));
        assertTrue(manager.isBookmarked(DIALOG_A, 0L, 6));
        assertTrue(manager.isBookmarked(DIALOG_A, 0L, LocalBookmarksManager.MAX_BOOKMARKS_PER_CHAT + 5));
    }

    @Test
    public void classifiesMessageContentTypesAndTruncatesPreview() {
        TLRPC.TL_message textMsg = new TLRPC.TL_message();
        textMsg.id = 1;
        textMsg.message = "Hello   world\n\nline two";
        MessageObject textObj = new MessageObject(0, textMsg, "", "", "", false, false, false, false);
        assertEquals(LocalBookmarkEntry.ContentType.TEXT, LocalBookmarkEntry.classifyContentType(textObj));
        assertEquals("Hello world line two", LocalBookmarkEntry.extractPreviewText(textObj, "Message"));

        TLRPC.TL_message linkMsg = new TLRPC.TL_message();
        linkMsg.id = 2;
        linkMsg.message = "See https://nekogram.app for info";
        linkMsg.entities.add(new TLRPC.TL_messageEntityUrl());
        MessageObject linkObj = new MessageObject(0, linkMsg, "", "", "", false, false, false, false);
        assertEquals(LocalBookmarkEntry.ContentType.LINK, LocalBookmarkEntry.classifyContentType(linkObj));

        TLRPC.TL_message voiceMsg = new TLRPC.TL_message();
        voiceMsg.id = 3;
        TLRPC.TL_messageMediaDocument voiceMedia = new TLRPC.TL_messageMediaDocument();
        voiceMedia.document = new TLRPC.TL_document();
        TLRPC.TL_documentAttributeAudio voiceAttr = new TLRPC.TL_documentAttributeAudio();
        voiceAttr.voice = true;
        voiceMedia.document.attributes.add(voiceAttr);
        voiceMsg.media = voiceMedia;
        MessageObject voiceObj = new MessageObject(0, voiceMsg, "", "", "", false, false, false, false);
        assertEquals(LocalBookmarkEntry.ContentType.VOICE_AUDIO, LocalBookmarkEntry.classifyContentType(voiceObj));

        TLRPC.TL_message docMsg = new TLRPC.TL_message();
        docMsg.id = 4;
        TLRPC.TL_messageMediaDocument docMedia = new TLRPC.TL_messageMediaDocument();
        docMedia.document = new TLRPC.TL_document();
        TLRPC.TL_documentAttributeFilename fileAttr = new TLRPC.TL_documentAttributeFilename();
        fileAttr.file_name = "invoice_2026.pdf";
        docMedia.document.attributes.add(fileAttr);
        docMsg.media = docMedia;
        MessageObject docObj = new MessageObject(0, docMsg, "", "", "", false, false, false, false);
        assertEquals(LocalBookmarkEntry.ContentType.FILE, LocalBookmarkEntry.classifyContentType(docObj));
        assertEquals("invoice_2026.pdf", LocalBookmarkEntry.extractPreviewText(docObj, "File"));

        String truncated = LocalBookmarkEntry.normalizeAndTruncate("abcdefghij", 6);
        assertEquals("abcde…", truncated);
    }

    @Test
    public void jsonRoundTripSupportsLegacyV1AndRichV2FieldsAndEnforcesThumbLimit() throws Exception {
        // Legacy v1 JSON without any optional media fields
        JSONObject legacy = new JSONObject();
        legacy.put("account", 0);
        legacy.put("dialogId", DIALOG_A);
        legacy.put("topicId", 0L);
        legacy.put("messageId", 77);
        legacy.put("createdAt", 1_700_000_000_000L);
        legacy.put("messageDate", 1_700_000_000);
        legacy.put("senderName", "Alice");
        legacy.put("previewText", "Legacy text");
        legacy.put("contentType", "TEXT");

        LocalBookmarkEntry fromLegacy = LocalBookmarkEntry.fromJson(legacy, 0);
        assertNotNull(fromLegacy);
        assertEquals(77, fromLegacy.messageId);
        assertEquals("", fromLegacy.mediaKind);
        assertEquals(0, fromLegacy.mediaW);
        assertEquals(0, fromLegacy.durationSec);
        assertEquals("", fromLegacy.strippedThumb);
        assertFalse(fromLegacy.hasSpoiler);

        // Rich v2 entry with all optional fields
        byte[] smallThumb = new byte[]{1, 2, 3, 4, 5, 6, 7, 8};
        String smallB64 = Base64.encodeToString(smallThumb, Base64.NO_WRAP);
        LocalBookmarkEntry v2 = new LocalBookmarkEntry(
                0, DIALOG_A, 0L, 88, 1_700_000_100_000L, 1_700_000_100,
                "Bob", "Trip video", LocalBookmarkEntry.ContentType.MEDIA, "vacation",
                LocalBookmarkEntry.KIND_VIDEO, 1920, 1080, 83,
                "clip.mp4", 15_000_000L, "mp4", true, false, 99999L, 4, smallB64
        );
        JSONObject v2Json = v2.toJson();
        LocalBookmarkEntry v2Parsed = LocalBookmarkEntry.fromJson(v2Json, 0);
        assertNotNull(v2Parsed);
        assertEquals(v2, v2Parsed);
        assertEquals(LocalBookmarkEntry.KIND_VIDEO, v2Parsed.mediaKind);
        assertEquals(1920, v2Parsed.mediaW);
        assertEquals(1080, v2Parsed.mediaH);
        assertEquals(83, v2Parsed.durationSec);
        assertEquals("clip.mp4", v2Parsed.fileName);
        assertEquals(15_000_000L, v2Parsed.fileSize);
        assertEquals("mp4", v2Parsed.mimeExt);
        assertTrue(v2Parsed.hasSpoiler);
        assertEquals(99999L, v2Parsed.groupedId);
        assertEquals(4, v2Parsed.albumCount);
        assertEquals(smallB64, v2Parsed.strippedThumb);

        // Oversized strippedThumb (> 2048 bytes) must be discarded
        byte[] tooBig = new byte[LocalBookmarkEntry.MAX_STRIPPED_THUMB_BYTES + 100];
        String bigB64 = Base64.encodeToString(tooBig, Base64.NO_WRAP);
        LocalBookmarkEntry oversized = new LocalBookmarkEntry(
                0, DIALOG_A, 0L, 89, 100L, 100,
                "Bob", "Photo", LocalBookmarkEntry.ContentType.MEDIA, "",
                LocalBookmarkEntry.KIND_PHOTO, 800, 600, 0,
                "", 0L, "", false, false, 0L, 0, bigB64
        );
        assertEquals("", oversized.strippedThumb);
    }

    @Test
    public void secretChatBookmarksRedactPreviewSenderFileNameAndThumb() {
        long secretDialogId = DialogObject.makeEncryptedDialogId(42);
        byte[] thumb = new byte[]{10, 20, 30, 40};
        String thumbB64 = Base64.encodeToString(thumb, Base64.NO_WRAP);

        LocalBookmarkEntry raw = new LocalBookmarkEntry(
                0, secretDialogId, 0L, 501, 1_700_000_000_000L, 1_700_000_000,
                "SecretContact", "Top secret text", LocalBookmarkEntry.ContentType.MEDIA, "my note",
                LocalBookmarkEntry.KIND_PHOTO, 800, 600, 0,
                "secret.jpg", 12345L, "jpg", false, false, 0L, 0, thumbB64
        );

        LocalBookmarkEntry stored = manager.addOrUpdate(raw);
        assertEquals("", stored.previewText);
        assertEquals("", stored.senderName);
        assertEquals("", stored.fileName);
        assertEquals("", stored.strippedThumb);
        assertEquals(LocalBookmarkEntry.ContentType.MEDIA, stored.contentType);
        assertEquals(501, stored.messageId);

        // Verify persisted copy in SharedPreferences is also redacted
        LocalBookmarksManager reloaded = LocalBookmarksManager.createForTesting(0, prefsAccount0);
        LocalBookmarkEntry loaded = reloaded.getBookmark(secretDialogId, 0L, 501);
        assertNotNull(loaded);
        assertEquals("", loaded.previewText);
        assertEquals("", loaded.senderName);
        assertEquals("", loaded.strippedThumb);
    }

    private static LocalBookmarkEntry makeEntry(
            int account, long dialogId, long topicId, int messageId,
            long createdAt, int messageDate, String sender, String preview,
            LocalBookmarkEntry.ContentType type, String note
    ) {
        return new LocalBookmarkEntry(account, dialogId, topicId, messageId, createdAt, messageDate, sender, preview, type, note);
    }
}
