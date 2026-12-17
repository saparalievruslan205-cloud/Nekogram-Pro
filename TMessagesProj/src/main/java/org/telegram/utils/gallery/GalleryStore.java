package org.telegram.utils.gallery;

import android.os.SystemClock;

import androidx.annotation.MainThread;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.PagedGalleryIndex;

import java.util.ArrayList;

/** UI subscriptions over the same bounded index as the attachment sheet. */
@MainThread
public final class GalleryStore implements PagedGalleryIndex.Listener, NotificationCenter.NotificationCenterDelegate {
    public interface Listener {
        /**
         * UI thread. {@code current} may equal {@code previous} when a load was requested with a guid and nothing changed.
         *
         * @param guids non-zero guids of the {@link #load(int)} calls this update answers
         */
        @MainThread
        void onGalleryUpdate(@Nullable PagedGalleryIndex previous, PagedGalleryIndex current, Object prepared, int[] guids);
    }

    private static volatile GalleryStore instance;

    public static GalleryStore getInstance() {
        GalleryStore local = instance;
        if (local == null) {
            synchronized (GalleryStore.class) {
                local = instance;
                if (local == null) {
                    instance = local = new GalleryStore();
                }
            }
        }
        return local;
    }

    /** The store if someone already asked for the gallery, else null: nothing is created. */
    @Nullable
    public static GalleryStore peek() {
        return instance;
    }

    /** What a screen does with an update; static, so it cannot hold the screen strongly. */
    public interface Handler<T> {
        void onGalleryUpdate(T owner, PagedGalleryIndex current, int[] guids);
    }

    /**
     * A listener that holds its screen weakly, as NotificationCenter weak observers did: a screen that
     * is gone without unregistering is not kept alive by the store, and the listener drops itself.
     */
    public static <T> Listener weakListener(T owner, Handler<T> handler) {
        final java.lang.ref.WeakReference<T> ref = new java.lang.ref.WeakReference<>(owner);
        return new Listener() {
            @Override
            public void onGalleryUpdate(@Nullable PagedGalleryIndex previous, PagedGalleryIndex current, Object prepared, int[] guids) {
                final T o = ref.get();
                if (o == null) {
                    getInstance().removeListener(this);
                    return;
                }
                handler.onGalleryUpdate(o, current, guids);
            }
        };
    }

    private final ArrayList<Listener> listeners = new ArrayList<>();
    private final ArrayList<Integer> pendingGuids = new ArrayList<>();
    private final GalleryChangeScheduler changes = new GalleryChangeScheduler(300, 1000, 2000);
    private final Runnable publishChanges = () -> {
        changes.onRun(SystemClock.uptimeMillis());
        onIndexReady(snapshot());
    };

    private GalleryStore() {}

    @Nullable
    public PagedGalleryIndex snapshot() {
        return PagedGalleryIndex.current();
    }

    public void addListener(Listener listener) {
        if (listeners.contains(listener)) return;
        if (listeners.isEmpty()) {
            NotificationCenter center = NotificationCenter.getGlobalInstance();
            center.addObserver(this, NotificationCenter.pagedGalleryIndexDidLoad);
            center.addObserver(this, NotificationCenter.pagedGalleryItemChanged);
            center.addObserver(this, NotificationCenter.pagedGalleryItemDeleted);
        }
        listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        if (!listeners.remove(listener) || !listeners.isEmpty()) return;
        NotificationCenter center = NotificationCenter.getGlobalInstance();
        center.removeObserver(this, NotificationCenter.pagedGalleryIndexDidLoad);
        center.removeObserver(this, NotificationCenter.pagedGalleryItemChanged);
        center.removeObserver(this, NotificationCenter.pagedGalleryItemDeleted);
        AndroidUtilities.cancelRunOnUIThread(publishChanges);
        changes.cancel();
        pendingGuids.clear();
        PagedGalleryIndex.removeSharedListener(this);
    }

    public void load(int guid) {
        if (listeners.isEmpty()) {
            PagedGalleryIndex.warmUp(ApplicationLoader.applicationContext);
            return;
        }
        if (guid != 0 && !pendingGuids.contains(guid)) pendingGuids.add(guid);
        PagedGalleryIndex.requestShared(ApplicationLoader.applicationContext, this);
    }

    @Override
    public boolean isGalleryVisible() {
        return !listeners.isEmpty();
    }

    @Override
    public void onIndexReady(PagedGalleryIndex index) {
        int[] guids = new int[pendingGuids.size()];
        for (int i = 0; i < guids.length; i++) guids[i] = pendingGuids.get(i);
        pendingGuids.clear();
        for (Listener listener : new ArrayList<>(listeners)) {
            if (listeners.contains(listener)) listener.onGalleryUpdate(null, index, null, guids);
        }
    }

    @Override public void onPageReady() {}

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        AndroidUtilities.cancelRunOnUIThread(publishChanges);
        if (id == NotificationCenter.pagedGalleryItemChanged) {
            long now = SystemClock.uptimeMillis();
            AndroidUtilities.runOnUIThread(publishChanges, Math.max(0, changes.onChange(now, true) - now));
        } else {
            publishChanges.run();
        }
    }
}
