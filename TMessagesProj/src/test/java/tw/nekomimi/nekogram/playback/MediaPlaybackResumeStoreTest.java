package tw.nekomimi.nekogram.playback;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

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

import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, manifest = Config.NONE, application = Application.class)
public class MediaPlaybackResumeStoreTest {

    private static final long TEN_MINUTES_MS = 10 * 60 * 1000L;
    private static final long THREE_MINUTES_MS = MediaPlaybackResumeStore.MIN_DURATION_MS;

    private SharedPreferences prefs;
    private FakeClock clock;
    private AtomicInteger writeCount;
    private Executor countingSyncExecutor;

    @Before
    public void setUp() {
        Application app = RuntimeEnvironment.getApplication();
        prefs = app.getSharedPreferences(MediaPlaybackResumeStore.PREFS_NAME + "_test", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        clock = new FakeClock(10_000L, 1_700_000_000_000L);
        writeCount = new AtomicInteger(0);
        countingSyncExecutor = command -> {
            writeCount.incrementAndGet();
            command.run();
        };
    }

    @Test
    public void buildKeyPrefersDocumentIdAndFallsBackToMessage() {
        assertEquals("doc:0:987654321", MediaPlaybackResumeStore.buildKey(0, 987654321L, -100123L, 42));
        assertEquals("doc:2:987654321", MediaPlaybackResumeStore.buildKey(2, 987654321L, -100999L, 77));
        assertEquals("msg:1:-100123:42", MediaPlaybackResumeStore.buildKey(1, 0L, -100123L, 42));
        assertNull(MediaPlaybackResumeStore.buildKey(0, 0L, 0L, 0));
        assertNull(MediaPlaybackResumeStore.buildKey(null));
    }

    @Test
    public void thresholdConstantsAndEligibilityRulesMatchSpec() {
        assertEquals(180_000L, MediaPlaybackResumeStore.MIN_DURATION_MS);
        assertEquals(10_000L, MediaPlaybackResumeStore.MIN_SAVE_POSITION_MS);
        assertEquals(0.03f, MediaPlaybackResumeStore.MIN_SAVE_POSITION_RATIO, 0.0001f);
        assertEquals(0.95f, MediaPlaybackResumeStore.COMPLETION_THRESHOLD_RATIO, 0.0001f);
        assertEquals(15_000L, MediaPlaybackResumeStore.COMPLETION_REMAINING_MS);
        assertEquals(2_000L, MediaPlaybackResumeStore.RESUME_BACKOFF_MS);
        assertEquals(5_000L, MediaPlaybackResumeStore.DISK_FLUSH_INTERVAL_MS);
        assertEquals(500, MediaPlaybackResumeStore.MAX_ENTRIES);
        assertEquals(90L * 24L * 60L * 60L * 1000L, MediaPlaybackResumeStore.MAX_ENTRY_AGE_MS);

        assertFalse(MediaPlaybackResumeStore.isEligibleDuration(THREE_MINUTES_MS - 1));
        assertTrue(MediaPlaybackResumeStore.isEligibleDuration(THREE_MINUTES_MS));

        // Dynamic min save threshold: max(10s, 3% of duration)
        // 3 min (180s): 3% = 5.4s -> floor 10s
        assertEquals(10_000L, MediaPlaybackResumeStore.minSavePositionMs(THREE_MINUTES_MS));
        assertFalse(MediaPlaybackResumeStore.shouldSavePosition(9_999L, THREE_MINUTES_MS));
        assertTrue(MediaPlaybackResumeStore.shouldSavePosition(10_000L, THREE_MINUTES_MS));

        // 3 min 05 s (185s): saveable window [10s..170s]
        long threeMinFiveSecMs = 185_000L;
        assertEquals(10_000L, MediaPlaybackResumeStore.minSavePositionMs(threeMinFiveSecMs));
        assertFalse(MediaPlaybackResumeStore.shouldSavePosition(9_999L, threeMinFiveSecMs));
        assertTrue(MediaPlaybackResumeStore.shouldSavePosition(10_000L, threeMinFiveSecMs));
        assertTrue(MediaPlaybackResumeStore.shouldSavePosition(170_000L, threeMinFiveSecMs));
        assertFalse(MediaPlaybackResumeStore.shouldSavePosition(170_001L, threeMinFiveSecMs));

        // 10 min (600s): 3% = 18s
        assertEquals(18_000L, MediaPlaybackResumeStore.minSavePositionMs(TEN_MINUTES_MS));
        assertFalse(MediaPlaybackResumeStore.shouldSavePosition(17_999L, TEN_MINUTES_MS));
        assertTrue(MediaPlaybackResumeStore.shouldSavePosition(18_000L, TEN_MINUTES_MS));
        assertFalse(MediaPlaybackResumeStore.shouldSavePosition(18_000L, THREE_MINUTES_MS - 1000L));

        // 95% of 10 min (600s) is 570s (30s remaining -> still completed via ratio)
        assertTrue(MediaPlaybackResumeStore.isCompleted(570_000L, TEN_MINUTES_MS));
        assertFalse(MediaPlaybackResumeStore.isCompleted(569_000L, TEN_MINUTES_MS));

        // For 3 min (180s), 95% is 171s (9s remaining), but <15s remaining triggers at 165_001ms
        assertFalse(MediaPlaybackResumeStore.isCompleted(165_000L, THREE_MINUTES_MS));
        assertTrue(MediaPlaybackResumeStore.isCompleted(165_001L, THREE_MINUTES_MS));
    }

    @Test
    public void seekToEndAndBackReSavesPosition() {
        MediaPlaybackResumeStore store = new MediaPlaybackResumeStore(prefs, 500, clock, countingSyncExecutor);
        String key = "doc:0:888";

        store.savePositionImmediate(key, 120_000L, TEN_MINUTES_MS);
        assertEquals(118_000L, store.getResumePositionMs(key, TEN_MINUTES_MS));

        // Seek to end (>= 95%) removes saved position
        store.recordProgress(key, 580_000L, TEN_MINUTES_MS);
        assertEquals(-1L, store.getResumePositionMs(key, TEN_MINUTES_MS));

        // Seek back to middle saves position again
        store.savePositionImmediate(key, 240_000L, TEN_MINUTES_MS);
        assertEquals(238_000L, store.getResumePositionMs(key, TEN_MINUTES_MS));
    }

    @Test
    public void privacyEligibilityExcludesSecretTtlPaidPreviewAndNoForwards() {
        // Regular video message -> eligible
        MessageObject regular = makeMessageObject(0, 123456L, 10, 999L, false, 0, 0, false);
        assertTrue(MediaPlaybackResumeStore.isEligible(regular));
        assertEquals("doc:0:999", MediaPlaybackResumeStore.buildKey(regular));

        // Secret chat (encrypted dialogId) -> excluded
        long encryptedDialogId = DialogObject.makeEncryptedDialogId(42);
        MessageObject secretDialog = makeMessageObject(0, encryptedDialogId, 11, 1000L, false, 0, 0, false);
        assertFalse(MediaPlaybackResumeStore.isEligible(secretDialog));
        assertNull(MediaPlaybackResumeStore.buildKey(secretDialog));

        // TL_message_secret -> excluded
        MessageObject secretMsg = makeMessageObject(0, 123456L, 12, 1001L, true, 0, 0, false);
        assertFalse(MediaPlaybackResumeStore.isEligible(secretMsg));
        assertNull(MediaPlaybackResumeStore.buildKey(secretMsg));

        // Message-level TTL -> excluded
        MessageObject msgTtl = makeMessageObject(0, 123456L, 13, 1002L, false, 30, 0, false);
        assertFalse(MediaPlaybackResumeStore.isEligible(msgTtl));
        assertNull(MediaPlaybackResumeStore.buildKey(msgTtl));

        // Media-level TTL & view-once (Integer.MAX_VALUE) -> excluded
        MessageObject mediaTtl = makeMessageObject(0, 123456L, 14, 1003L, false, 0, 10, false);
        assertFalse(MediaPlaybackResumeStore.isEligible(mediaTtl));
        MessageObject viewOnce = makeMessageObject(0, 123456L, 15, 1004L, false, 0, Integer.MAX_VALUE, false);
        assertFalse(MediaPlaybackResumeStore.isEligible(viewOnce));

        // Protected / noforwards -> excluded
        MessageObject noForwards = makeMessageObject(0, -10012345L, 16, 1005L, false, 0, 0, true);
        assertFalse(MediaPlaybackResumeStore.isEligible(noForwards));
        assertNull(MediaPlaybackResumeStore.buildKey(noForwards));

        // Paid media without access (preview) -> excluded
        MessageObject paidPreview = makePaidMediaMessageObject(0, -10012345L, 17, false);
        assertFalse(MediaPlaybackResumeStore.isEligible(paidPreview));
        assertNull(MediaPlaybackResumeStore.buildKey(paidPreview));

        // Paid media purchased (unlocked) -> eligible
        MessageObject paidUnlocked = makePaidMediaMessageObject(0, -10012345L, 18, true);
        assertTrue(MediaPlaybackResumeStore.isEligible(paidUnlocked));
    }

    @Test
    public void clearAccountRemovesOnlyTargetAccountEntriesAndPersists() {
        MediaPlaybackResumeStore store = new MediaPlaybackResumeStore(prefs, 500, clock, countingSyncExecutor);
        store.savePositionImmediate("doc:0:101", 60_000L, TEN_MINUTES_MS);
        store.savePositionImmediate("msg:0:123:4", 70_000L, TEN_MINUTES_MS);
        store.savePositionImmediate("doc:1:202", 80_000L, TEN_MINUTES_MS);
        store.savePositionImmediate("msg:1:456:7", 90_000L, TEN_MINUTES_MS);
        assertEquals(4, store.size());

        store.clearAccount(0);
        assertEquals(2, store.size());
        assertEquals(-1L, store.getResumePositionMs("doc:0:101", TEN_MINUTES_MS));
        assertEquals(-1L, store.getResumePositionMs("msg:0:123:4", TEN_MINUTES_MS));
        assertEquals(78_000L, store.getResumePositionMs("doc:1:202", TEN_MINUTES_MS));
        assertEquals(88_000L, store.getResumePositionMs("msg:1:456:7", TEN_MINUTES_MS));

        MediaPlaybackResumeStore reloaded = new MediaPlaybackResumeStore(prefs, 500, clock, countingSyncExecutor);
        assertEquals(2, reloaded.size());
        assertEquals(-1L, reloaded.getResumePositionMs("doc:0:101", TEN_MINUTES_MS));
        assertEquals(78_000L, reloaded.getResumePositionMs("doc:1:202", TEN_MINUTES_MS));
    }

    @Test
    public void entriesOlderThanNinetyDaysArePrunedOnLoad() {
        MediaPlaybackResumeStore store = new MediaPlaybackResumeStore(prefs, 500, clock, countingSyncExecutor);
        store.savePositionImmediate("doc:0:old", 60_000L, TEN_MINUTES_MS);

        // Advance 89 days and save a fresh entry
        clock.advance(89L * 24L * 60L * 60L * 1000L);
        store.savePositionImmediate("doc:0:recent", 90_000L, TEN_MINUTES_MS);

        // Advance 2 more days -> "old" is 91 days old, "recent" is 2 days old
        clock.advance(2L * 24L * 60L * 60L * 1000L);
        MediaPlaybackResumeStore reloaded = new MediaPlaybackResumeStore(prefs, 500, clock, countingSyncExecutor);
        assertEquals(1, reloaded.size());
        assertEquals(-1L, reloaded.getResumePositionMs("doc:0:old", TEN_MINUTES_MS));
        assertEquals(88_000L, reloaded.getResumePositionMs("doc:0:recent", TEN_MINUTES_MS));
    }

    @Test
    public void lruCap500EvictsOldestEntry() {
        MediaPlaybackResumeStore store = new MediaPlaybackResumeStore(prefs, MediaPlaybackResumeStore.MAX_ENTRIES, clock, countingSyncExecutor);
        for (int i = 0; i < 505; i++) {
            store.recordProgress("doc:0:" + i, 30_000L + i * 100L, TEN_MINUTES_MS);
        }
        store.flush();
        assertEquals(500, store.size());
        assertEquals(-1L, store.getResumePositionMs("doc:0:0", TEN_MINUTES_MS));
        assertEquals(-1L, store.getResumePositionMs("doc:0:4", TEN_MINUTES_MS));
        assertTrue(store.getResumePositionMs("doc:0:5", TEN_MINUTES_MS) > 0L);
        assertTrue(store.getResumePositionMs("doc:0:504", TEN_MINUTES_MS) > 0L);
    }

    @Test
    public void asyncBackgroundSaveAndFlushNeverLoseLatestPositionOrLruOrder() throws Exception {
        ExecutorService bg = Executors.newSingleThreadExecutor();
        try {
            MediaPlaybackResumeStore store = new MediaPlaybackResumeStore(prefs, 3, clock, bg);
            store.recordProgress("doc:0:1", 25_000L, TEN_MINUTES_MS);
            store.recordProgress("doc:0:2", 35_000L, TEN_MINUTES_MS);
            store.recordProgress("doc:0:3", 45_000L, TEN_MINUTES_MS);
            // Touch doc:0:1 so doc:0:2 becomes eldest
            assertEquals(23_000L, store.getResumePositionMs("doc:0:1", TEN_MINUTES_MS));
            // Save 4th item and immediately flush
            store.savePositionImmediate("doc:0:4", 55_000L, TEN_MINUTES_MS);
            store.flush();

            bg.shutdown();
            assertTrue(bg.awaitTermination(5, TimeUnit.SECONDS));

            MediaPlaybackResumeStore reloaded = new MediaPlaybackResumeStore(prefs, 3, clock, countingSyncExecutor);
            assertEquals(3, reloaded.size());
            assertEquals(-1L, reloaded.getResumePositionMs("doc:0:2", TEN_MINUTES_MS));
            assertEquals(23_000L, reloaded.getResumePositionMs("doc:0:1", TEN_MINUTES_MS));
            assertEquals(43_000L, reloaded.getResumePositionMs("doc:0:3", TEN_MINUTES_MS));
            assertEquals(53_000L, reloaded.getResumePositionMs("doc:0:4", TEN_MINUTES_MS));
        } finally {
            bg.shutdownNow();
        }
    }

    @Test
    public void saveAndResumeAppliesTwoSecondBackoffAndPersistsAcrossReload() {
        MediaPlaybackResumeStore store = new MediaPlaybackResumeStore(prefs, 500, clock, countingSyncExecutor);
        String key = MediaPlaybackResumeStore.buildKey(0, 12345L, 100L, 1);

        store.savePositionImmediate(key, 125_000L, TEN_MINUTES_MS);
        assertEquals(123_000L, store.getResumePositionMs(key, TEN_MINUTES_MS));

        // Reload from SharedPreferences into a fresh instance
        MediaPlaybackResumeStore reloaded = new MediaPlaybackResumeStore(prefs, 500, clock, countingSyncExecutor);
        assertEquals(125_000L, reloaded.getSavedRawPositionMs(key));
        assertEquals(123_000L, reloaded.getResumePositionMs(key, TEN_MINUTES_MS));
    }

    @Test
    public void completionRemovesSavedPositionImmediately() {
        MediaPlaybackResumeStore store = new MediaPlaybackResumeStore(prefs, 500, clock, countingSyncExecutor);
        String key = "doc:0:555";

        store.savePositionImmediate(key, 300_000L, TEN_MINUTES_MS);
        assertEquals(298_000L, store.getResumePositionMs(key, TEN_MINUTES_MS));

        // Advance only 1 second (inside throttle window) and hit >= 95%
        clock.advance(1_000L);
        store.recordProgress(key, 575_000L, TEN_MINUTES_MS);
        assertEquals(-1L, store.getResumePositionMs(key, TEN_MINUTES_MS));

        MediaPlaybackResumeStore reloaded = new MediaPlaybackResumeStore(prefs, 500, clock, countingSyncExecutor);
        assertEquals(-1L, reloaded.getResumePositionMs(key, TEN_MINUTES_MS));
        assertEquals(0, reloaded.size());
    }

    @Test
    public void shortMediaAndFirstTenSecondsAreIgnoredWithoutWipingExistingBookmark() {
        MediaPlaybackResumeStore store = new MediaPlaybackResumeStore(prefs, 500, clock, countingSyncExecutor);
        String shortKey = "doc:0:1";
        store.savePositionImmediate(shortKey, 60_000L, 120_000L);
        assertEquals(-1L, store.getResumePositionMs(shortKey, 120_000L));
        assertEquals(0, store.size());

        String longKey = "doc:0:2";
        store.savePositionImmediate(longKey, 5_000L, TEN_MINUTES_MS);
        assertEquals(-1L, store.getResumePositionMs(longKey, TEN_MINUTES_MS));

        store.savePositionImmediate(longKey, 90_000L, TEN_MINUTES_MS);
        // Transient 0ms before seek finishes must not destroy an existing bookmark
        store.recordProgress(longKey, 0L, TEN_MINUTES_MS);
        assertEquals(88_000L, store.getResumePositionMs(longKey, TEN_MINUTES_MS));

        // Explicit clear does remove it
        store.clear(longKey);
        assertEquals(-1L, store.getResumePositionMs(longKey, TEN_MINUTES_MS));
    }

    @Test
    public void recordProgressThrottlesDiskWritesToFiveSecondsAndFlushPersistsImmediately() {
        MediaPlaybackResumeStore store = new MediaPlaybackResumeStore(prefs, 500, clock, countingSyncExecutor);
        String key = "doc:0:777";

        store.recordProgress(key, 20_000L, TEN_MINUTES_MS);
        assertEquals(1, writeCount.get());

        clock.advance(2_000L);
        store.recordProgress(key, 22_000L, TEN_MINUTES_MS);
        assertEquals(1, writeCount.get());
        assertEquals(22_000L, store.getSavedRawPositionMs(key));

        clock.advance(2_999L);
        store.recordProgress(key, 25_000L, TEN_MINUTES_MS);
        assertEquals(1, writeCount.get());

        clock.advance(1L);
        store.recordProgress(key, 26_000L, TEN_MINUTES_MS);
        assertEquals(2, writeCount.get());

        clock.advance(500L);
        store.recordProgress(key, 27_000L, TEN_MINUTES_MS);
        assertEquals(2, writeCount.get());

        store.flush();
        assertEquals(3, writeCount.get());

        MediaPlaybackResumeStore reloaded = new MediaPlaybackResumeStore(prefs, 500, clock, countingSyncExecutor);
        assertEquals(27_000L, reloaded.getSavedRawPositionMs(key));
    }

    @Test
    public void lruEvictsLeastRecentlyUsedEntriesAndPreservesAccessedEntries() {
        MediaPlaybackResumeStore store = new MediaPlaybackResumeStore(prefs, 3, clock, countingSyncExecutor);
        store.savePositionImmediate("doc:0:1", 20_000L, TEN_MINUTES_MS);
        store.savePositionImmediate("doc:0:2", 30_000L, TEN_MINUTES_MS);
        store.savePositionImmediate("doc:0:3", 40_000L, TEN_MINUTES_MS);

        // Touch doc:0:1 so doc:0:2 becomes the least recently used entry
        assertEquals(18_000L, store.getResumePositionMs("doc:0:1", TEN_MINUTES_MS));

        store.savePositionImmediate("doc:0:4", 50_000L, TEN_MINUTES_MS);
        assertEquals(3, store.size());
        assertEquals(-1L, store.getResumePositionMs("doc:0:2", TEN_MINUTES_MS));
        assertEquals(18_000L, store.getResumePositionMs("doc:0:1", TEN_MINUTES_MS));
        assertEquals(38_000L, store.getResumePositionMs("doc:0:3", TEN_MINUTES_MS));
        assertEquals(48_000L, store.getResumePositionMs("doc:0:4", TEN_MINUTES_MS));

        MediaPlaybackResumeStore reloaded = new MediaPlaybackResumeStore(prefs, 3, clock, countingSyncExecutor);
        assertEquals(3, reloaded.size());
        assertEquals(-1L, reloaded.getResumePositionMs("doc:0:2", TEN_MINUTES_MS));
        assertEquals(48_000L, reloaded.getResumePositionMs("doc:0:4", TEN_MINUTES_MS));
    }

    @Test
    public void enabledToggleAndClearAllWorkAndPersist() {
        MediaPlaybackResumeStore store = new MediaPlaybackResumeStore(prefs, 500, clock, countingSyncExecutor);
        assertTrue(store.isEnabled());

        store.savePositionImmediate("doc:0:10", 60_000L, TEN_MINUTES_MS);
        store.setEnabled(false);
        assertFalse(store.isEnabled());
        assertEquals(-1L, store.getResumePositionMs("doc:0:10", TEN_MINUTES_MS));

        // Ignored while disabled
        store.savePositionImmediate("doc:0:11", 80_000L, TEN_MINUTES_MS);

        MediaPlaybackResumeStore reloaded = new MediaPlaybackResumeStore(prefs, 500, clock, countingSyncExecutor);
        assertFalse(reloaded.isEnabled());
        reloaded.setEnabled(true);
        assertEquals(58_000L, reloaded.getResumePositionMs("doc:0:10", TEN_MINUTES_MS));
        assertEquals(-1L, reloaded.getResumePositionMs("doc:0:11", TEN_MINUTES_MS));

        reloaded.clearAll();
        assertEquals(0, reloaded.size());
        MediaPlaybackResumeStore afterClear = new MediaPlaybackResumeStore(prefs, 500, clock, countingSyncExecutor);
        assertEquals(0, afterClear.size());
    }

    @Test
    public void corruptJsonInPreferencesIsHandledSafely() {
        prefs.edit().putString(MediaPlaybackResumeStore.KEY_ENTRIES_JSON, "{not-valid-json").commit();
        MediaPlaybackResumeStore store = new MediaPlaybackResumeStore(prefs, 500, clock, countingSyncExecutor);
        assertEquals(0, store.size());
        assertEquals(-1L, store.getResumePositionMs("doc:0:1", TEN_MINUTES_MS));

        store.savePositionImmediate("doc:0:1", 45_000L, TEN_MINUTES_MS);
        assertEquals(43_000L, store.getResumePositionMs("doc:0:1", TEN_MINUTES_MS));
    }

    @Test
    public void formatTimestampHandlesMinutesAndHours() {
        assertEquals("00:00", MediaPlaybackResumeStore.formatTimestamp(-500L));
        assertEquals("00:08", MediaPlaybackResumeStore.formatTimestamp(8_500L));
        assertEquals("05:30", MediaPlaybackResumeStore.formatTimestamp(330_000L));
        assertEquals("59:59", MediaPlaybackResumeStore.formatTimestamp(3_599_000L));
        assertEquals("1:00:00", MediaPlaybackResumeStore.formatTimestamp(3_600_000L));
        assertEquals("2:05:09", MediaPlaybackResumeStore.formatTimestamp((2 * 3600 + 5 * 60 + 9) * 1000L));
    }

    @Test
    public void singletonLazyInitializesSafelyWhenApplicationContextStartsNull() throws Exception {
        Context previousContext = ApplicationLoader.applicationContext;
        try {
            resetSingleton();
            ApplicationLoader.applicationContext = null;

            MediaPlaybackResumeStore store = MediaPlaybackResumeStore.getInstance();
            assertTrue(store.isEnabled());
            store.savePositionImmediate("doc:0:99", 50_000L, TEN_MINUTES_MS);
            assertEquals(48_000L, store.getResumePositionMs("doc:0:99", TEN_MINUTES_MS));

            ApplicationLoader.applicationContext = RuntimeEnvironment.getApplication();
            ApplicationLoader.applicationContext.getSharedPreferences(MediaPlaybackResumeStore.PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().clear().commit();
            assertEquals(48_000L, store.getResumePositionMs("doc:0:99", TEN_MINUTES_MS));
        } finally {
            ApplicationLoader.applicationContext = previousContext;
            resetSingleton();
        }
    }

    @Test
    public void concurrentReadsAndWritesRemainBoundedAndThreadSafe() throws Exception {
        MediaPlaybackResumeStore store = new MediaPlaybackResumeStore(prefs, 50, clock, Runnable::run);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch latch = new CountDownLatch(4);
        for (int t = 0; t < 4; t++) {
            final int threadId = t;
            pool.execute(() -> {
                try {
                    for (int i = 0; i < 40; i++) {
                        String key = "doc:0:" + (threadId * 100 + i);
                        store.recordProgress(key, 30_000L + i * 1000L, TEN_MINUTES_MS);
                        store.getResumePositionMs(key, TEN_MINUTES_MS);
                    }
                } finally {
                    latch.countDown();
                }
            });
        }
        assertTrue(latch.await(10, TimeUnit.SECONDS));
        pool.shutdownNow();
        store.flush();
        assertTrue(store.size() <= 50);
    }

    private static MessageObject makeMessageObject(
            int account,
            long dialogId,
            int messageId,
            long documentId,
            boolean secretMessageClass,
            int msgTtl,
            int mediaTtlSeconds,
            boolean noForwards
    ) {
        TLRPC.Message msg = secretMessageClass ? new TLRPC.TL_message_secret() : new TLRPC.TL_message();
        msg.id = messageId;
        msg.dialog_id = dialogId;
        msg.peer_id = new TLRPC.TL_peerUser();
        msg.ttl = msgTtl;
        msg.noforwards = noForwards;
        TLRPC.TL_messageMediaDocument media = new TLRPC.TL_messageMediaDocument();
        media.ttl_seconds = mediaTtlSeconds;
        TLRPC.TL_document doc = new TLRPC.TL_document();
        doc.id = documentId;
        doc.mime_type = "video/mp4";
        media.document = doc;
        msg.media = media;
        return new MessageObject(account, msg, "", "", "", false, false, false, false);
    }

    private static MessageObject makePaidMediaMessageObject(int account, long dialogId, int messageId, boolean unlocked) {
        TLRPC.TL_message msg = new TLRPC.TL_message();
        msg.id = messageId;
        msg.dialog_id = dialogId;
        msg.peer_id = new TLRPC.TL_peerUser();
        TLRPC.TL_messageMediaPaidMedia paid = new TLRPC.TL_messageMediaPaidMedia();
        if (unlocked) {
            TLRPC.TL_messageExtendedMedia ext = new TLRPC.TL_messageExtendedMedia();
            TLRPC.TL_messageMediaDocument docMedia = new TLRPC.TL_messageMediaDocument();
            TLRPC.TL_document doc = new TLRPC.TL_document();
            doc.id = 7777L;
            docMedia.document = doc;
            ext.media = docMedia;
            paid.extended_media.add(ext);
        } else {
            paid.extended_media.add(new TLRPC.TL_messageExtendedMediaPreview());
        }
        msg.media = paid;
        return new MessageObject(account, msg, "", "", "", false, false, false, false);
    }

    private static void resetSingleton() throws Exception {
        Field instanceField = MediaPlaybackResumeStore.class.getDeclaredField("instance");
        instanceField.setAccessible(true);
        instanceField.set(null, null);
    }

    private static final class FakeClock implements MediaPlaybackResumeStore.Clock {
        private long elapsedMs;
        private long wallMs;

        FakeClock(long elapsedMs, long wallMs) {
            this.elapsedMs = elapsedMs;
            this.wallMs = wallMs;
        }

        void advance(long deltaMs) {
            elapsedMs += deltaMs;
            wallMs += deltaMs;
        }

        @Override
        public long elapsedRealtimeMs() {
            return elapsedMs;
        }

        @Override
        public long currentTimeMs() {
            return wallMs;
        }
    }
}
