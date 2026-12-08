package tw.nekomimi.nekogram.search;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.ChatObject;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.DialogCell;
import org.telegram.ui.Components.FlickerLoadingView;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Stories.StoriesListPlaceProvider;

import java.lang.ref.WeakReference;
import java.util.ArrayList;

/**
 * List adapter used by {@code ChatActivity}'s {@code messagesSearchListView} when combined
 * client-side search filtering is active.
 */
public final class CombinedChatSearchAdapter extends RecyclerListView.SelectionAdapter {

    private static final int VIEW_TYPE_MESSAGE = 0;
    private static final int VIEW_TYPE_FLICKER = 1;

    private final Context context;
    private final WeakReference<BaseFragment> fragmentRef;
    @Nullable
    private final Theme.ResourcesProvider resourcesProvider;
    private final int currentAccount;
    private final boolean isSavedMessages;
    private final ArrayList<MessageObject> items = new ArrayList<>();
    private int flickerCount;

    public CombinedChatSearchAdapter(
            @NonNull Context context,
            @NonNull BaseFragment fragment,
            @Nullable Theme.ResourcesProvider resourcesProvider,
            int currentAccount,
            boolean isSavedMessages
    ) {
        this.context = context;
        this.fragmentRef = new WeakReference<>(fragment);
        this.resourcesProvider = resourcesProvider;
        this.currentAccount = currentAccount;
        this.isSavedMessages = isSavedMessages;
    }

    public void update(@NonNull ArrayList<MessageObject> matched, boolean loading, boolean endReached) {
        items.clear();
        items.addAll(matched);
        if (items.isEmpty()) {
            flickerCount = loading ? 3 : 0;
        } else {
            flickerCount = (loading || !endReached) ? 2 : 0;
        }
        notifyDataSetChanged();
    }

    public int getLoadedCount() {
        return items.size();
    }

    @Nullable
    public MessageObject getItem(int position) {
        if (position < 0 || position >= items.size()) {
            return null;
        }
        return items.get(position);
    }

    @Override
    public int getItemCount() {
        return items.size() + flickerCount;
    }

    @Override
    public int getItemViewType(int position) {
        return position < items.size() ? VIEW_TYPE_MESSAGE : VIEW_TYPE_FLICKER;
    }

    @Override
    public boolean isEnabled(RecyclerView.ViewHolder holder) {
        return holder.getItemViewType() == VIEW_TYPE_MESSAGE;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view;
        if (viewType == VIEW_TYPE_MESSAGE) {
            view = new DialogCell(null, context, false, true, currentAccount, resourcesProvider);
        } else {
            FlickerLoadingView flicker = new FlickerLoadingView(context, resourcesProvider);
            flicker.setIsSingleCell(true);
            flicker.setViewType(FlickerLoadingView.DIALOG_CELL_TYPE);
            view = flicker;
        }
        view.setLayoutParams(new RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT,
                RecyclerView.LayoutParams.WRAP_CONTENT
        ));
        return new RecyclerListView.Holder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        if (holder.getItemViewType() != VIEW_TYPE_MESSAGE) {
            return;
        }
        MessageObject messageObject = getItem(position);
        if (messageObject == null || messageObject.messageOwner == null) {
            return;
        }
        DialogCell cell = (DialogCell) holder.itemView;
        cell.useSeparator = true;
        long did = messageObject.getDialogId();
        int date = messageObject.messageOwner.date;
        boolean useMe = false;
        if (isSavedMessages) {
            cell.isSavedDialog = true;
            did = messageObject.getSavedDialogId();
            if (messageObject.messageOwner.fwd_from != null
                    && (messageObject.messageOwner.fwd_from.date != 0 || messageObject.messageOwner.fwd_from.saved_date != 0)) {
                date = messageObject.messageOwner.fwd_from.date != 0
                        ? messageObject.messageOwner.fwd_from.date
                        : messageObject.messageOwner.fwd_from.saved_date;
            }
        } else {
            if (messageObject.isOutOwner() || ChatObject.isMonoForum(currentAccount, did)) {
                did = messageObject.getFromChatId();
            }
            useMe = true;
        }
        cell.setDialog(did, messageObject, date, useMe, false);
        cell.setDialogCellDelegate(new DialogCell.DialogCellDelegate() {
            @Override
            public void onButtonClicked(DialogCell dialogCell) {
            }

            @Override
            public void onButtonLongPress(DialogCell dialogCell) {
            }

            @Override
            public boolean canClickButtonInside() {
                return false;
            }

            @Override
            public void openStory(DialogCell dialogCell, Runnable onDone) {
                BaseFragment fragment = fragmentRef.get();
                if (fragment == null || !(dialogCell.getParent() instanceof RecyclerListView)) {
                    return;
                }
                if (MessagesController.getInstance(currentAccount).getStoriesController().hasStories(dialogCell.getDialogId())) {
                    fragment.getOrCreateStoryViewer().doOnAnimationReady(onDone);
                    fragment.getOrCreateStoryViewer().open(context, dialogCell.getDialogId(), StoriesListPlaceProvider.of((RecyclerListView) dialogCell.getParent()));
                }
            }

            @Override
            public void showChatPreview(DialogCell dialogCell) {
            }

            @Override
            public void openHiddenStories() {
            }
        });
    }
}
