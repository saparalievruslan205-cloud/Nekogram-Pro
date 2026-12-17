package org.telegram.ui.Components;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.DownloadController;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.Cells.GraySectionCell;
import org.telegram.ui.Cells.SharedAudioCell;
import org.telegram.ui.Cells.SharedDocumentCell;
import org.telegram.ui.FilteredSearchView;
import org.telegram.ui.PhotoViewer;
import org.telegram.ui.PremiumPreviewFragment;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import tw.nekomimi.nekogram.downloads.DownloadQueuePolicy;

@SuppressLint("ViewConstructor")
public class SearchDownloadsContainer extends FrameLayout implements NotificationCenter.NotificationCenterDelegate {

    private final FlickerLoadingView loadingView;
    StickerEmptyView emptyView;
    public final @NonNull RecyclerListView recyclerListView;
    DownloadsAdapter adapter = new DownloadsAdapter();
    private final int currentAccount;

    ArrayList<MessageObject> currentLoadingFiles = new ArrayList<>();
    ArrayList<MessageObject> recentLoadingFiles = new ArrayList<>();

    ArrayList<MessageObject> currentLoadingFilesTmp = new ArrayList<>();
    ArrayList<MessageObject> recentLoadingFilesTmp = new ArrayList<>();

    int rowCount;
    int downloadingFilesHeader = -1;
    int downloadingFilesStartRow = -1;
    int downloadingFilesEndRow = -1;
    int recentFilesHeader = -1;
    int recentFilesStartRow = -1;
    int recentFilesEndRow = -1;

    Activity parentActivity;
    BaseFragment parentFragment;
    private boolean hasCurrentDownload;
    private DownloadQueuePolicy.QueueSummary currentQueueSummary = new DownloadQueuePolicy.QueueSummary(0, 0, 0);
    private List<DownloadQueuePolicy.ItemState> currentItemStates = new ArrayList<>();
    private final HashMap<String, SpeedSample> speedSamples = new HashMap<>();
    private ItemOptions currentItemOptions;

    private static final long SPEED_SAMPLE_MIN_INTERVAL_MS = 500L;
    private static final long PROGRESS_BIND_THROTTLE_MS = 350L;

    private static final class SpeedSample {
        long lastBytes;
        long lastSampleTimeMs;
        long speedBytesPerSec;
        long lastUiUpdateTimeMs;
    }

    FilteredSearchView.UiCallback uiCallback;
    private final FilteredSearchView.MessageHashId messageHashIdTmp = new FilteredSearchView.MessageHashId(0, 0);
    String searchQuery;
    String lastQueryString;
    Runnable lastSearchRunnable;
    RecyclerItemsEnterAnimator itemsEnterAnimator;

    boolean checkingFilesExist;

