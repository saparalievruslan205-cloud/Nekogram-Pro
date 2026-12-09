package tw.nekomimi.nekogram.downloads;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DownloadQueueManagerTest {

    @Test
    public void documentKeyPrefersDcAndDocumentIdWithFileNameFallback() {
        assertEquals("2_999111", DownloadQueuePolicy.documentKey(2, 999111L, "fallback.mp4"));
        assertEquals("fallback.mp4", DownloadQueuePolicy.documentKey(2, 0L, "fallback.mp4"));
        assertNull(DownloadQueuePolicy.documentKey(2, 0L, ""));
        assertNull(DownloadQueuePolicy.documentKey(2, 0L, null));
    }

    @Test
    public void moveToFrontAndSwapPreserveRelativeOrder() {
        List<String> queue = new ArrayList<>(Arrays.asList("a", "b", "c", "d"));

        assertFalse(DownloadQueuePolicy.moveToFront(queue, "a"));
        assertFalse(DownloadQueuePolicy.moveToFront(queue, "missing"));
        assertTrue(DownloadQueuePolicy.moveToFront(queue, "c"));
        assertEquals(Arrays.asList("c", "a", "b", "d"), queue);

        assertTrue(DownloadQueuePolicy.moveIndexToFront(queue, 3));
        assertEquals(Arrays.asList("d", "c", "a", "b"), queue);
        assertFalse(DownloadQueuePolicy.moveIndexToFront(queue, -1));
        assertFalse(DownloadQueuePolicy.moveIndexToFront(queue, 4));

        assertTrue(DownloadQueuePolicy.swapItems(queue, 1, 2));
        assertEquals(Arrays.asList("d", "a", "c", "b"), queue);
        assertFalse(DownloadQueuePolicy.swapItems(queue, 1, 1));
        assertFalse(DownloadQueuePolicy.swapItems(queue, -1, 2));
    }

    @Test
    public void pauseAllAndResumeAllTrackQueueStateHonestly() {
        DownloadQueuePolicy.QueueState state = new DownloadQueuePolicy.QueueState();
        List<String> keys = Arrays.asList("2_1", "2_2", "2_3");

        assertTrue(state.pauseAll(Collections.emptyList()).isEmpty());
        assertFalse(state.isQueuePausedFlag());

        List<String> paused = state.pauseAll(keys);
        assertEquals(keys, paused);
        assertTrue(state.isQueuePausedFlag());
        assertTrue(state.isPaused("2_1"));
        assertTrue(state.isPaused("2_2"));
        assertTrue(state.isPaused("2_3"));

        List<String> resumed = state.resumeAll(keys);
        assertEquals(keys, resumed);
        assertFalse(state.isQueuePausedFlag());
        assertFalse(state.isPaused("2_1"));
        assertTrue(state.getPausedKeysSnapshot().isEmpty());
    }

    @Test
    public void individualPauseResumeAndPrioritizeTransitions() {
        DownloadQueuePolicy.QueueState state = new DownloadQueuePolicy.QueueState();
        List<String> queue = new ArrayList<>(Arrays.asList("2_1", "2_2", "2_3"));

        state.pauseItem("2_1", queue);
        assertTrue(state.isPaused("2_1"));
        assertFalse(state.isQueuePausedFlag());

        state.pauseItem("2_2", queue);
        state.pauseItem("2_3", queue);
        assertTrue(state.isQueuePausedFlag());

        // Prioritizing paused last item moves it to index 0, unpauses it, and clears global pause
        assertTrue(state.prioritizeItem(queue, 2, "2_3"));
        assertEquals(Arrays.asList("2_3", "2_1", "2_2"), queue);
        assertFalse(state.isPaused("2_3"));
        assertTrue(state.isPaused("2_1"));
        assertTrue(state.isPaused("2_2"));
        assertFalse(state.isQueuePausedFlag());

        // Cancelling the only active item leaves only paused items -> global pause becomes true
        queue.remove("2_3");
        state.removeItem("2_3", queue);
        assertTrue(state.isQueuePausedFlag());

        // Removing all items resets global pause to false
        queue.clear();
        state.removeItem("2_1", queue);
        state.removeItem("2_2", queue);
        assertFalse(state.isQueuePausedFlag());
    }

    @Test
    public void pauseCancelSuppressionHandlesAsyncFastResumeRaceWithoutHidingRealFailures() {
        DownloadQueuePolicy.QueueState state = new DownloadQueuePolicy.QueueState();
        List<String> queue = Arrays.asList("2_10", "2_20");

        // Pause item and dispatch cancelLoadFile
        state.pauseItem("2_10", queue);
        state.notePauseCancelDispatched("2_10");

        // Real network/disk errors must NEVER be suppressed
        assertFalse(state.consumeIgnoredCancelFailure("2_10", 0));
        assertFalse(state.consumeIgnoredCancelFailure("2_10", -1));

        // Simulate fast resume before old operation's cancel callback (reason=1) arrives
        state.resumeItem("2_10");
        assertFalse(state.isPaused("2_10"));

        // First stale reason=1 callback IS suppressed by the dispatched token
        assertTrue(state.consumeIgnoredCancelFailure("2_10", DownloadQueuePolicy.FAIL_REASON_CANCELLED));
        // Second unprompted reason=1 callback is NOT suppressed
        assertFalse(state.consumeIgnoredCancelFailure("2_10", DownloadQueuePolicy.FAIL_REASON_CANCELLED));

        // Explicit clearItem (real user cancel) clears both pause flag and pending cancel tokens
        state.pauseItem("2_20", queue);
        state.notePauseCancelDispatched("2_20");
        state.clearItem("2_20");
        assertFalse(state.isPaused("2_20"));
        assertFalse(state.consumeIgnoredCancelFailure("2_20", DownloadQueuePolicy.FAIL_REASON_CANCELLED));
    }

    @Test
    public void classifyQueueAndSummarizeMixedAndPausedQueues() {
        // 5 items just resumed (STARTING) with maxActiveHint=2 -> 2 active, 3 queued
        List<Boolean> nonePaused = Arrays.asList(false, false, false, false, false);
        List<Integer> allStarting = Arrays.asList(
                DownloadQueuePolicy.LOADER_STATE_STARTING,
                DownloadQueuePolicy.LOADER_STATE_STARTING,
                DownloadQueuePolicy.LOADER_STATE_STARTING,
                DownloadQueuePolicy.LOADER_STATE_STARTING,
                DownloadQueuePolicy.LOADER_STATE_STARTING
        );
        List<DownloadQueuePolicy.ItemState> startingStates = DownloadQueuePolicy.classifyQueue(nonePaused, allStarting, 2);
        assertEquals(Arrays.asList(
                DownloadQueuePolicy.ItemState.ACTIVE,
                DownloadQueuePolicy.ItemState.ACTIVE,
                DownloadQueuePolicy.ItemState.QUEUED,
                DownloadQueuePolicy.ItemState.QUEUED,
                DownloadQueuePolicy.ItemState.QUEUED
        ), startingStates);
        DownloadQueuePolicy.QueueSummary summary = DownloadQueuePolicy.summarizeStates(startingStates);
        assertEquals(5, summary.totalCount);
        assertEquals(2, summary.activeCount);
        assertEquals(3, summary.queuedCount);
        assertEquals(0, summary.pausedCount);
        assertFalse(summary.allPaused);
        assertTrue(summary.hasRunningDownloads());

        // Mixed: active, starting (takes 2nd slot), queued, explicitly paused, idle-not-paused (queued, NOT paused)
        List<Boolean> mixedPaused = Arrays.asList(false, false, false, true, false);
        List<Integer> mixedLoader = Arrays.asList(
                DownloadQueuePolicy.LOADER_STATE_ACTIVE,
                DownloadQueuePolicy.LOADER_STATE_STARTING,
                DownloadQueuePolicy.LOADER_STATE_QUEUED,
                DownloadQueuePolicy.LOADER_STATE_ACTIVE,
                DownloadQueuePolicy.LOADER_STATE_IDLE
        );
        List<DownloadQueuePolicy.ItemState> mixedStates = DownloadQueuePolicy.classifyQueue(mixedPaused, mixedLoader, 2);
        assertEquals(Arrays.asList(
                DownloadQueuePolicy.ItemState.ACTIVE,
                DownloadQueuePolicy.ItemState.ACTIVE,
                DownloadQueuePolicy.ItemState.QUEUED,
                DownloadQueuePolicy.ItemState.PAUSED,
                DownloadQueuePolicy.ItemState.QUEUED
        ), mixedStates);
        DownloadQueuePolicy.QueueSummary mixedSummary = DownloadQueuePolicy.summarizeStates(mixedStates);
        assertEquals(new DownloadQueuePolicy.QueueSummary(2, 2, 1), mixedSummary);
        assertFalse(mixedSummary.allPaused);

        // All paused (requires explicit isPausedFlag == true)
        DownloadQueuePolicy.QueueSummary pausedSummary = DownloadQueuePolicy.summarizeStates(
                DownloadQueuePolicy.classifyQueue(
                        Arrays.asList(true, true),
                        Arrays.asList(DownloadQueuePolicy.LOADER_STATE_IDLE, DownloadQueuePolicy.LOADER_STATE_IDLE),
                        2
                )
        );
        assertTrue(pausedSummary.allPaused);
        assertFalse(pausedSummary.hasRunningDownloads());
        assertEquals(2, pausedSummary.pausedCount);

        // Empty queue is NOT allPaused
        DownloadQueuePolicy.QueueSummary emptySummary = DownloadQueuePolicy.summarizeStates(Collections.emptyList());
        assertTrue(emptySummary.isEmpty());
        assertFalse(emptySummary.allPaused);
    }

    @Test
    public void idleLoaderWithoutPauseFlagIsQueuedNotPaused() {
        assertEquals(
                DownloadQueuePolicy.ItemState.QUEUED,
                DownloadQueuePolicy.classifyItem(false, DownloadQueuePolicy.LOADER_STATE_IDLE, 0, 2)
        );
        assertEquals(
                DownloadQueuePolicy.ItemState.PAUSED,
                DownloadQueuePolicy.classifyItem(true, DownloadQueuePolicy.LOADER_STATE_IDLE, 0, 2)
        );
        assertEquals(
                DownloadQueuePolicy.ItemState.PAUSED,
                DownloadQueuePolicy.classifyItem(true, DownloadQueuePolicy.LOADER_STATE_ACTIVE, 0, 2)
        );
    }

    @Test
    public void pausedKeysPersistAndRestoreAcrossRestarts() {
        final Set<String> backingStore = new LinkedHashSet<>();
        DownloadQueuePolicy.PausedKeysStore store = new DownloadQueuePolicy.PausedKeysStore() {
            @Override
            public Set<String> loadPausedKeys() {
                return new LinkedHashSet<>(backingStore);
            }

            @Override
            public void savePausedKeys(Set<String> pausedKeys) {
                backingStore.clear();
                if (pausedKeys != null) {
                    backingStore.addAll(pausedKeys);
                }
            }
        };

        DownloadQueuePolicy.QueueState session1 = new DownloadQueuePolicy.QueueState(store);
        List<String> keys = Arrays.asList("2_101", "2_102", "2_103");
        session1.pauseItem("2_101", keys);
        session1.pauseItem("2_103", keys);
        assertEquals(new LinkedHashSet<>(Arrays.asList("2_101", "2_103")), backingStore);

        // Simulate app restart with a fresh QueueState attached to the same store
        DownloadQueuePolicy.QueueState session2 = new DownloadQueuePolicy.QueueState(store);
        assertTrue(session2.isPaused("2_101"));
        assertFalse(session2.isPaused("2_102"));
        assertTrue(session2.isPaused("2_103"));

        // Retaining only surviving downloads prunes completed/removed key from persistence
        session2.retainKeys(Arrays.asList("2_101", "2_102"));
        assertTrue(session2.isPaused("2_101"));
        assertFalse(session2.isPaused("2_103"));
        assertEquals(new LinkedHashSet<>(Collections.singletonList("2_101")), backingStore);

        // Resuming clears persistence
        session2.resumeItem("2_101");
        assertTrue(backingStore.isEmpty());
    }

    @Test
    public void queueSnapshotSupportsO1LookupAndFreshnessThrottling() {
        List<String> keys = Arrays.asList("2_1", "2_2", "2_3", "2_4");
        List<Boolean> paused = Arrays.asList(false, false, true, false);
        List<Integer> loader = Arrays.asList(
                DownloadQueuePolicy.LOADER_STATE_ACTIVE,
                DownloadQueuePolicy.LOADER_STATE_QUEUED,
                DownloadQueuePolicy.LOADER_STATE_IDLE,
                DownloadQueuePolicy.LOADER_STATE_IDLE
        );

        DownloadQueuePolicy.QueueSnapshot snapshot = DownloadQueuePolicy.QueueSnapshot.build(keys, paused, loader, 2, 1_000L);
        assertEquals(DownloadQueuePolicy.ItemState.ACTIVE, snapshot.getState("2_1"));
        assertEquals(DownloadQueuePolicy.ItemState.QUEUED, snapshot.getState("2_2"));
        assertEquals(DownloadQueuePolicy.ItemState.PAUSED, snapshot.getState("2_3"));
        assertEquals(DownloadQueuePolicy.ItemState.QUEUED, snapshot.getState("2_4"));
        assertNull(snapshot.getState("missing"));

        assertEquals(0, snapshot.getIndex("2_1"));
        assertEquals(2, snapshot.getIndex("2_3"));
        assertEquals(-1, snapshot.getIndex("missing"));

        assertEquals(new DownloadQueuePolicy.QueueSummary(1, 2, 1), snapshot.summary);
        assertTrue(snapshot.isFresh(1_100L, 150L));
        assertFalse(snapshot.isFresh(1_150L, 150L));
        assertFalse(DownloadQueuePolicy.QueueSnapshot.EMPTY.isFresh(1_000L, 150L));
    }

    @Test
    public void speedAndPercentHelpersHandleEdgeCasesAndLargeFiles() {
        assertEquals(0L, DownloadQueuePolicy.computeSpeedBytesPerSec(1000L, 1000L, 1000L, 2000L));
        assertEquals(0L, DownloadQueuePolicy.computeSpeedBytesPerSec(2000L, 1000L, 1000L, 2000L));
        assertEquals(0L, DownloadQueuePolicy.computeSpeedBytesPerSec(1000L, 2000L, 2000L, 2000L));
        assertEquals(2_097_152L, DownloadQueuePolicy.computeSpeedBytesPerSec(0L, 1000L, 1_048_576L, 1500L));

        assertEquals(0, DownloadQueuePolicy.computeProgressPercent(0L, 0L));
        assertEquals(0, DownloadQueuePolicy.computeProgressPercent(-10L, 100L));
        assertEquals(50, DownloadQueuePolicy.computeProgressPercent(1_500_000_000L, 3_000_000_000L));
        assertEquals(100, DownloadQueuePolicy.computeProgressPercent(3_500_000_000L, 3_000_000_000L));
    }

    @Test
    public void mediaQueueStringsHaveMatchingKeysAndValidFormatsInEnAndRu() throws Exception {
        File root = repoRoot();
        Map<String, String> en = parseStringsXml(new File(root, "TMessagesProj/src/main/res/values/strings_pro_media_queue.xml"));
        Map<String, String> ru = parseStringsXml(new File(root, "TMessagesProj/src/main/res/values-ru/strings_pro_media_queue.xml"));

        assertEquals("English and Russian strings_pro_media_queue.xml must define identical keys", en.keySet(), ru.keySet());
        assertFalse(en.isEmpty());
        for (String key : en.keySet()) {
            assertTrue("Unexpected key prefix: " + key,
                    key.startsWith("ProResume") || key.startsWith("ProDownloadQueue"));
        }

        for (Map<String, String> map : new Map[]{en, ru}) {
            assertTrue(String.format(Locale.US, map.get("ProResumeContinuedFrom"), "05:30").contains("05:30"));
            assertTrue(String.format(Locale.US, map.get("ProDownloadQueueHeaderPaused"), 5).contains("5"));
            assertTrue(String.format(Locale.US, map.get("ProDownloadQueueHeaderAll"), 2, 3, 1).contains("2"));
            assertTrue(String.format(Locale.US, map.get("ProDownloadQueueHeaderActiveQueued"), 2, 3).contains("3"));
            assertTrue(String.format(Locale.US, map.get("ProDownloadQueueHeaderActivePaused"), 1, 4).contains("4"));
            assertTrue(String.format(Locale.US, map.get("ProDownloadQueueHeaderActive"), 2).contains("2"));
            assertTrue(String.format(Locale.US, map.get("ProDownloadQueueHeaderQueuedPaused"), 2, 1).contains("2"));
            assertTrue(String.format(Locale.US, map.get("ProDownloadQueueHeaderQueued"), 3).contains("3"));
            assertTrue(String.format(Locale.US, map.get("ProDownloadQueueSpeed"), "2.4 MB").contains("2.4 MB"));
            assertTrue(String.format(Locale.US, map.get("ProDownloadQueueStatusDownloadingProgress"), 42).contains("42%"));
            assertTrue(String.format(Locale.US, map.get("ProDownloadQueueStatusDownloadingSpeed"), 42, "2.4 MB/s").contains("42%"));
            assertTrue(String.format(Locale.US, map.get("ProDownloadQueueStatusQueuedPosition"), 3).contains("#3"));
            assertTrue(String.format(Locale.US, map.get("ProDownloadQueueStatusPausedProgress"), 65).contains("65%"));
        }
    }

    private static File repoRoot() {
        File dir = new File(System.getProperty("user.dir")).getAbsoluteFile();
        while (dir != null) {
            if (new File(dir, "settings.gradle").isFile()
                    && new File(dir, "TMessagesProj").isDirectory()) {
                return dir;
            }
            dir = dir.getParentFile();
        }
        throw new IllegalStateException("Could not locate repository root from " + System.getProperty("user.dir"));
    }

    private static Map<String, String> parseStringsXml(File file) throws Exception {
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file);
        NodeList nodes = doc.getElementsByTagName("string");
        Map<String, String> result = new HashMap<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Element el = (Element) nodes.item(i);
            result.put(el.getAttribute("name"), el.getTextContent());
        }
        return result;
    }
}
