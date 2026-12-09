package tw.nekomimi.nekogram.search;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Components.Reactions.ReactionsLayoutInBubble;

import java.util.ArrayList;
import java.util.HashSet;

/**
 * Executes paginated {@link TLRPC.TL_messages_search} requests with server-side filters
 * and date bounds, applies {@link CombinedChatSearchFilter#matches} on the client without
 * corrupting {@code MediaDataController}'s raw pagination cursor, and automatically fetches
 * additional pages up to a strict burst limit when client filtering drops most results.
 */
public final class CombinedChatSearchEngine {

    public static final int PAGE_SIZE = 50;
    public static final int MAX_AUTO_PAGES_PER_BURST = 6;
    public static final int MAX_AUTO_PAGES_MEDIA = 20;
    public static final int LIST_TARGET_NEW_MATCHES = 12;

    public interface Listener {
        void onCombinedSearchLoading(boolean loading);
        void onCombinedSearchResults(
                boolean jumpToMessage,
                @Nullable MessageObject targetMessage,
                int mask,
                int currentIndex,
                int matchedCount,
                boolean endReached
        );
        default void onCombinedSearchError(@NonNull String errorText) {
        }
    }

    private final int currentAccount;
    @Nullable
    private Listener listener;

    private final ArrayList<MessageObject> matchedMessages = new ArrayList<>();
    private final HashSet<String> matchedKeys = new HashSet<>();

    private boolean active;
    @Nullable
    private CombinedChatSearchQuery activeQuery;
    @NonNull
    private String activeServerQuery = "";
    private long dialogId;
    private long mergeDialogId;
    private long replyMessageId;
    @Nullable
    private TLRPC.User fromUser;
    @Nullable
    private TLRPC.Chat fromChat;
    @Nullable
    private ReactionsLayoutInBubble.VisibleReaction reaction;

    private int currentIndex;
    private int nextOffsetId;
    private boolean primaryEndReached;
    private boolean mergeEndReached;
    private boolean queryingMerge;
    private boolean loading;
    private int reqId;
    private int generation;

    private boolean burstJumpToMatch;
    private int burstTargetNewMatches;
    private int burstNewMatches;
    private int burstPagesFetched;
    private int attemptPagesFetched;
    private boolean forceEmptyFilter;
    private boolean dateToOffsetResolved;
    private int pendingJumpIndex = -1;