    public SearchDownloadsContainer(BaseFragment fragment, int currentAccount) {
        super(fragment.getParentActivity());
        this.parentFragment = fragment;
        this.parentActivity = fragment.getParentActivity();
        this.currentAccount = currentAccount;
        recyclerListView = new RecyclerListView(getContext()) {
            @Override
            protected void onLayout(boolean changed, int l, int t, int r, int b) {
                super.onLayout(changed, l, t, r, b);
                checkItemsFloodWait();
            }
        };
        ItemTouchHelper itemTouchHelper = new ItemTouchHelper(new TouchHelperCallback());
        itemTouchHelper.attachToRecyclerView(recyclerListView);
        addView(recyclerListView);
        recyclerListView.setLayoutManager(new LinearLayoutManager(fragment.getParentActivity()) {
            @Override
            public boolean supportsPredictiveItemAnimations() {
                return true;
            }
        });
        recyclerListView.setAdapter(adapter);
        recyclerListView.setOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    AndroidUtilities.hideKeyboard(parentActivity.getCurrentFocus());
                }
                checkItemsFloodWait();
            }
        });
        DefaultItemAnimator defaultItemAnimator = new DefaultItemAnimator();
        defaultItemAnimator.setDelayAnimations(false);
        defaultItemAnimator.setSupportsChangeAnimations(false);
        recyclerListView.setItemAnimator(defaultItemAnimator);

        recyclerListView.setOnItemClickListener((view, position) -> {
            MessageObject messageObject = adapter.getMessage(position);
            if (messageObject == null) {
                return;
            }
            if (uiCallback.actionModeShowing()) {
                uiCallback.toggleItemSelection(messageObject, view, 0);

                messageHashIdTmp.set(messageObject.getId(), messageObject.getDialogId());
                adapter.notifyItemChanged(position);
                if (!uiCallback.actionModeShowing()) {
                    adapter.notifyItemRangeChanged(0, adapter.getItemCount());
                }
                return;
            }

            if (view instanceof Cell) {
                SharedDocumentCell cell = ((Cell) view).sharedDocumentCell;
                MessageObject message = cell.getMessage();
                TLRPC.Document document = message.getDocument();
                if (cell.isLoaded()) {
                    if (message.isRoundVideo() || message.isVoice()) {
                        MediaController.getInstance().playMessage(message);
                        return;
                    }
                    boolean openInPhotoViewer = message.canPreviewDocument();
                    if (!openInPhotoViewer) {
                        boolean noforwards = message.messageOwner != null && message.messageOwner.noforwards;
                        TLRPC.Chat chatTo = messageObject.messageOwner.peer_id.channel_id != 0 ? MessagesController.getInstance(UserConfig.selectedAccount).getChat(messageObject.messageOwner.peer_id.channel_id) : null;
                        if (chatTo == null) {
                            chatTo = messageObject.messageOwner.peer_id.chat_id != 0 ? MessagesController.getInstance(UserConfig.selectedAccount).getChat(messageObject.messageOwner.peer_id.chat_id) : null;
                        }
                        if (chatTo != null) {
                            noforwards = chatTo.noforwards;
                        }
                        openInPhotoViewer = openInPhotoViewer || noforwards;
                    }
                    if (openInPhotoViewer) {
                        PhotoViewer.getInstance().setParentActivity(parentFragment);

                        ArrayList<MessageObject> documents = new ArrayList<>();
                        documents.add(message);
                        PhotoViewer.getInstance().setParentActivity(parentFragment);
                        PhotoViewer.getInstance().openPhoto(documents, 0, 0, 0, 0, new PhotoViewer.EmptyPhotoViewerProvider());
                        return;
                    }
                    AndroidUtilities.openDocument(message, parentActivity, parentFragment);
                } else if (!cell.isLoading()) {
                    DownloadController.getInstance(currentAccount).resumeDownload(messageObject);
                    cell.updateFileExistIcon(true);
                } else {
                    DownloadController.getInstance(currentAccount).pauseDownload(messageObject);
                    cell.updateFileExistIcon(true);
                }
                update(true);
            }
            if (view instanceof AudioCell) {
                AudioCell audioCell = (AudioCell) view;
                boolean inQueue = position >= downloadingFilesStartRow && position < downloadingFilesEndRow;
                if (inQueue && !messageObject.mediaExists && !messageObject.attachPathExists) {
                    DownloadController controller = DownloadController.getInstance(currentAccount);
                    boolean isLoading = FileLoader.getInstance(currentAccount).isLoadingFile(messageObject.getFileName());
                    if (controller.isDownloadPaused(messageObject) || !isLoading) {
                        controller.resumeDownload(messageObject);
                    } else {
                        controller.pauseDownload(messageObject);
                    }
                    update(true);
                } else {
                    audioCell.sharedAudioCell.didPressedButton();
                }
            }
        });
        recyclerListView.setOnItemLongClickListener((view, position) -> {
            MessageObject messageObject = adapter.getMessage(position);
            if (messageObject != null) {
                if (!uiCallback.actionModeShowing()) {
                    uiCallback.showActionMode();
                    adapter.notifyItemRangeChanged(0, adapter.getItemCount());
                }
                if (uiCallback.actionModeShowing()) {
                    uiCallback.toggleItemSelection(messageObject, view, 0);
                    if (!uiCallback.actionModeShowing()) {
                        adapter.notifyItemRangeChanged(0, adapter.getItemCount());
                    }
                    messageHashIdTmp.set(messageObject.getId(), messageObject.getDialogId());
                }
                return true;
            }
            return false;
        });
        itemsEnterAnimator = new RecyclerItemsEnterAnimator(recyclerListView, true);


        addView(loadingView = new FlickerLoadingView(getContext()));
        loadingView.setUseHeaderOffset(true);
        loadingView.setViewType(FlickerLoadingView.FILES_TYPE);
        loadingView.setVisibility(View.GONE);
        emptyView = new StickerEmptyView(getContext(), loadingView, StickerEmptyView.STICKER_TYPE_SEARCH);
        addView(emptyView);
        recyclerListView.setEmptyView(emptyView);

        FileLoader.getInstance(currentAccount).getCurrentLoadingFiles(currentLoadingFiles);
    }

    public void setPagesPaddings(int top, int bottom) {
        setPagesPaddings(top, bottom, false);
    }

    public void setPagesPaddings(int top, int bottom, boolean doNotRequestLayout) {
        setClipToPadding(false);
        ignoreRequestLayout = doNotRequestLayout;

        setPadding(0, top, 0, bottom);
        recyclerListView.setPadding(0, top, 0, bottom, doNotRequestLayout);

        MarginLayoutParams lp = null;
        lp = (MarginLayoutParams) recyclerListView.getLayoutParams();
        lp.topMargin = -top;
        lp.bottomMargin = -bottom;

        ignoreRequestLayout = false;
    }

    private boolean ignoreRequestLayout;

    @Override
    public void requestLayout() {
        if (ignoreRequestLayout) {
            return;
        }
        super.requestLayout();
    }

    private void checkFilesExist() {
        if (checkingFilesExist) {
            return;
        }
        checkingFilesExist = true;
        Utilities.searchQueue.postRunnable(() -> {
            ArrayList<MessageObject> currentLoadingFiles = new ArrayList<>();
            ArrayList<MessageObject> recentLoadingFiles = new ArrayList<>();

            ArrayList<MessageObject> moveToRecent = new ArrayList<>();
            ArrayList<MessageObject> removeFromRecent = new ArrayList<>();

            FileLoader.getInstance(currentAccount).getCurrentLoadingFiles(currentLoadingFiles);
            FileLoader.getInstance(currentAccount).getRecentLoadingFiles(recentLoadingFiles);

            for (int i = 0; i < currentLoadingFiles.size(); i++) {
                if (FileLoader.getInstance(currentAccount).getPathToMessage(currentLoadingFiles.get(i).messageOwner).exists()) {
                    moveToRecent.add(currentLoadingFiles.get(i));
                }
            }

            for (int i = 0; i < recentLoadingFiles.size(); i++) {
                if (!FileLoader.getInstance(currentAccount).getPathToMessage(recentLoadingFiles.get(i).messageOwner).exists()) {
                    removeFromRecent.add(recentLoadingFiles.get(i));
                }
            }

            AndroidUtilities.runOnUIThread(() -> {
                for (int i = 0; i < moveToRecent.size(); i++) {
                    DownloadController.getInstance(currentAccount).onDownloadComplete(moveToRecent.get(i));
                }
                if (!removeFromRecent.isEmpty()) {
                    DownloadController.getInstance(currentAccount).deleteRecentFiles(removeFromRecent);
                }
                checkingFilesExist = false;
                update(true);
            });
        });
    }

    public void update(boolean animated) {
        adapter.notifyItemRangeChanged(0, adapter.getItemCount());
        if (TextUtils.isEmpty(searchQuery) || isEmptyDownloads()) {
            if (rowCount == 0) {
                itemsEnterAnimator.showItemsAnimated(0);
            }
            if (checkingFilesExist) {
                currentLoadingFilesTmp.clear();
                recentLoadingFilesTmp.clear();
            }
            FileLoader.getInstance(currentAccount).getCurrentLoadingFiles(currentLoadingFilesTmp);
            FileLoader.getInstance(currentAccount).getRecentLoadingFiles(recentLoadingFilesTmp);

            for (int i = 0; i < currentLoadingFiles.size(); i++) {
                currentLoadingFiles.get(i).setQuery(null);
            }
            for (int i = 0; i < recentLoadingFiles.size(); i++) {
                recentLoadingFiles.get(i).setQuery(null);
            }

            lastQueryString = null;
            updateListInternal(animated, currentLoadingFilesTmp, recentLoadingFilesTmp);
            if (rowCount == 0) {
                emptyView.showProgress(false, false);
                emptyView.title.setText(LocaleController.getString(R.string.SearchEmptyViewDownloads));
                emptyView.subtitle.setVisibility(View.GONE);
            }
            emptyView.setStickerType(9);
        } else {
            emptyView.setStickerType(1);
            ArrayList<MessageObject> currentLoadingFilesTmp = new ArrayList<>();
            ArrayList<MessageObject> recentLoadingFilesTmp = new ArrayList<>();

            FileLoader.getInstance(currentAccount).getCurrentLoadingFiles(currentLoadingFilesTmp);
            FileLoader.getInstance(currentAccount).getRecentLoadingFiles(recentLoadingFilesTmp);

            String q = searchQuery.toLowerCase();
            final boolean sameQuery = q.equals(lastQueryString);

            lastQueryString = q;
            Utilities.searchQueue.cancelRunnable(lastSearchRunnable);
            Utilities.searchQueue.postRunnable(lastSearchRunnable = () -> {
                ArrayList<MessageObject> currentLoadingFilesRes = new ArrayList<>();
                ArrayList<MessageObject> recentLoadingFilesRes = new ArrayList<>();
                for (int i = 0; i < currentLoadingFilesTmp.size(); i++) {
                    final String filename = FileLoader.getDocumentFileName(currentLoadingFilesTmp.get(i).getDocument());
                    if (filename != null && filename.toLowerCase().contains(q)) {
                        final MessageObject messageObject = new MessageObject(currentAccount, currentLoadingFilesTmp.get(i).messageOwner, false, false);
                        messageObject.mediaExists = currentLoadingFilesTmp.get(i).mediaExists;
                        messageObject.setQuery(searchQuery);
                        currentLoadingFilesRes.add(messageObject);
                    }
                }

                for (int i = 0; i < recentLoadingFilesTmp.size(); i++) {
                    final String documentName = FileLoader.getDocumentFileName(recentLoadingFilesTmp.get(i).getDocument());
                    if (documentName != null && documentName.toLowerCase().contains(q)) {
                        final MessageObject messageObject = new MessageObject(currentAccount, recentLoadingFilesTmp.get(i).messageOwner, false, false);
                        messageObject.mediaExists = recentLoadingFilesTmp.get(i).mediaExists;
                        messageObject.setQuery(searchQuery);
                        recentLoadingFilesRes.add(messageObject);
                    }
                }
                AndroidUtilities.runOnUIThread(() -> {
                    if (q.equals(lastQueryString)) {
                        if (rowCount == 0) {
                            itemsEnterAnimator.showItemsAnimated(0);
                        }
                        updateListInternal(true, currentLoadingFilesRes, recentLoadingFilesRes);
                        if (rowCount == 0) {
                            emptyView.showProgress(false, true);

                            emptyView.title.setText(LocaleController.getString(R.string.SearchEmptyViewTitle2));
                            emptyView.subtitle.setVisibility(View.VISIBLE);
                            emptyView.subtitle.setText(LocaleController.getString(R.string.SearchEmptyViewFilteredSubtitle2));
                        }
                    }
                });

            }, sameQuery ? 0 : 300);

            this.recentLoadingFilesTmp.clear();
            this.currentLoadingFilesTmp.clear();
            if (!sameQuery) {
                emptyView.showProgress(true, true);
                updateListInternal(animated, this.currentLoadingFilesTmp, this.recentLoadingFilesTmp);
            }
        }
    }

    private boolean isEmptyDownloads() {
        return DownloadController.getInstance(currentAccount).downloadingFiles.isEmpty() && DownloadController.getInstance(currentAccount).recentDownloadingFiles.isEmpty();
    }

    private void updateListInternal(boolean animated, ArrayList<MessageObject> currentLoadingFilesTmp, ArrayList<MessageObject> recentLoadingFilesTmp) {
        if (animated) {
            int oldDownloadingFilesHeader = downloadingFilesHeader;
            int oldDownloadingFilesStartRow = downloadingFilesStartRow;
            int oldDownloadingFilesEndRow = downloadingFilesEndRow;

            int oldRecentFilesHeader = recentFilesHeader;
            int oldRecentFilesStartRow = recentFilesStartRow;
            int oldRecentFilesEndRow = recentFilesEndRow;

            int oldRowCount = rowCount;

            ArrayList<MessageObject> oldDownloadingLoadingFiles = new ArrayList<>(currentLoadingFiles);
            ArrayList<MessageObject> oldRecentLoadingFiles = new ArrayList<>(recentLoadingFiles);

            updateRows(currentLoadingFilesTmp, recentLoadingFilesTmp);
            DiffUtil.calculateDiff(new DiffUtil.Callback() {
                @Override
                public int getOldListSize() {
                    return oldRowCount;
                }

                @Override
                public int getNewListSize() {
                    return rowCount;
                }

                @Override
                public boolean areItemsTheSame(int oldItemPosition, int newItemPosition) {
                    if (oldItemPosition >= 0 && newItemPosition >= 0) {
                        if (oldItemPosition == oldDownloadingFilesHeader && newItemPosition == downloadingFilesHeader) {
                            return true;
                        }
                        if (oldItemPosition == oldRecentFilesHeader && newItemPosition == recentFilesHeader) {
                            return true;
                        }
                    }
                    MessageObject oldItem = null;
                    MessageObject newItem = null;

                    if (oldItemPosition >= oldDownloadingFilesStartRow && oldItemPosition < oldDownloadingFilesEndRow) {
                        oldItem = oldDownloadingLoadingFiles.get(oldItemPosition - oldDownloadingFilesStartRow);
                    } else if (oldItemPosition >= oldRecentFilesStartRow && oldItemPosition < oldRecentFilesEndRow) {
                        oldItem = oldRecentLoadingFiles.get(oldItemPosition - oldRecentFilesStartRow);
                    }

                    if (newItemPosition >= downloadingFilesStartRow && newItemPosition < downloadingFilesEndRow) {
                        newItem = currentLoadingFiles.get(newItemPosition - downloadingFilesStartRow);
                    } else if (newItemPosition >= recentFilesStartRow && newItemPosition < recentFilesEndRow) {
                        newItem = recentLoadingFiles.get(newItemPosition - recentFilesStartRow);
                    }
                    if (newItem != null && oldItem != null && newItem.getDocument() != null && oldItem.getDocument() != null) {
                        return newItem.getDocument().id == oldItem.getDocument().id;
                    }
                    return false;
                }

                @Override
                public boolean areContentsTheSame(int oldItemPosition, int newItemPosition) {
                    return areItemsTheSame(oldItemPosition, newItemPosition);
                }
            }).dispatchUpdatesTo(adapter);
            for (int i = 0; i < recyclerListView.getChildCount(); i++) {
                View child = recyclerListView.getChildAt(i);
                int p = recyclerListView.getChildAdapterPosition(child);
                if (p >= 0) {
                    RecyclerView.ViewHolder holder = recyclerListView.getChildViewHolder(child);
                    if (holder == null || holder.shouldIgnore()) {
                        continue;
                    }
                    if (child instanceof GraySectionCell || child instanceof QueueHeaderCell) {
                        adapter.onBindViewHolder(holder, p);
                    } else if (child instanceof Cell) {
                        Cell cell = (Cell) child;
                        cell.sharedDocumentCell.updateFileExistIcon(true);
                        MessageObject msg = cell.sharedDocumentCell.getMessage();
                        if (msg != null) {
                            messageHashIdTmp.set(msg.getId(), msg.getDialogId());
                            cell.sharedDocumentCell.setChecked(uiCallback.isSelected(messageHashIdTmp), true);
                            boolean inQueue = p >= downloadingFilesStartRow && p < downloadingFilesEndRow;
                            boolean showReorder = uiCallback.actionModeShowing() && inQueue;
                            cell.sharedDocumentCell.showReorderIcon(showReorder, true);
                            bindQueueMetadata(cell, msg, inQueue ? p - downloadingFilesStartRow : -1, inQueue, showReorder);
                        }
                    } else if (child instanceof AudioCell) {
                        AudioCell audioCell = (AudioCell) child;
                        MessageObject msg = audioCell.sharedAudioCell.getMessage();
                        if (msg != null) {
                            messageHashIdTmp.set(msg.getId(), msg.getDialogId());
                            audioCell.sharedAudioCell.setChecked(uiCallback.isSelected(messageHashIdTmp), true);
                            boolean inQueue = p >= downloadingFilesStartRow && p < downloadingFilesEndRow;
                            boolean showReorder = uiCallback.actionModeShowing() && inQueue;
                            audioCell.sharedAudioCell.showReorderIcon(showReorder, true);
                            bindQueueMetadata(audioCell, msg, inQueue ? p - downloadingFilesStartRow : -1, inQueue, showReorder);
                        }
                    }
                }
            }
        } else {
            updateRows(currentLoadingFilesTmp, recentLoadingFilesTmp);
            adapter.notifyDataSetChanged();
        }
    }

    private void updateRows(ArrayList<MessageObject> currentLoadingFilesTmp, ArrayList<MessageObject> recentLoadingFilesTmp) {
        currentLoadingFiles.clear();
        for (MessageObject object : currentLoadingFilesTmp) {
            if (!object.isRoundVideo() && !object.isVoice()) {
                currentLoadingFiles.add(object);
            }
        }

        recentLoadingFiles.clear();
        for (MessageObject object : recentLoadingFilesTmp) {
            if (!object.isRoundVideo() && !object.isVoice()) {
                recentLoadingFiles.add(object);
            }
        }

        rowCount = 0;
        downloadingFilesHeader = -1;
        downloadingFilesStartRow = -1;
        downloadingFilesEndRow = -1;
        recentFilesHeader = -1;
        recentFilesStartRow = -1;
        recentFilesEndRow = -1;
        hasCurrentDownload = false;

        if (!currentLoadingFiles.isEmpty()) {
            downloadingFilesHeader = rowCount++;
            downloadingFilesStartRow = rowCount;
            rowCount += currentLoadingFiles.size();
            downloadingFilesEndRow = rowCount;

            refreshQueueStateSnapshot();
        } else {
            currentItemStates = new ArrayList<>();
            currentQueueSummary = new DownloadQueuePolicy.QueueSummary(0, 0, 0);
            speedSamples.clear();
        }
        if (!recentLoadingFiles.isEmpty()) {
            recentFilesHeader = rowCount++;
            recentFilesStartRow = rowCount;
            rowCount += recentLoadingFiles.size();
            recentFilesEndRow = rowCount;

        }
    }

    private void refreshQueueStateSnapshot() {
        DownloadController controller = DownloadController.getInstance(currentAccount);
        FileLoader fileLoader = FileLoader.getInstance(currentAccount);
        currentItemStates = controller.classifyDownloadItems(currentLoadingFiles);
        currentQueueSummary = DownloadQueuePolicy.summarizeStates(currentItemStates);
        boolean anyLoading = currentQueueSummary.activeCount > 0;
        if (!anyLoading && currentQueueSummary.queuedCount > 0) {
            for (int i = 0; i < currentLoadingFiles.size(); i++) {
                MessageObject msg = currentLoadingFiles.get(i);
                if (msg != null && fileLoader.isLoadingFile(msg.getFileName())) {
                    anyLoading = true;
                    break;
                }
            }
        }
        hasCurrentDownload = anyLoading;
    }

    private String formatQueueHeaderSummary(DownloadQueuePolicy.QueueSummary summary) {
        if (summary == null || summary.isEmpty()) {
            return LocaleController.getString(R.string.Downloading);
        }
        if (summary.allPaused) {
            return LocaleController.formatString(R.string.ProDownloadQueueHeaderPaused, summary.pausedCount);
        }
        if (summary.activeCount > 0 && summary.queuedCount > 0 && summary.pausedCount > 0) {
            return LocaleController.formatString(R.string.ProDownloadQueueHeaderAll, summary.activeCount, summary.queuedCount, summary.pausedCount);
        }
        if (summary.activeCount > 0 && summary.queuedCount > 0) {
            return LocaleController.formatString(R.string.ProDownloadQueueHeaderActiveQueued, summary.activeCount, summary.queuedCount);
        }
        if (summary.activeCount > 0 && summary.pausedCount > 0) {
            return LocaleController.formatString(R.string.ProDownloadQueueHeaderActivePaused, summary.activeCount, summary.pausedCount);
        }
        if (summary.activeCount > 0) {
            return LocaleController.formatString(R.string.ProDownloadQueueHeaderActive, summary.activeCount);
        }
        if (summary.queuedCount > 0 && summary.pausedCount > 0) {
            return LocaleController.formatString(R.string.ProDownloadQueueHeaderQueuedPaused, summary.queuedCount, summary.pausedCount);
        }
        return LocaleController.formatString(R.string.ProDownloadQueueHeaderQueued, summary.queuedCount);
    }

    private String formatQueueItemStatus(MessageObject messageObject, DownloadQueuePolicy.ItemState state, int queuePositionOneBased) {
        String fileName = messageObject != null ? messageObject.getFileName() : null;
        long[] progressSizes = fileName != null ? ImageLoader.getInstance().getFileProgressSizes(fileName) : null;
        long downloaded = progressSizes != null && progressSizes.length >= 2 ? progressSizes[0] : 0L;
        long total = progressSizes != null && progressSizes.length >= 2 ? progressSizes[1] : 0L;
        if (total <= 0L && messageObject != null && messageObject.getDocument() != null) {
            total = messageObject.getDocument().size;
        }
        int percent = DownloadQueuePolicy.computeProgressPercent(downloaded, total);

        if (state == DownloadQueuePolicy.ItemState.ACTIVE) {
            SpeedSample sample = fileName != null ? speedSamples.get(fileName) : null;
            long speed = sample != null ? sample.speedBytesPerSec : 0L;
            if (speed > 0L && total > 0L) {
                String speedText = LocaleController.formatString(R.string.ProDownloadQueueSpeed, AndroidUtilities.formatFileSize(speed));
                return LocaleController.formatString(R.string.ProDownloadQueueStatusDownloadingSpeed, percent, speedText);
            }
            if (downloaded > 0L && total > 0L) {
                return LocaleController.formatString(R.string.ProDownloadQueueStatusDownloadingProgress, percent);
            }
            return LocaleController.getString(R.string.ProDownloadQueueStatusDownloading);
        }
        if (state == DownloadQueuePolicy.ItemState.QUEUED) {
            if (queuePositionOneBased > 0) {
                return LocaleController.formatString(R.string.ProDownloadQueueStatusQueuedPosition, queuePositionOneBased);
            }
            return LocaleController.getString(R.string.ProDownloadQueueStatusQueued);
        }
        if (downloaded > 0L && total > 0L && percent > 0 && percent < 100) {
            return LocaleController.formatString(R.string.ProDownloadQueueStatusPausedProgress, percent);
        }
        return LocaleController.getString(R.string.ProDownloadQueueStatusPaused);
    }

    private void bindQueueMetadata(QueueRowView rowView, MessageObject messageObject, int listIndex, boolean inQueue, boolean hideMenu) {
        if (!inQueue || messageObject == null) {
            rowView.bindQueueState(false, null, DownloadQueuePolicy.ItemState.PAUSED, false, false, null);
            return;
        }
        DownloadQueuePolicy.ItemState state = listIndex >= 0 && listIndex < currentItemStates.size()
                ? currentItemStates.get(listIndex)
                : DownloadController.getInstance(currentAccount).getDownloadItemState(messageObject);
        int controllerIndex = DownloadController.getInstance(currentAccount).getDownloadQueueIndex(messageObject);
        int positionOneBased = controllerIndex >= 0 ? controllerIndex + 1 : (listIndex >= 0 ? listIndex + 1 : -1);
        String statusText = formatQueueItemStatus(messageObject, state, positionOneBased);
        boolean showMenu = !hideMenu;
        boolean needDivider = listIndex < currentLoadingFiles.size() - 1;
        rowView.bindQueueState(true, statusText, state, showMenu, needDivider, anchor -> showQueueItemMenu(anchor, messageObject));
    }

    private void showQueueItemMenu(View anchorView, MessageObject messageObject) {
        if (parentFragment == null || anchorView == null || messageObject == null || !isAttachedToWindow()) {
            return;
        }
        dismissCurrentItemOptions();
        DownloadController controller = DownloadController.getInstance(currentAccount);
        int queueIndex = controller.getDownloadQueueIndex(messageObject);
        boolean canPrioritize = queueIndex > 0;
        boolean paused = controller.isDownloadPaused(messageObject);
        boolean canResume = paused || !FileLoader.getInstance(currentAccount).isLoadingFile(messageObject.getFileName());

        ItemOptions options = ItemOptions.makeOptions(parentFragment, anchorView);
        options.addIf(
                canPrioritize,
                R.drawable.msg_go_up,
                LocaleController.getString(R.string.ProDownloadQueueDownloadFirst),
                () -> {
                    controller.prioritizeDownload(messageObject);
                    update(true);
                }
        );
        options.add(
                canResume ? R.drawable.msg_round_play_m : R.drawable.msg_round_pause_m,
                LocaleController.getString(canResume ? R.string.ProDownloadQueueResume : R.string.ProDownloadQueuePause),
                () -> {
                    if (canResume) {
                        controller.resumeDownload(messageObject);
                    } else {
                        controller.pauseDownload(messageObject);
                    }
                    update(true);
                }
        );
        options.addIf(
                uiCallback != null,
                R.drawable.msg_message,
                LocaleController.getString(R.string.ProDownloadQueueGoToMessage),
                () -> {
                    if (uiCallback != null) {
                        uiCallback.goToMessage(messageObject);
                    }
                }
        );
        options.add(
                R.drawable.msg_delete,
                LocaleController.getString(R.string.ProDownloadQueueCancelRemove),
                true,
                () -> {
                    controller.cancelAndRemoveDownload(messageObject);
                    update(true);
                }
        );
        options.setGravity(LocaleController.isRTL ? Gravity.LEFT : Gravity.RIGHT);
        options.setOnDismiss(() -> {
            if (currentItemOptions == options) {
                currentItemOptions = null;
            }
        });
        currentItemOptions = options;
        options.show();
    }

    private void dismissCurrentItemOptions() {
        if (currentItemOptions != null) {
            currentItemOptions.dismiss();
            currentItemOptions = null;
        }
    }

    private void handleFileProgressUpdate(String fileName, long loadedSize, long totalSize) {
        if (TextUtils.isEmpty(fileName) || currentLoadingFiles.isEmpty() || !isAttachedToWindow()) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        SpeedSample sample = speedSamples.get(fileName);
        if (sample == null) {
            sample = new SpeedSample();
            sample.lastBytes = loadedSize;
            sample.lastSampleTimeMs = now;
            speedSamples.put(fileName, sample);
        } else {
            long dt = now - sample.lastSampleTimeMs;
            if (loadedSize < sample.lastBytes) {
                sample.lastBytes = loadedSize;
                sample.lastSampleTimeMs = now;
                sample.speedBytesPerSec = 0L;
            } else if (dt >= SPEED_SAMPLE_MIN_INTERVAL_MS) {
                long instantSpeed = DownloadQueuePolicy.computeSpeedBytesPerSec(sample.lastBytes, sample.lastSampleTimeMs, loadedSize, now);
                sample.speedBytesPerSec = sample.speedBytesPerSec > 0L
                        ? (sample.speedBytesPerSec * 2L + instantSpeed) / 3L
                        : instantSpeed;
                sample.lastBytes = loadedSize;
                sample.lastSampleTimeMs = now;
            }
        }
        if (now - sample.lastUiUpdateTimeMs < PROGRESS_BIND_THROTTLE_MS && loadedSize < totalSize) {
            return;
        }
        sample.lastUiUpdateTimeMs = now;

        DownloadQueuePolicy.QueueSummary previousSummary = currentQueueSummary;
        refreshQueueStateSnapshot();
        boolean summaryChanged = !previousSummary.equals(currentQueueSummary);

        for (int i = 0; i < recyclerListView.getChildCount(); i++) {
            View child = recyclerListView.getChildAt(i);
            int p = recyclerListView.getChildAdapterPosition(child);
            if (summaryChanged && child instanceof QueueHeaderCell && p == downloadingFilesHeader) {
                ((QueueHeaderCell) child).bind(
                        formatQueueHeaderSummary(currentQueueSummary),
                        hasCurrentDownload ? LocaleController.getString(R.string.PauseAll) : LocaleController.getString(R.string.ResumeAll),
                        hasCurrentDownload
                );
            } else if (p >= downloadingFilesStartRow && p < downloadingFilesEndRow && child instanceof QueueRowView) {
                int listIndex = p - downloadingFilesStartRow;
                if (listIndex >= 0 && listIndex < currentLoadingFiles.size()) {
                    MessageObject msg = currentLoadingFiles.get(listIndex);
                    if (msg != null && fileName.equals(msg.getFileName())) {
                        boolean showReorder = uiCallback != null && uiCallback.actionModeShowing();
                        bindQueueMetadata((QueueRowView) child, msg, listIndex, true, showReorder);
                    }
                }
            }
        }
    }

    public void search(String query) {
        searchQuery = query;
        update(false);
    }

    private class DownloadsAdapter extends RecyclerListView.SelectionAdapter {

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view;
            if (viewType == 0) {
                view = new GraySectionCell(parent.getContext());
            } else if (viewType == 3) {
                QueueHeaderCell headerCell = new QueueHeaderCell(parent.getContext());
                headerCell.setActionClickListener(v -> {
                    DownloadController controller = DownloadController.getInstance(currentAccount);
                    if (hasCurrentDownload) {
                        controller.pauseAllDownloads();
                    } else {
                        controller.resumeAllDownloads();
                    }
                    update(true);
                });
                view = headerCell;
            } else if (viewType == 1) {
                view = new Cell(parent.getContext());
            } else {
                view = new AudioCell(parent.getContext());
            }
            view.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return new RecyclerListView.Holder(view);

        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            int type = holder.getItemViewType();
            if (type == 3) {
                QueueHeaderCell headerCell = (QueueHeaderCell) holder.itemView;
                headerCell.bind(
                        formatQueueHeaderSummary(currentQueueSummary),
                        hasCurrentDownload ? LocaleController.getString(R.string.PauseAll) : LocaleController.getString(R.string.ResumeAll),
                        hasCurrentDownload
                );
            } else if (type == 0) {
                GraySectionCell graySectionCell = (GraySectionCell) holder.itemView;
                if (position == recentFilesHeader) {
                    graySectionCell.setText(LocaleController.getString(R.string.RecentlyDownloaded), LocaleController.getString(R.string.Settings),
                            view -> DownloadsInfoBottomSheet.show(parentActivity, parentFragment)
                    );
                }
            } else {
                MessageObject messageObject = getMessage(position);
                if (messageObject != null) {
                    boolean inQueue = position >= downloadingFilesStartRow && position < downloadingFilesEndRow;
                    int listIndex = inQueue ? position - downloadingFilesStartRow : -1;
                    boolean showReorder = uiCallback.actionModeShowing() && inQueue;
                    if (type == 1) {
                        Cell view = (Cell) holder.itemView;
                        ThemeBind.backgroundColor(view, Theme.key_windowBackgroundWhite);
                        int oldId = view.sharedDocumentCell.getMessage() == null ? 0 : view.sharedDocumentCell.getMessage().getId();
                        view.sharedDocumentCell.setDocument(messageObject, !inQueue);
                        messageHashIdTmp.set(view.sharedDocumentCell.getMessage().getId(), view.sharedDocumentCell.getMessage().getDialogId());
                        view.sharedDocumentCell.setChecked(uiCallback.isSelected(messageHashIdTmp), oldId == messageObject.getId());
                        view.sharedDocumentCell.showReorderIcon(showReorder, oldId == messageObject.getId());
                        bindQueueMetadata(view, messageObject, listIndex, inQueue, showReorder);
                    } else if (type == 2) {
                        AudioCell view = (AudioCell) holder.itemView;
                        ThemeBind.backgroundColor(view, Theme.key_windowBackgroundWhite);
                        SharedAudioCell sharedAudioCell = view.sharedAudioCell;
                        int oldId = sharedAudioCell.getMessage() == null ? 0 : sharedAudioCell.getMessage().getId();
                        sharedAudioCell.setMessageObject(messageObject, !inQueue);
                        messageHashIdTmp.set(sharedAudioCell.getMessage().getId(), sharedAudioCell.getMessage().getDialogId());
                        sharedAudioCell.setChecked(uiCallback.isSelected(messageHashIdTmp), oldId == messageObject.getId());
                        sharedAudioCell.showReorderIcon(showReorder, oldId == messageObject.getId());
                        bindQueueMetadata(view, messageObject, listIndex, inQueue, showReorder);
                    }
                }
            }
        }

        @Override
        public int getItemViewType(int position) {
            if (position == downloadingFilesHeader) {
                return 3;
            }
            if (position == recentFilesHeader) {
                return 0;
            }
            MessageObject messageObject = getMessage(position);
            if (messageObject == null) {
                return 1;
            }
            if (messageObject.isMusic()) {
                return 2;
            }
            return 1;
        }

        private MessageObject getMessage(int position) {
            if (position >= downloadingFilesStartRow && position < downloadingFilesEndRow) {;
                return currentLoadingFiles.get(position - downloadingFilesStartRow);
            } else if (position >= recentFilesStartRow && position < recentFilesEndRow) {
                return recentLoadingFiles.get(position - recentFilesStartRow);
            }
            return null;
        }

        @Override
        public int getItemCount() {
            return rowCount;
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            return holder.getItemViewType() == 1 || holder.getItemViewType() == 2;
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        NotificationCenter.getInstance(currentAccount).addWeakObserver(this, NotificationCenter.onDownloadingFilesChanged);
        NotificationCenter.getInstance(currentAccount).addWeakObserver(this, NotificationCenter.fileLoadProgressChanged);
        NotificationCenter.getInstance(currentAccount).addWeakObserver(this, NotificationCenter.premiumFloodWaitReceived);
        if (getVisibility() == View.VISIBLE) {
            DownloadController.getInstance(currentAccount).clearUnviewedDownloads();
        }
        checkFilesExist();
        update(false);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        NotificationCenter.getInstance(currentAccount).removeObserver(this, NotificationCenter.onDownloadingFilesChanged);
        NotificationCenter.getInstance(currentAccount).removeObserver(this, NotificationCenter.fileLoadProgressChanged);
        NotificationCenter.getInstance(currentAccount).removeObserver(this, NotificationCenter.premiumFloodWaitReceived);
        if (lastSearchRunnable != null) {
            Utilities.searchQueue.cancelRunnable(lastSearchRunnable);
            lastSearchRunnable = null;
        }
        speedSamples.clear();
        dismissCurrentItemOptions();
    }


    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.onDownloadingFilesChanged) {
            if (getVisibility() == View.VISIBLE) {
                DownloadController.getInstance(currentAccount).clearUnviewedDownloads();
            }
            update(true);
        } else if (id == NotificationCenter.fileLoadProgressChanged) {
            if (args != null && args.length >= 3 && args[0] instanceof String && args[1] instanceof Long && args[2] instanceof Long) {
                handleFileProgressUpdate((String) args[0], (Long) args[1], (Long) args[2]);
            }
        } else if (id == NotificationCenter.premiumFloodWaitReceived) {
            checkItemsFloodWait();
        }
    }

    private interface QueueRowView {
        void bindQueueState(boolean isQueueItem, String statusText, DownloadQueuePolicy.ItemState state, boolean showMenu, boolean needDivider, OnClickListener menuClickListener);
    }

    private static class QueueHeaderCell extends LinearLayout implements Theme.Colorable {

        private final TextView summaryTextView;
        private final TextView actionTextView;
        private boolean isPauseAction;

        QueueHeaderCell(@NonNull Context context) {
            super(context);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(AndroidUtilities.dp(16), 0, AndroidUtilities.dp(10), 0);
            setMinimumHeight(AndroidUtilities.dp(36));
            ThemeBind.backgroundColor(this, Theme.key_graySection);

            summaryTextView = new TextView(context);
            summaryTextView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            summaryTextView.setTypeface(AndroidUtilities.bold());
            summaryTextView.setSingleLine(true);
            summaryTextView.setEllipsize(TextUtils.TruncateAt.END);
            summaryTextView.setGravity((LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT) | Gravity.CENTER_VERTICAL);
            ThemeBind.textColor(summaryTextView, Theme.key_graySectionText);

            actionTextView = new TextView(context);
            actionTextView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            actionTextView.setTypeface(AndroidUtilities.bold());
            actionTextView.setSingleLine(true);
            actionTextView.setGravity(Gravity.CENTER);
            actionTextView.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(6), AndroidUtilities.dp(8), AndroidUtilities.dp(6));
            actionTextView.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), Theme.RIPPLE_MASK_ROUNDRECT_6DP));

            LayoutParams summaryLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            LayoutParams actionLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            if (LocaleController.isRTL) {
                summaryLp.leftMargin = AndroidUtilities.dp(8);
                addView(actionTextView, actionLp);
                addView(summaryTextView, summaryLp);
            } else {
                summaryLp.rightMargin = AndroidUtilities.dp(8);
                addView(summaryTextView, summaryLp);
                addView(actionTextView, actionLp);
            }
            updateColors();
        }

        void setActionClickListener(OnClickListener listener) {
            actionTextView.setOnClickListener(listener);
        }

        void bind(String summary, String actionText, boolean isPause) {
            this.isPauseAction = isPause;
            summaryTextView.setText(summary);
            actionTextView.setText(actionText);
            updateColors();
        }

        @Override
        public void updateColors() {
            setBackgroundColor(Theme.getColor(Theme.key_graySection));
            summaryTextView.setTextColor(Theme.getColor(Theme.key_graySectionText));
            int actionColorKey = isPauseAction ? Theme.key_graySectionText : Theme.key_windowBackgroundWhiteBlueText4;
            actionTextView.setTextColor(Theme.getColor(actionColorKey));
        }
    }

    private static void applyStatusBadgeStyle(TextView badgeView, GradientDrawable badgeBg, DownloadQueuePolicy.ItemState state) {
        int color;
        if (state == DownloadQueuePolicy.ItemState.ACTIVE) {
            color = Theme.getColor(Theme.key_windowBackgroundWhiteBlueText2);
        } else {
            color = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText3);
        }
        badgeView.setTextColor(color);
        badgeBg.setColor(ColorUtils.setAlphaComponent(color, state == DownloadQueuePolicy.ItemState.PAUSED ? 30 : 22));
    }

    private static ImageView createQueueMenuButton(Context context) {
        ImageView button = new ImageView(context);
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setImageResource(R.drawable.ic_ab_other);
        button.setColorFilter(new PorterDuffColorFilter(Theme.getColor(Theme.key_windowBackgroundWhiteGrayIcon), PorterDuff.Mode.MULTIPLY));
        button.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector)));
        button.setContentDescription(LocaleController.getString(R.string.ProDownloadQueueItemActions));
        button.setVisibility(GONE);
        return button;
    }

    private class Cell extends LinearLayout implements QueueRowView, Theme.Colorable {

        final SharedDocumentCell sharedDocumentCell;
        private final ImageView menuButton;
        private final FrameLayout statusContainer;
        private final TextView statusBadgeView;
        private final GradientDrawable statusBadgeBg;
        private final View dividerView;
        private DownloadQueuePolicy.ItemState lastState = DownloadQueuePolicy.ItemState.PAUSED;

        public Cell(@NonNull Context context) {
            super(context);
            setOrientation(VERTICAL);

            FrameLayout contentRow = new FrameLayout(context);
            sharedDocumentCell = new SharedDocumentCell(context, SharedDocumentCell.VIEW_TYPE_GLOBAL_SEARCH);
            sharedDocumentCell.rightDateTextView.setVisibility(View.GONE);
            contentRow.addView(sharedDocumentCell, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            menuButton = createQueueMenuButton(context);
            int menuGravity = Gravity.CENTER_VERTICAL | (LocaleController.isRTL ? Gravity.LEFT : Gravity.RIGHT);
            contentRow.addView(menuButton, LayoutHelper.createFrame(40, 48, menuGravity, LocaleController.isRTL ? 4 : 0, 0, LocaleController.isRTL ? 0 : 4, 0));
            addView(contentRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            statusContainer = new FrameLayout(context);
            statusBadgeBg = new GradientDrawable();
            statusBadgeBg.setCornerRadius(AndroidUtilities.dp(6));
            statusBadgeView = new TextView(context);
            statusBadgeView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            statusBadgeView.setTypeface(AndroidUtilities.bold());
            statusBadgeView.setSingleLine(true);
            statusBadgeView.setEllipsize(TextUtils.TruncateAt.END);
            statusBadgeView.setPadding(AndroidUtilities.dp(7), AndroidUtilities.dp(2), AndroidUtilities.dp(7), AndroidUtilities.dp(2));
            statusBadgeView.setBackground(statusBadgeBg);
            statusContainer.addView(statusBadgeView, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT));
            statusContainer.setVisibility(GONE);
            addView(statusContainer, LayoutHelper.createLinear(
                    LayoutHelper.MATCH_PARENT,
                    LayoutHelper.WRAP_CONTENT,
                    LocaleController.isRTL ? 16 : 72,
                    0,
                    LocaleController.isRTL ? 72 : 16,
                    7
            ));

            dividerView = new View(context);
            ThemeBind.backgroundColor(dividerView, Theme.key_divider);
            dividerView.setVisibility(GONE);
            LayoutParams divLp = new LayoutParams(LayoutHelper.MATCH_PARENT, 1);
            if (LocaleController.isRTL) {
                divLp.rightMargin = AndroidUtilities.dp(72);
            } else {
                divLp.leftMargin = AndroidUtilities.dp(72);
            }
            addView(dividerView, divLp);
        }

        @Override
        public void bindQueueState(boolean isQueueItem, String statusText, DownloadQueuePolicy.ItemState state, boolean showMenu, boolean needDivider, OnClickListener menuClickListener) {
            lastState = state != null ? state : DownloadQueuePolicy.ItemState.PAUSED;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) sharedDocumentCell.getLayoutParams();
            int endMargin = (isQueueItem && showMenu) ? AndroidUtilities.dp(40) : 0;
            if (LocaleController.isRTL) {
                if (lp.leftMargin != endMargin) {
                    lp.leftMargin = endMargin;
                    sharedDocumentCell.setLayoutParams(lp);
                }
            } else {
                if (lp.rightMargin != endMargin) {
                    lp.rightMargin = endMargin;
                    sharedDocumentCell.setLayoutParams(lp);
                }
            }
            if (isQueueItem) {
                statusContainer.setVisibility(VISIBLE);
                statusBadgeView.setText(statusText);
                applyStatusBadgeStyle(statusBadgeView, statusBadgeBg, lastState);
                menuButton.setVisibility(showMenu ? VISIBLE : GONE);
                menuButton.setOnClickListener(showMenu ? menuClickListener : null);
                dividerView.setVisibility(needDivider ? VISIBLE : GONE);
            } else {
                statusContainer.setVisibility(GONE);
                menuButton.setVisibility(GONE);
                menuButton.setOnClickListener(null);
                dividerView.setVisibility(GONE);
            }
        }

        @Override
        public void updateColors() {
            menuButton.setColorFilter(new PorterDuffColorFilter(Theme.getColor(Theme.key_windowBackgroundWhiteGrayIcon), PorterDuff.Mode.MULTIPLY));
            applyStatusBadgeStyle(statusBadgeView, statusBadgeBg, lastState);
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            sharedDocumentCell.onInitializeAccessibilityNodeInfo(info);
        }
    }

    private class AudioCell extends LinearLayout implements QueueRowView, Theme.Colorable {

        final SharedAudioCell sharedAudioCell;
        private final ImageView menuButton;
        private final FrameLayout statusContainer;
        private final TextView statusBadgeView;
        private final GradientDrawable statusBadgeBg;
        private final View dividerView;
        private DownloadQueuePolicy.ItemState lastState = DownloadQueuePolicy.ItemState.PAUSED;

        public AudioCell(@NonNull Context context) {
            super(context);
            setOrientation(VERTICAL);

            FrameLayout contentRow = new FrameLayout(context);
            sharedAudioCell = new SharedAudioCell(context) {
                @Override
                public boolean needPlayMessage(MessageObject messageObject) {
                    return MediaController.getInstance().playMessage(messageObject);
                }
            };
            contentRow.addView(sharedAudioCell, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            menuButton = createQueueMenuButton(context);
            int menuGravity = Gravity.CENTER_VERTICAL | (LocaleController.isRTL ? Gravity.LEFT : Gravity.RIGHT);
            contentRow.addView(menuButton, LayoutHelper.createFrame(40, 48, menuGravity, LocaleController.isRTL ? 4 : 0, 0, LocaleController.isRTL ? 0 : 4, 0));
            addView(contentRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            statusContainer = new FrameLayout(context);
            statusBadgeBg = new GradientDrawable();
            statusBadgeBg.setCornerRadius(AndroidUtilities.dp(6));
            statusBadgeView = new TextView(context);
            statusBadgeView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            statusBadgeView.setTypeface(AndroidUtilities.bold());
            statusBadgeView.setSingleLine(true);
            statusBadgeView.setEllipsize(TextUtils.TruncateAt.END);
            statusBadgeView.setPadding(AndroidUtilities.dp(7), AndroidUtilities.dp(2), AndroidUtilities.dp(7), AndroidUtilities.dp(2));
            statusBadgeView.setBackground(statusBadgeBg);
            statusContainer.addView(statusBadgeView, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT));
            statusContainer.setVisibility(GONE);
            addView(statusContainer, LayoutHelper.createLinear(
                    LayoutHelper.MATCH_PARENT,
                    LayoutHelper.WRAP_CONTENT,
                    LocaleController.isRTL ? 16 : 72,
                    0,
                    LocaleController.isRTL ? 72 : 16,
                    7
            ));

            dividerView = new View(context);
            ThemeBind.backgroundColor(dividerView, Theme.key_divider);
            dividerView.setVisibility(GONE);
            LayoutParams divLp = new LayoutParams(LayoutHelper.MATCH_PARENT, 1);
            if (LocaleController.isRTL) {
                divLp.rightMargin = AndroidUtilities.dp(72);
            } else {
                divLp.leftMargin = AndroidUtilities.dp(72);
            }
            addView(dividerView, divLp);
        }

        @Override
        public void bindQueueState(boolean isQueueItem, String statusText, DownloadQueuePolicy.ItemState state, boolean showMenu, boolean needDivider, OnClickListener menuClickListener) {
            lastState = state != null ? state : DownloadQueuePolicy.ItemState.PAUSED;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) sharedAudioCell.getLayoutParams();
            int endMargin = (isQueueItem && showMenu) ? AndroidUtilities.dp(40) : 0;
            if (LocaleController.isRTL) {
                if (lp.leftMargin != endMargin) {
                    lp.leftMargin = endMargin;
                    sharedAudioCell.setLayoutParams(lp);
                }
            } else {
                if (lp.rightMargin != endMargin) {
                    lp.rightMargin = endMargin;
                    sharedAudioCell.setLayoutParams(lp);
                }
            }
            if (isQueueItem) {
                statusContainer.setVisibility(VISIBLE);
                statusBadgeView.setText(statusText);
                applyStatusBadgeStyle(statusBadgeView, statusBadgeBg, lastState);
                menuButton.setVisibility(showMenu ? VISIBLE : GONE);
                menuButton.setOnClickListener(showMenu ? menuClickListener : null);
                dividerView.setVisibility(needDivider ? VISIBLE : GONE);
            } else {
                statusContainer.setVisibility(GONE);
                menuButton.setVisibility(GONE);
                menuButton.setOnClickListener(null);
                dividerView.setVisibility(GONE);
            }
        }

        @Override
        public void updateColors() {
            menuButton.setColorFilter(new PorterDuffColorFilter(Theme.getColor(Theme.key_windowBackgroundWhiteGrayIcon), PorterDuff.Mode.MULTIPLY));
            applyStatusBadgeStyle(statusBadgeView, statusBadgeBg, lastState);
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            sharedAudioCell.onInitializeAccessibilityNodeInfo(info);
        }
    }

    public void setUiCallback(FilteredSearchView.UiCallback callback) {
        this.uiCallback = callback;
    }

    public void setKeyboardHeight(int keyboardSize, boolean animated) {
        emptyView.setKeyboardHeight(keyboardSize, animated);
    }


    public class TouchHelperCallback extends ItemTouchHelper.Callback {

        @Override
        public boolean isLongPressDragEnabled() {
            return uiCallback.actionModeShowing();
        }

        @Override
        public int getMovementFlags(RecyclerView recyclerView, RecyclerView.ViewHolder viewHolder) {
            boolean canMove = viewHolder.getAdapterPosition() >= downloadingFilesStartRow && viewHolder.getAdapterPosition() < downloadingFilesEndRow;
            if (!canMove) {
                return makeMovementFlags(0, 0);
            }
            return makeMovementFlags(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0);
        }

        @Override
        public boolean onMove(RecyclerView recyclerView, RecyclerView.ViewHolder source, RecyclerView.ViewHolder target) {
            boolean canMove = target.getAdapterPosition() >= downloadingFilesStartRow && target.getAdapterPosition() < downloadingFilesEndRow;
//            boolean canMove = getUserConfig().isPremium() || !((target.itemView instanceof FiltersSetupActivity.FilterCell) && ((FiltersSetupActivity.FilterCell) target.itemView).currentFilter.isDefault());
            if (!canMove) {
                return false;
            }
            int fromIndex = source.getAdapterPosition();
            int toIndex = target.getAdapterPosition();

            int idx1 = fromIndex - downloadingFilesStartRow;
            int idx2 = toIndex - downloadingFilesStartRow;
            currentLoadingFiles.indexOf(fromIndex - downloadingFilesStartRow);
            currentLoadingFiles.get(fromIndex - downloadingFilesStartRow);

            MessageObject o1 = currentLoadingFiles.get(idx1);
            MessageObject o2 = currentLoadingFiles.get(idx2);
//            int temp = filter1.order;
//            filter1.order = filter2.order;
//            filter2.order = temp;
            currentLoadingFiles.set(idx1, o2);
            currentLoadingFiles.set(idx2, o1);

            DownloadController.getInstance(currentAccount).swapLoadingPriority(o1, o2);

            adapter.notifyItemMoved(fromIndex, toIndex);
            return false;
        }

        @Override
        public void onChildDraw(Canvas c, RecyclerView recyclerView, RecyclerView.ViewHolder viewHolder, float dX, float dY, int actionState, boolean isCurrentlyActive) {
            super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive);
        }

        @Override
        public void onSelectedChanged(RecyclerView.ViewHolder viewHolder, int actionState) {
            if (actionState != ItemTouchHelper.ACTION_STATE_IDLE) {
                recyclerListView.cancelClickRunnables(false);
                viewHolder.itemView.setPressed(true);
            }
            super.onSelectedChanged(viewHolder, actionState);
        }

        @Override
        public void onSwiped(RecyclerView.ViewHolder viewHolder, int direction) {

        }

        @Override
        public void clearView(RecyclerView recyclerView, RecyclerView.ViewHolder viewHolder) {
            super.clearView(recyclerView, viewHolder);
            viewHolder.itemView.setPressed(false);
            if (!currentLoadingFiles.isEmpty()) {
                refreshQueueStateSnapshot();
                for (int i = 0; i < recyclerListView.getChildCount(); i++) {
                    View child = recyclerListView.getChildAt(i);
                    int p = recyclerListView.getChildAdapterPosition(child);
                    if (p >= downloadingFilesStartRow && p < downloadingFilesEndRow && child instanceof QueueRowView) {
                        int listIndex = p - downloadingFilesStartRow;
                        if (listIndex >= 0 && listIndex < currentLoadingFiles.size()) {
                            bindQueueMetadata((QueueRowView) child, currentLoadingFiles.get(listIndex), listIndex, true, uiCallback != null && uiCallback.actionModeShowing());
                        }
                    }
                }
            }
        }
    }

    public void checkItemsFloodWait() {
        if (UserConfig.getInstance(currentAccount).isPremium()) return;
        if (recyclerListView == null) return;
        for (int i = 0; i < recyclerListView.getChildCount(); ++i) {
            try {
                View child = recyclerListView.getChildAt(i);
                if (!(child instanceof Cell)) continue;
                MessageObject messageObject = ((Cell) child).sharedDocumentCell.getMessage();
                if (messageObject == null) continue;
                if (FileLoader.getInstance(currentAccount).checkLoadCaughtPremiumFloodWait(messageObject.getFileName())) {
                    showPremiumFloodWaitBulletin(false);
                    return;
                } else if (FileLoader.getInstance(currentAccount).checkLoadCaughtPremiumFloodWait(messageObject.getFileName())) {
                    showPremiumFloodWaitBulletin(true);
                    return;
                }
            } catch (Exception e) {
                FileLog.e(e);
            }
        }
    }

    public void showPremiumFloodWaitBulletin(final boolean isUpload) {
        if (parentFragment == null || !recyclerListView.isAttachedToWindow()) return;

        final long now = System.currentTimeMillis();
        if (now - ConnectionsManager.lastPremiumFloodWaitShown < 1000L * MessagesController.getInstance(currentAccount).config.uploadPremiumSpeedupNotifyPeriod.get()) {
            return;
        }
        ConnectionsManager.lastPremiumFloodWaitShown = now;
        if (UserConfig.getInstance(currentAccount).isPremium() || MessagesController.getInstance(currentAccount).premiumFeaturesBlocked()) {
            return;
        }

        final float n;
        if (isUpload) {
            n = (float) MessagesController.getInstance(currentAccount).config.uploadPremiumSpeedupUpload.get();
        } else {
            n = (float) MessagesController.getInstance(currentAccount).config.uploadPremiumSpeedupDownload.get();
        }
        SpannableString boldN = new SpannableString(Double.toString(Math.round(n * 10) / 10.0).replaceAll("\\.0$", ""));
        boldN.setSpan(new TypefaceSpan(AndroidUtilities.bold()), 0, boldN.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        if (parentFragment.hasStoryViewer()) return;
        BulletinFactory.of(parentFragment).createSimpleBulletin(
                R.raw.speed_limit,
                LocaleController.getString(isUpload ? R.string.UploadSpeedLimited : R.string.DownloadSpeedLimited),
                AndroidUtilities.replaceCharSequence("%d", AndroidUtilities.premiumText(LocaleController.getString(isUpload ? R.string.UploadSpeedLimitedMessage : R.string.DownloadSpeedLimitedMessage), () -> {
                    parentFragment.presentFragment(new PremiumPreviewFragment(isUpload ? "upload_speed" : "download_speed"));
                }), boldN)
        ).setDuration(8000).show(false);
    }
}
