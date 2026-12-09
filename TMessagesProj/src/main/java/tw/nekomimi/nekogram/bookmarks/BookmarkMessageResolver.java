package tw.nekomimi.nekogram.bookmarks;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.MessageObject;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves {@link MessageObject} instances for bookmarked message IDs from the open chat's
 * in-memory dictionary and via batched local/server lookup.
 */
public interface BookmarkMessageResolver {

    interface Callback {
        void onResolved(@NonNull Map<Integer, MessageObject> resolved, @NonNull Set<Integer> missingIds);
    }

    /**
     * Synchronously returns an already-loaded {@link MessageObject} from memory if available.
     */
    @Nullable
    MessageObject find(int messageId);

    /**
     * Fetches missing messages in a single batch (local DB / network) and delivers results on the UI thread.
     * Any requested IDs that do not exist (or were deleted) are reported in {@code missingIds}.
     */
    void request(@NonNull List<Integer> messageIds, @NonNull Callback callback);
}