    public CombinedChatSearchEngine(int currentAccount, @Nullable Listener listener) {
        this.currentAccount = currentAccount;
        this.listener = listener;
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    public boolean isActive() {
        return active;
    }

    public boolean isLoading() {
        return loading;
    }

    public boolean isEndReached() {
        return primaryEndReached && (mergeDialogId == 0L || mergeEndReached);
    }

    @NonNull
    public ArrayList<MessageObject> getMatchedMessages() {
        return matchedMessages;
    }

    public int getMatchedCount() {
        return matchedMessages.size();
    }

    public int getCurrentIndex() {
        return currentIndex;
    }

    public int getMask() {
        int mask = 0;
        if (!matchedMessages.isEmpty() && (currentIndex < matchedMessages.size() - 1 || !isEndReached())) {
            mask |= 1;
        }
        if (currentIndex > 0) {
            mask |= 2;
        }
        return mask;
    }

    public void startSearch(
            @NonNull CombinedChatSearchQuery query,
            long dialogId,
            long mergeDialogId,
            long replyMessageId,
            @Nullable TLRPC.User fromUser,
            @Nullable TLRPC.Chat fromChat,
            @Nullable ReactionsLayoutInBubble.VisibleReaction reaction,
            boolean jumpToFirst,
            boolean forList
    ) {
        cancelRequestOnly();
        this.active = true;
        this.activeQuery = query;
        CombinedChatSearchFilter.ParsedQuery parsed = CombinedChatSearchFilter.parseQuery(query.rawText, query.exactPhrase);
        this.activeServerQuery = parsed.serverQuery;
        this.dialogId = dialogId;
        this.mergeDialogId = mergeDialogId;
        this.replyMessageId = replyMessageId;
        this.fromUser = fromUser;
        this.fromChat = fromChat;
        this.reaction = reaction;

        matchedMessages.clear();
        matchedKeys.clear();
        currentIndex = 0;
        nextOffsetId = 0;
        primaryEndReached = false;
        mergeEndReached = mergeDialogId == 0L;
        queryingMerge = false;

        burstJumpToMatch = jumpToFirst;
        burstTargetNewMatches = forList ? LIST_TARGET_NEW_MATCHES : 1;
        burstNewMatches = 0;
        burstPagesFetched = 0;
        attemptPagesFetched = 0;
        forceEmptyFilter = false;
        dateToOffsetResolved = false;
        pendingJumpIndex = jumpToFirst ? 0 : -1;

        setLoading(true);
        fetchNextPage();
    }

    /**
     * Steps through filtered results ({@code older == true} moves toward older messages).
     */
    public void step(boolean older) {
        if (!active || activeQuery == null) {
            return;
        }
        if (older) {
            int nextIdx = currentIndex + 1;
            if (nextIdx < matchedMessages.size()) {
                currentIndex = nextIdx;
                notifyResults(true, matchedMessages.get(currentIndex));
                return;
            }
            if (isEndReached() || loading) {
                return;
            }
            burstJumpToMatch = true;
            burstTargetNewMatches = 1;
            burstNewMatches = 0;
            burstPagesFetched = 0;
            pendingJumpIndex = matchedMessages.size();
            setLoading(true);
            fetchNextPage();
        } else {
            if (currentIndex <= 0 || matchedMessages.isEmpty()) {
                return;
            }
            currentIndex = Math.min(currentIndex - 1, matchedMessages.size() - 1);
            notifyResults(true, matchedMessages.get(currentIndex));
        }
    }

    public void loadMoreForList() {
        if (!active || activeQuery == null || loading || isEndReached()) {
            return;
        }
        burstJumpToMatch = false;
        burstTargetNewMatches = LIST_TARGET_NEW_MATCHES;
        burstNewMatches = 0;
        burstPagesFetched = 0;
        pendingJumpIndex = -1;
        setLoading(true);
        fetchNextPage();
    }

    public void jumpToIndex(int index) {
        if (!active || index < 0 || index >= matchedMessages.size()) {
            return;
        }
        currentIndex = index;
        notifyResults(true, matchedMessages.get(currentIndex));
    }

    public void removeMessageById(int messageId) {
        if (!active || matchedMessages.isEmpty()) {
            return;
        }
        boolean removed = false;
        for (int i = matchedMessages.size() - 1; i >= 0; i--) {
            MessageObject msg = matchedMessages.get(i);
            if (msg.getId() == messageId) {
                matchedKeys.remove(messageKey(msg.getDialogId(), msg.getId()));
                matchedMessages.remove(i);
                if (currentIndex >= i && currentIndex > 0) {
                    currentIndex--;
                }
                removed = true;
            }
        }
        if (removed) {
            if (matchedMessages.isEmpty()) {
                currentIndex = 0;
            } else if (currentIndex >= matchedMessages.size()) {
                currentIndex = matchedMessages.size() - 1;
            }
            notifyResults(false, null);
        }
    }

    public void reset() {
        cancelRequestOnly();
        active = false;
        activeQuery = null;
        activeServerQuery = "";
        fromUser = null;
        fromChat = null;
        reaction = null;
        matchedMessages.clear();
        matchedKeys.clear();
        currentIndex = 0;
        nextOffsetId = 0;
        primaryEndReached = false;
        mergeEndReached = true;
        queryingMerge = false;
        attemptPagesFetched = 0;
        forceEmptyFilter = false;
        dateToOffsetResolved = false;
        pendingJumpIndex = -1;
        setLoading(false);
    }

    public void destroy() {
        reset();
        listener = null;
    }

    private void cancelRequestOnly() {
        generation++;
        if (reqId != 0) {
            ConnectionsManager.getInstance(currentAccount).cancelRequest(reqId, true);
            reqId = 0;
        }
    }

    private void setLoading(boolean value) {
        if (loading != value) {
            loading = value;
            if (listener != null) {
                listener.onCombinedSearchLoading(loading);
            }
        }
    }

    private void fetchNextPage() {
        final CombinedChatSearchQuery query = activeQuery;
        if (!active || query == null) {
            setLoading(false);
            return;
        }
        if (primaryEndReached && !queryingMerge && mergeDialogId != 0L && !mergeEndReached) {
            queryingMerge = true;
            nextOffsetId = 0;
            dateToOffsetResolved = false;
            attemptPagesFetched = 0;
        }
        if (isEndReached()) {
            finishBurst();
            return;
        }

        final long targetDialogId = queryingMerge ? mergeDialogId : dialogId;
        MessagesController messagesController = MessagesController.getInstance(currentAccount);
        TLRPC.InputPeer peer = messagesController.getInputPeer(targetDialogId);
        if (peer == null) {
            markCurrentPeerEndReached();
            finishBurst();
            return;
        }

        final long selfUserId = UserConfig.getInstance(currentAccount).getClientUserId();
        final boolean isSaved = targetDialogId == selfUserId;

        TLRPC.TL_messages_search req = new TLRPC.TL_messages_search();
        req.peer = peer;
        req.q = activeServerQuery;
        req.filter = forceEmptyFilter
                ? new TLRPC.TL_inputMessagesFilterEmpty()
                : CombinedChatSearchFilter.toMessagesFilter(query.mediaType);
        req.limit = PAGE_SIZE;
        req.offset_id = nextOffsetId;
        if (query.dateFromSec > 0) {
            req.min_date = Math.max(1, query.dateFromSec - 1);
        }
        if (query.dateToSec > 0) {
            req.max_date = query.dateToSec + 1;
        }
        if (fromUser != null) {
            TLRPC.InputPeer fromPeer = MessagesController.getInputPeer(fromUser);
            if (fromPeer != null) {
                req.from_id = fromPeer;
                req.flags |= 1;
            }
        } else if (fromChat != null) {
            TLRPC.InputPeer fromPeer = MessagesController.getInputPeer(fromChat);
            if (fromPeer != null) {
                req.from_id = fromPeer;
                req.flags |= 1;
            }
        }
        if (replyMessageId != 0L) {
            if (isSaved || messagesController.isMonoForum(targetDialogId)) {
                req.saved_peer_id = messagesController.getInputPeer(replyMessageId);
                req.flags |= 4;
            } else {
                req.top_msg_id = (int) replyMessageId;
                req.flags |= 2;
            }
        }
        if (reaction != null) {
            req.saved_reaction.add(reaction.toTLReaction());
            req.flags |= 8;
        }

        final int requestGeneration = generation;
        final int sentOffsetId = req.offset_id;
        final boolean wasQueryingMerge = queryingMerge;
        final String highlightQuery = activeServerQuery;
        final boolean usedFallbackEmpty = forceEmptyFilter;
        final String filterName = req.filter != null ? req.filter.getClass().getSimpleName() : "null";

        if (BuildVars.LOGS_ENABLED) {
            FileLog.d("CombinedSearch req: dialogId=" + targetDialogId
                    + " filter=" + filterName
                    + " fallbackEmpty=" + usedFallbackEmpty
                    + " q=\"" + req.q + "\""
                    + " from_id=" + (req.from_id != null ? req.from_id.getClass().getSimpleName() + "(" + query.fromPeerId + ")" : "null")
                    + " min_date=" + req.min_date
                    + " max_date=" + req.max_date
                    + " offset_id=" + req.offset_id
                    + " limit=" + req.limit);
        }

        reqId = ConnectionsManager.getInstance(currentAccount).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (requestGeneration != generation || !active || activeQuery == null) {
                return;
            }
            reqId = 0;
            burstPagesFetched++;
            attemptPagesFetched++;

            if (error != null || !(response instanceof TLRPC.messages_Messages)) {
                String errText = error != null ? (error.code + ":" + error.text) : "INVALID_RESPONSE";
                if (BuildVars.LOGS_ENABLED) {
                    FileLog.d("CombinedSearch err: dialogId=" + targetDialogId
                            + " filter=" + filterName
                            + " error=" + errText
                            + " attemptPages=" + attemptPagesFetched);
                }
                if (CombinedChatSearchFilter.shouldFallbackToEmptyFilterOnError(true, forceEmptyFilter, activeQuery, attemptPagesFetched)) {
                    if (BuildVars.LOGS_ENABLED) {
                        FileLog.d("CombinedSearch fallback: retrying with TL_inputMessagesFilterEmpty after server error");
                    }
                    forceEmptyFilter = true;
                    nextOffsetId = 0;
                    burstPagesFetched = 0;
                    attemptPagesFetched = 0;
                    dateToOffsetResolved = false;
                    fetchNextPage();
                    return;
                }
                markCurrentPeerEndReached();
                finishBurst();
                if (listener != null) {
                    String displayError = (error != null && error.text != null && !error.text.isEmpty())
                            ? error.text
                            : errText;
                    listener.onCombinedSearchError(displayError);
                }
                return;
            }

            TLRPC.messages_Messages res = (TLRPC.messages_Messages) response;
            MessagesStorage.getInstance(currentAccount).putUsersAndChats(res.users, res.chats, true, true);
            messagesController.putUsers(res.users, false);
            messagesController.putChats(res.chats, false);

            int rawCount = res.messages.size();
            int oldestRawDate = 0;
            int newestRawDate = 0;
            for (int i = 0; i < rawCount; i++) {
                TLRPC.Message message = res.messages.get(i);
                if (message != null && message.date > 0) {
                    if (oldestRawDate == 0 || message.date < oldestRawDate) {
                        oldestRawDate = message.date;
                    }
                    if (newestRawDate == 0 || message.date > newestRawDate) {
                        newestRawDate = message.date;
                    }
                }
            }

            if (CombinedChatSearchFilter.didServerIgnoreMaxDate(newestRawDate, oldestRawDate, rawCount, activeQuery, dateToOffsetResolved)) {
                if (BuildVars.LOGS_ENABLED) {
                    FileLog.d("CombinedSearch dateBypass: server ignored max_date=" + activeQuery.dateToSec
                            + " (rawCount=" + rawCount + " oldest=" + oldestRawDate + " newest=" + newestRawDate
                            + "), resolving offset_id via messages.getHistory");
                }
                resolveDateToOffsetAndRetry(targetDialogId, peer, activeQuery.dateToSec + 1, requestGeneration);
                return;
            }

            int lastRawId = 0;
            int matchedInPage = 0;
            for (int i = 0; i < rawCount; i++) {
                TLRPC.Message message = res.messages.get(i);
                if (message == null) {
                    continue;
                }
                lastRawId = message.id;
                if (message instanceof TLRPC.TL_messageEmpty || message.action instanceof TLRPC.TL_messageActionHistoryClear) {
                    continue;
                }
                MessageObject msgObj = new MessageObject(currentAccount, message, null, null, null, null, null, true, true, 0, false, false, isSaved);
                if (msgObj.hasValidGroupId()) {
                    msgObj.isPrimaryGroupMessage = true;
                }
                if (!highlightQuery.isEmpty()) {
                    msgObj.setQuery(highlightQuery, true);
                }
                if (CombinedChatSearchFilter.matches(msgObj, activeQuery)) {
                    String key = messageKey(msgObj.getDialogId(), msgObj.getId());
                    if (matchedKeys.add(key)) {
                        matchedMessages.add(msgObj);
                        burstNewMatches++;
                        matchedInPage++;
                    }
                }
            }

            if (BuildVars.LOGS_ENABLED) {
                FileLog.d("CombinedSearch res: dialogId=" + targetDialogId
                        + " filter=" + filterName
                        + " rawCount=" + rawCount
                        + " oldestDate=" + oldestRawDate
                        + " newestDate=" + newestRawDate
                        + " matchedInPage=" + matchedInPage
                        + " totalMatched=" + matchedMessages.size()
                        + " lastRawId=" + lastRawId);
            }

            boolean isFullMessagesNotSlice = res instanceof TLRPC.TL_messages_messages;
            boolean pageEndReached = CombinedChatSearchFilter.isPageEndReached(
                    rawCount,
                    PAGE_SIZE,
                    isFullMessagesNotSlice,
                    lastRawId,
                    sentOffsetId
            );
            if (!pageEndReached) {
                nextOffsetId = lastRawId;
            }

            if (CombinedChatSearchFilter.shouldStopScanningOlderMessages(oldestRawDate, activeQuery)) {
                pageEndReached = true;
                if (!wasQueryingMerge) {
                    mergeEndReached = true;
                }
            }

            if (pageEndReached) {
                markCurrentPeerEndReached();
                if (!wasQueryingMerge && mergeDialogId != 0L && !mergeEndReached) {
                    queryingMerge = true;
                    nextOffsetId = 0;
                    dateToOffsetResolved = false;
                    attemptPagesFetched = 0;
                }
            }

            int maxAutoPages = CombinedChatSearchFilter.maxAutoPagesForQuery(activeQuery, forceEmptyFilter);
            boolean fetchAnother = CombinedChatSearchFilter.shouldAutoFetchNextPage(
                    burstNewMatches,
                    burstTargetNewMatches,
                    burstPagesFetched,
                    maxAutoPages,
                    isEndReached(),
                    oldestRawDate,
                    activeQuery
            );

            if (fetchAnother) {
                fetchNextPage();
            } else {
                finishBurst();
            }
        }), ConnectionsManager.RequestFlagFailOnServerErrors);
    }

    private void resolveDateToOffsetAndRetry(long targetDialogId, @NonNull TLRPC.InputPeer peer, int offsetDateSec, int requestGeneration) {
        TLRPC.TL_messages_getHistory historyReq = new TLRPC.TL_messages_getHistory();
        historyReq.peer = peer;
        historyReq.offset_date = offsetDateSec;
        historyReq.limit = 1;
        historyReq.offset_id = 0;
        historyReq.add_offset = 0;
        historyReq.max_id = 0;
        historyReq.min_id = 0;
        historyReq.hash = 0;

        reqId = ConnectionsManager.getInstance(currentAccount).sendRequest(historyReq, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (requestGeneration != generation || !active || activeQuery == null) {
                return;
            }
            reqId = 0;
            dateToOffsetResolved = true;

            if (error == null && response instanceof TLRPC.messages_Messages) {
                TLRPC.messages_Messages res = (TLRPC.messages_Messages) response;
                if (!res.messages.isEmpty() && res.messages.get(0) != null && res.messages.get(0).id > 0) {
                    int anchorId = res.messages.get(0).id;
                    nextOffsetId = anchorId + 1;
                    burstPagesFetched = 0;
                    attemptPagesFetched = 0;
                    if (BuildVars.LOGS_ENABLED) {
                        FileLog.d("CombinedSearch dateBypass resolved: dialogId=" + targetDialogId
                                + " anchorId=" + anchorId
                                + " anchorDate=" + res.messages.get(0).date
                                + " nextOffsetId=" + nextOffsetId);
                    }
                    fetchNextPage();
                    return;
                }
                if (BuildVars.LOGS_ENABLED) {
                    FileLog.d("CombinedSearch dateBypass: no messages at or before offset_date=" + offsetDateSec);
                }
                markCurrentPeerEndReached();
                finishBurst();
                return;
            }

            if (BuildVars.LOGS_ENABLED) {
                String errText = error != null ? (error.code + ":" + error.text) : "INVALID_RESPONSE";
                FileLog.d("CombinedSearch dateBypass err: " + errText + ", falling back to empty filter=" + (!forceEmptyFilter && activeQuery.hasMediaType()));
            }
            if (!forceEmptyFilter && activeQuery.hasMediaType()) {
                forceEmptyFilter = true;
                nextOffsetId = 0;
                burstPagesFetched = 0;
                attemptPagesFetched = 0;
                fetchNextPage();
                return;
            }
            markCurrentPeerEndReached();
            finishBurst();
        }), ConnectionsManager.RequestFlagFailOnServerErrors);
    }

    private void markCurrentPeerEndReached() {
        if (queryingMerge) {
            mergeEndReached = true;
        } else {
            primaryEndReached = true;
        }
    }

    private void finishBurst() {
        setLoading(false);
        MessageObject target = null;
        boolean shouldJump = false;
        if (burstJumpToMatch && pendingJumpIndex >= 0 && pendingJumpIndex < matchedMessages.size()) {
            currentIndex = pendingJumpIndex;
            target = matchedMessages.get(currentIndex);
            shouldJump = true;
        } else if (currentIndex >= matchedMessages.size()) {
            currentIndex = Math.max(0, matchedMessages.size() - 1);
        }
        burstJumpToMatch = false;
        pendingJumpIndex = -1;
        notifyResults(shouldJump, target);
    }

    private void notifyResults(boolean jumpToMessage, @Nullable MessageObject target) {
        if (listener != null) {
            listener.onCombinedSearchResults(
                    jumpToMessage,
                    target,
                    getMask(),
                    matchedMessages.isEmpty() ? 0 : currentIndex,
                    matchedMessages.size(),
                    isEndReached()
            );
        }
    }

    private static String messageKey(long dialogId, int messageId) {
        return dialogId + ":" + messageId;
    }
}
