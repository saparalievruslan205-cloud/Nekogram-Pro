package org.telegram.messenger;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Collections;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, application = Application.class)
public class FeedReportsPrivacyTest {

    @Before
    public void setUp() {
        Application app = RuntimeEnvironment.getApplication();
        ApplicationLoader.applicationContext = app;
        app.getSharedPreferences("feed_events", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test
    public void onlyExplicitLikeAndDislikeEventsAreAllowed() {
        FeedTelemetry.Event like = new FeedTelemetry.Event(-1001L, 42L, 10, FeedTelemetry.Event.LIKE, null, "news", null, 1000, 1L);
        FeedTelemetry.Event dislike = new FeedTelemetry.Event(-1001L, 42L, 11, FeedTelemetry.Event.DISLIKE, null, "news", null, 1000, 2L);
        FeedTelemetry.Event openLink = new FeedTelemetry.Event(-1001L, 42L, 12, "open_link", "external", "news", null, 1000, 3L);
        FeedTelemetry.Event openMedia = new FeedTelemetry.Event(-1001L, 42L, 13, "open_media", "photo", "news", null, 1000, 4L);

        assertTrue(FeedReports.shouldEnqueueEvent(like));
        assertTrue(FeedReports.shouldEnqueueEvent(dislike));
        assertFalse(FeedReports.shouldEnqueueEvent(openLink));
        assertFalse(FeedReports.shouldEnqueueEvent(openMedia));
        assertFalse(FeedReports.shouldEnqueueEvent(null));
    }

    @Test
    public void passiveEventsAndHoldDoNotWriteToDisk() {
        FeedTelemetry.Event openLink = new FeedTelemetry.Event(-1001L, 42L, 12, "open_link", "external", "news", null, 1000, 3L);
        FeedReports.event(0, openLink);
        FeedReports.hold(0, openLink, "https://example.com");
        FeedReports.hold(0, null, "https://example.com");

        SharedPreferences prefs = RuntimeEnvironment.getApplication().getSharedPreferences("feed_events", Context.MODE_PRIVATE);
        assertTrue(prefs.getAll().isEmpty());
    }

    @Test
    public void readsAndListViewsTrackersAreNoOp() {
        FeedReports.Reads reads = new FeedReports.Reads(0, "news");
        reads.tracker.setActive(true);
        reads.tracker.tick();
        reads.finish();

        FeedTelemetry.ListViews listViews = FeedReports.listViews(0);
        listViews.still(Collections.singletonList(new long[]{-1001L, 10L, 0L}));
        listViews.moved();
    }
}
