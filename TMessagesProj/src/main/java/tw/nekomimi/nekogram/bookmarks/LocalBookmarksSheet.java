package tw.nekomimi.nekogram.bookmarks;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/**
 * Bottom sheet displaying private local bookmarks ("personal pins") for a single chat or topic.
 * Supports rich media previews, 3-column media grid, date grouping, swipe-to-delete with undo,
 * expandable height (60% -> 92%), DiffUtil + stable IDs, and batched message resolution.
 */
public final class LocalBookmarksSheet extends BottomSheet {

    private static final int VIEW_TYPE_HEADER = 0;
    private static final int VIEW_TYPE_LIST_CARD = 1;
    private static final int VIEW_TYPE_MEDIA_TILE = 2;
    private static final Object PAYLOAD_MEDIA_UPDATED = new Object();

    public interface Delegate {
        void onOpenMessage(@NonNull LocalBookmarkEntry entry);
        default void onOpenMedia(
                @NonNull LocalBookmarkEntry entry,
                @NonNull MessageObject messageObject,
                @NonNull List<MessageObject> mediaMessages
        ) {
            onOpenMessage(entry);
        }
        void onBookmarksChanged();
    }

    private final int account;
    private final long dialogId;
    private final long topicId;
    private final LocalBookmarksManager manager;
    @Nullable
    private BookmarkMessageResolver messageResolver;

    @Nullable
    private Delegate delegate;
    @Nullable
    private LocalBookmarkEntry pendingOpenEntry;
    @Nullable
    private MessageObject pendingOpenMedia;
    @Nullable
    private ArrayList<MessageObject> pendingOpenMediaList;
    @Nullable
    private AlertDialog activeSubDialog;

    private final ArrayList<BookmarkDateGrouping.ListItem> listItems = new ArrayList<>();
    private final LruCache<Integer, MessageObject> messageCache = new LruCache<>(200);
    private final LruCache<Integer, TLRPC.TL_photoStrippedSize> strippedThumbCache = new LruCache<>(256);
    private final HashSet<Integer> deletedMessageIds = new HashSet<>();
    private boolean batchFetchRequested;

    private final FrameLayout listContainer;
    private final TextView countBadgeView;
    private final TextView sortLabelView;
    private final ImageView clearAllButton;
    private final EditTextBoldCursor searchEditText;
    private final ImageView searchClearButton;
    private final TextWatcher searchWatcher;
    private final LinearLayout chipsRow;
    private final RecyclerView recyclerView;
    private final LinearLayoutManager linearLayoutManager;
    private final GridLayoutManager gridLayoutManager;
    private final BookmarkAdapter adapter;
    private final LinearLayout emptyContainer;
    private final TextView emptyTitleView;
    private final TextView emptySubtitleView;
    private final TextView resetFilterButton;

    private final int collapsedListHeight;
    private final int expandedListHeight;
    private boolean isExpanded;
    @Nullable
    private ValueAnimator heightAnimator;

    @Nullable
    private LocalBookmarkEntry.ContentType selectedType;
    @NonNull
    private LocalBookmarksManager.SortOrder sortOrder = LocalBookmarksManager.SortOrder.ADDED_DESC;
    @NonNull
    private String searchQuery = "";
    private boolean isGridMode;
    private boolean released;

    @Nullable
    public static LocalBookmarksSheet show(
            @Nullable Activity activity,
            int account,
            long dialogId,
            long topicId,
            @Nullable Theme.ResourcesProvider resourcesProvider,
            @Nullable Delegate delegate
    ) {
        return show(activity, account, dialogId, topicId, resourcesProvider, null, delegate);
    }

    @Nullable
    public static LocalBookmarksSheet show(
            @Nullable Activity activity,
            int account,
            long dialogId,
            long topicId,
            @Nullable Theme.ResourcesProvider resourcesProvider,
            @Nullable BookmarkMessageResolver messageResolver,
            @Nullable Delegate delegate
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || dialogId == 0L) {
            return null;
        }
        LocalBookmarksSheet sheet = new LocalBookmarksSheet(
                activity, account, dialogId, topicId, resourcesProvider, messageResolver, delegate
        );
        sheet.show();
        return sheet;
    }

    @Nullable
    public static AlertDialog showNoteEditorDialog(
            @Nullable Activity activity,
            int account,
            @NonNull LocalBookmarkEntry entry,
            @Nullable Theme.ResourcesProvider resourcesProvider,
            @Nullable Runnable onSaved
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return null;
        }
        FrameLayout wrapper = new FrameLayout(activity);
        wrapper.setPadding(dp(24), dp(10), dp(24), dp(4));

        EditTextBoldCursor input = new EditTextBoldCursor(activity);
        input.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, resourcesProvider));
        input.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint, resourcesProvider));
        input.setHint(LocaleController.getString(R.string.ProBookmarkNoteHint));
        input.setCursorColor(Theme.getColor(Theme.key_dialogTextBlue2, resourcesProvider));
        input.setCursorSize(dp(20));
        input.setCursorWidth(1.5f);
        input.setLineColors(
                Theme.getColor(Theme.key_dialogInputField, resourcesProvider),
                Theme.getColor(Theme.key_dialogInputFieldActivated, resourcesProvider),
                Theme.getColor(Theme.key_text_RedRegular, resourcesProvider)
        );
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMaxLines(3);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(LocalBookmarkEntry.MAX_NOTE_LENGTH)});
        input.setGravity((LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT) | Gravity.TOP);
        if (!entry.note.isEmpty()) {
            input.setText(entry.note);
            input.setSelection(entry.note.length());
        }
        wrapper.addView(input, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        AlertDialog.Builder builder = new AlertDialog.Builder(activity, resourcesProvider);
        builder.setTitle(LocaleController.getString(entry.note.isEmpty() ? R.string.ProBookmarkAddNote : R.string.ProBookmarkEditNote));
        builder.setView(wrapper);
        builder.setPositiveButton(LocaleController.getString(R.string.Save), (d, which) -> {
            String value = input.getText() != null ? input.getText().toString() : "";
            LocalBookmarksManager.getInstance(account).updateNote(entry.dialogId, entry.topicId, entry.messageId, value);
            if (onSaved != null) {
                onSaved.run();
            }
        });
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        if (!entry.note.isEmpty()) {
            builder.setNeutralButton(LocaleController.getString(R.string.ProBookmarkNoteClear), (d, which) -> {
                LocalBookmarksManager.getInstance(account).updateNote(entry.dialogId, entry.topicId, entry.messageId, "");
                if (onSaved != null) {
                    onSaved.run();
                }
            });
        }
        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(d -> {
            input.requestFocus();
            AndroidUtilities.showKeyboard(input);
        });
        dialog.setOnDismissListener(d -> AndroidUtilities.hideKeyboard(input));
        dialog.show();
        return dialog;
    }

    private LocalBookmarksSheet(
            @NonNull Activity activity,
            int account,
            long dialogId,
            long topicId,
            @Nullable Theme.ResourcesProvider resourcesProvider,
            @Nullable BookmarkMessageResolver messageResolver,
            @Nullable Delegate delegate
    ) {
        super(activity, true, resourcesProvider);
        this.account = account;
        this.dialogId = dialogId;
        this.topicId = topicId;
        this.manager = LocalBookmarksManager.getInstance(account);
        this.messageResolver = messageResolver;
        this.delegate = delegate;

        setApplyTopPadding(false);
        setApplyBottomPadding(false);
        int bgColor = Theme.getColor(Theme.key_dialogBackground, this.resourcesProvider);
        fixNavigationBar(bgColor);

        int displayY = AndroidUtilities.displaySize.y > 0 ? AndroidUtilities.displaySize.y : dp(720);
        // Header + search + chips occupy ~146dp; target ~60% collapsed and ~92% expanded total height.
        collapsedListHeight = Math.max(dp(260), (int) (displayY * 0.60f) - dp(146));
        expandedListHeight = Math.max(collapsedListHeight + dp(80), (int) (displayY * 0.92f) - dp(146));

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bgColor);

        // Drag handle (tap to toggle 60% <-> 92% height)
        FrameLayout handleArea = new FrameLayout(activity);
        handleArea.setContentDescription(LocaleController.getString(R.string.ProBookmarkExpand));
        View handle = new View(activity);
        handle.setBackground(Theme.createRoundRectDrawable(dp(2), Theme.getColor(Theme.key_sheet_scrollUp, this.resourcesProvider)));
        handleArea.addView(handle, LayoutHelper.createFrame(36, 4, Gravity.CENTER));
        handleArea.setOnClickListener(v -> toggleExpandedHeight());
        root.addView(handleArea, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 22));

        // Header row
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(18), dp(2), dp(12), dp(8));

        TextView titleView = new TextView(activity);
        titleView.setText(LocaleController.getString(R.string.ProBookmarkSheetTitle));
        titleView.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, this.resourcesProvider));
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 19);
        titleView.setTypeface(AndroidUtilities.bold());
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setOnClickListener(v -> toggleExpandedHeight());
        header.addView(titleView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));

        int accentColor = Theme.getColor(Theme.key_featuredStickers_addButton, this.resourcesProvider);
        countBadgeView = new TextView(activity);
        countBadgeView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        countBadgeView.setTypeface(AndroidUtilities.bold());
        countBadgeView.setTextColor(accentColor);
        countBadgeView.setGravity(Gravity.CENTER);
        countBadgeView.setMinWidth(dp(22));
        countBadgeView.setPadding(dp(7), dp(2), dp(7), dp(2));
        countBadgeView.setBackground(Theme.createRoundRectDrawable(dp(11), Theme.multAlpha(accentColor, 0.14f)));
        header.addView(countBadgeView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 8, 1, 8, 0));

        View spacer = new View(activity);
        header.addView(spacer, LayoutHelper.createLinear(0, 1, 1f));

        // Sort pill button
        LinearLayout sortButton = new LinearLayout(activity);
        sortButton.setOrientation(LinearLayout.HORIZONTAL);
        sortButton.setGravity(Gravity.CENTER_VERTICAL);
        sortButton.setPadding(dp(10), dp(6), dp(10), dp(6));
        int chipBg = Theme.getColor(Theme.key_dialogBackgroundGray, this.resourcesProvider);
        int selectorColor = Theme.getColor(Theme.key_listSelector, this.resourcesProvider);
        sortButton.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(16), chipBg, selectorColor));
        sortButton.setContentDescription(LocaleController.getString(R.string.ProBookmarkSortTitle));

        ImageView sortIcon = new ImageView(activity);
        sortIcon.setImageResource(R.drawable.menu_sort_date);
        sortIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        sortIcon.setColorFilter(new PorterDuffColorFilter(Theme.getColor(Theme.key_dialogIcon, this.resourcesProvider), PorterDuff.Mode.MULTIPLY));
        sortButton.addView(sortIcon, LayoutHelper.createLinear(16, 16, Gravity.CENTER_VERTICAL, 0, 0, 5, 0));

        sortLabelView = new TextView(activity);
        sortLabelView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        sortLabelView.setTypeface(AndroidUtilities.bold());
        sortLabelView.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, this.resourcesProvider));
        sortLabelView.setSingleLine(true);
        sortButton.addView(sortLabelView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));

        sortButton.setOnClickListener(v -> showSortDialog());
        header.addView(sortButton, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 0, 0, 4, 0));

        clearAllButton = new ImageView(activity);
        clearAllButton.setScaleType(ImageView.ScaleType.CENTER);
        clearAllButton.setImageResource(R.drawable.msg_delete);
        clearAllButton.setColorFilter(new PorterDuffColorFilter(Theme.getColor(Theme.key_dialogIcon, this.resourcesProvider), PorterDuff.Mode.MULTIPLY));
        clearAllButton.setBackground(Theme.createSelectorDrawable(selectorColor, 1));
        clearAllButton.setContentDescription(LocaleController.getString(R.string.ProBookmarkClearAll));
        clearAllButton.setOnClickListener(v -> confirmClearAll());
        header.addView(clearAllButton, LayoutHelper.createLinear(36, 36, Gravity.CENTER_VERTICAL));

        root.addView(header, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Quick search input
        LinearLayout searchBox = new LinearLayout(activity);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setPadding(dp(12), 0, dp(6), 0);
        searchBox.setBackground(Theme.createRoundRectDrawable(dp(12), chipBg));

        ImageView searchIcon = new ImageView(activity);
        searchIcon.setImageResource(R.drawable.msg_search);
        searchIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        searchIcon.setColorFilter(new PorterDuffColorFilter(Theme.getColor(Theme.key_dialogIcon, this.resourcesProvider), PorterDuff.Mode.MULTIPLY));
        searchBox.addView(searchIcon, LayoutHelper.createLinear(18, 18, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));

        searchEditText = new EditTextBoldCursor(activity);
        searchEditText.setBackground(null);
        searchEditText.setSingleLine(true);
        searchEditText.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        searchEditText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        searchEditText.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, this.resourcesProvider));
        searchEditText.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint, this.resourcesProvider));
        searchEditText.setHint(LocaleController.getString(R.string.ProBookmarkSearchHint));
        searchEditText.setCursorColor(Theme.getColor(Theme.key_dialogTextBlue2, this.resourcesProvider));
        searchEditText.setCursorSize(dp(18));
        searchEditText.setCursorWidth(1.5f);
        searchEditText.setGravity(Gravity.CENTER_VERTICAL | (LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT));
        searchBox.addView(searchEditText, LayoutHelper.createLinear(0, 40, 1f, Gravity.CENTER_VERTICAL));

        searchClearButton = new ImageView(activity);
        searchClearButton.setImageResource(R.drawable.msg_clear_input);
        searchClearButton.setScaleType(ImageView.ScaleType.CENTER);
        searchClearButton.setColorFilter(new PorterDuffColorFilter(Theme.getColor(Theme.key_dialogIcon, this.resourcesProvider), PorterDuff.Mode.MULTIPLY));
        searchClearButton.setBackground(Theme.createSelectorDrawable(selectorColor, 1));
        searchClearButton.setVisibility(View.GONE);
        searchClearButton.setOnClickListener(v -> searchEditText.setText(""));
        searchBox.addView(searchClearButton, LayoutHelper.createLinear(32, 32, Gravity.CENTER_VERTICAL));

        searchWatcher = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (released) {
                    return;
                }
                searchQuery = s != null ? s.toString() : "";
                searchClearButton.setVisibility(searchQuery.isEmpty() ? View.GONE : View.VISIBLE);
                reloadList();
            }
        };
        searchEditText.addTextChangedListener(searchWatcher);
        root.addView(searchBox, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 40, 16, 2, 16, 10));

        // Filter chips horizontal scroll row
        HorizontalScrollView chipsScroll = new HorizontalScrollView(activity);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        chipsScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        chipsScroll.setClipToPadding(false);
        chipsScroll.setPadding(dp(16), 0, dp(16), 0);

        chipsRow = new LinearLayout(activity);
        chipsRow.setOrientation(LinearLayout.HORIZONTAL);
        chipsRow.setGravity(Gravity.CENTER_VERTICAL);
        chipsScroll.addView(chipsRow, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(chipsScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 38, 0, 0, 0, 6));

        // Divider
        View divider = new View(activity);
        divider.setBackgroundColor(Theme.getColor(Theme.key_divider, this.resourcesProvider));
        root.addView(divider, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));

        // Content container (list + empty state)
        listContainer = new FrameLayout(activity);

        linearLayoutManager = new LinearLayoutManager(activity);
        gridLayoutManager = new GridLayoutManager(activity, 3);
        gridLayoutManager.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override
            public int getSpanSize(int position) {
                if (position >= 0 && position < listItems.size() && listItems.get(position).isHeader) {
                    return 3;
                }
                return 1;
            }
        });

        recyclerView = new RecyclerView(activity);
        recyclerView.setLayoutManager(linearLayoutManager);
        recyclerView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        recyclerView.setClipToPadding(false);
        recyclerView.setPadding(dp(12), dp(6), dp(12), dp(14));
        adapter = new BookmarkAdapter();
        adapter.setHasStableIds(true);
        recyclerView.setAdapter(adapter);
        attachSwipeToDelete();
        listContainer.addView(recyclerView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        emptyContainer = new LinearLayout(activity);
        emptyContainer.setOrientation(LinearLayout.VERTICAL);
        emptyContainer.setGravity(Gravity.CENTER);
        emptyContainer.setPadding(dp(32), dp(36), dp(32), dp(42));
        emptyContainer.setVisibility(View.GONE);

        ImageView emptyIcon = new ImageView(activity);
        emptyIcon.setImageResource(R.drawable.msg_fave);
        emptyIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        emptyIcon.setColorFilter(new PorterDuffColorFilter(Theme.multAlpha(Theme.getColor(Theme.key_dialogIcon, this.resourcesProvider), 0.55f), PorterDuff.Mode.MULTIPLY));
        emptyContainer.addView(emptyIcon, LayoutHelper.createLinear(44, 44, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 12));

        emptyTitleView = new TextView(activity);
        emptyTitleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        emptyTitleView.setTypeface(AndroidUtilities.bold());
        emptyTitleView.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, this.resourcesProvider));
        emptyTitleView.setGravity(Gravity.CENTER);
        emptyContainer.addView(emptyTitleView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 6));

        emptySubtitleView = new TextView(activity);
        emptySubtitleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        emptySubtitleView.setTextColor(Theme.getColor(Theme.key_dialogTextGray3, this.resourcesProvider));
        emptySubtitleView.setGravity(Gravity.CENTER);
        emptyContainer.addView(emptySubtitleView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 14));

        resetFilterButton = new TextView(activity);
        resetFilterButton.setText(LocaleController.getString(R.string.ProBookmarkResetFilters));
        resetFilterButton.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        resetFilterButton.setTypeface(AndroidUtilities.bold());
        resetFilterButton.setTextColor(accentColor);
        resetFilterButton.setPadding(dp(16), dp(8), dp(16), dp(8));
        resetFilterButton.setBackground(Theme.createSimpleSelectorRoundRectDrawable(
                dp(18),
                Theme.multAlpha(accentColor, 0.12f),
                Theme.multAlpha(accentColor, 0.22f)
        ));
        resetFilterButton.setOnClickListener(v -> {
            selectedType = null;
            searchQuery = "";
            searchEditText.setText("");
            reloadAll();
        });
        emptyContainer.addView(resetFilterButton, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL));

        listContainer.addView(emptyContainer, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        root.addView(listContainer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, collapsedListHeight));

        setCustomView(root);
        updateSortLabel();
        preloadStrippedThumbsAndResolveMessages();
        reloadAll();
    }

    private void toggleExpandedHeight() {
        if (released) {
            return;
        }
        isExpanded = !isExpanded;
        int targetH = isExpanded ? expandedListHeight : collapsedListHeight;
        ViewGroup.LayoutParams lp = listContainer.getLayoutParams();
        int startH = lp != null && lp.height > 0 ? lp.height : collapsedListHeight;
        if (heightAnimator != null) {
            heightAnimator.cancel();
        }
        heightAnimator = ValueAnimator.ofInt(startH, targetH);
        heightAnimator.setDuration(220);
        heightAnimator.setInterpolator(new DecelerateInterpolator(1.6f));
        heightAnimator.addUpdateListener(anim -> {
            if (released) {
                return;
            }
            ViewGroup.LayoutParams params = listContainer.getLayoutParams();
            if (params != null) {
                params.height = (int) anim.getAnimatedValue();
                listContainer.setLayoutParams(params);
            }
        });
        heightAnimator.start();
    }

    private void attachSwipeToDelete() {
        final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final int redColor = Theme.getColor(Theme.key_text_RedRegular, resourcesProvider);
        bgPaint.setColor(redColor);
        final Drawable deleteIcon = ContextCompat.getDrawable(getContext(), R.drawable.msg_delete);
        if (deleteIcon != null) {
            deleteIcon.setColorFilter(new PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.MULTIPLY));
        }

        ItemTouchHelper helper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.START) {
            @Override
            public boolean onMove(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder vh, @NonNull RecyclerView.ViewHolder target) {
                return false;
            }

            @Override
            public int getSwipeDirs(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder vh) {
                if (isGridMode || vh.getItemViewType() != VIEW_TYPE_LIST_CARD) {
                    return 0;
                }
                return super.getSwipeDirs(rv, vh);
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder vh, int direction) {
                int pos = vh.getAdapterPosition();
                if (released || pos < 0 || pos >= listItems.size()) {
                    return;
                }
                BookmarkDateGrouping.ListItem item = listItems.get(pos);
                if (item.entry == null) {
                    return;
                }
                removeBookmarkWithUndo(item.entry);
            }

            @Override
            public void onChildDraw(
                    @NonNull Canvas c,
                    @NonNull RecyclerView rv,
                    @NonNull RecyclerView.ViewHolder vh,
                    float dX,
                    float dY,
                    int actionState,
                    boolean isCurrentlyActive
            ) {
                if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE && Math.abs(dX) > 1f) {
                    View itemView = vh.itemView;
                    float radius = dp(12);
                    RectF rect;
                    if (dX < 0) {
                        rect = new RectF(itemView.getRight() + dX, itemView.getTop(), itemView.getRight(), itemView.getBottom());
                    } else {
                        rect = new RectF(itemView.getLeft(), itemView.getTop(), itemView.getLeft() + dX, itemView.getBottom());
                    }
                    c.drawRoundRect(rect, radius, radius, bgPaint);
                    if (deleteIcon != null && Math.abs(dX) > dp(44)) {
                        int iconSize = dp(22);
                        int iconTop = itemView.getTop() + (itemView.getHeight() - iconSize) / 2;
                        int iconLeft = dX < 0
                                ? itemView.getRight() - dp(20) - iconSize
                                : itemView.getLeft() + dp(20);
                        deleteIcon.setBounds(iconLeft, iconTop, iconLeft + iconSize, iconTop + iconSize);
                        deleteIcon.draw(c);
                    }
                }
                super.onChildDraw(c, rv, vh, dX, dY, actionState, isCurrentlyActive);
            }
        });
        helper.attachToRecyclerView(recyclerView);
    }

    private void removeBookmarkWithUndo(@NonNull LocalBookmarkEntry removedEntry) {
        manager.remove(removedEntry.dialogId, removedEntry.topicId, removedEntry.messageId);
        reloadAll();
        if (delegate != null) {
            delegate.onBookmarksChanged();
        }
        if (!released && container != null) {
            Drawable icon = ContextCompat.getDrawable(getContext(), R.drawable.msg_unfave);
            BulletinFactory.of(container, resourcesProvider).createSimpleBulletin(
                    icon,
                    LocaleController.getString(R.string.ProBookmarkRemoved),
                    LocaleController.getString(R.string.ProBookmarkUndo),
                    () -> {
                        if (released) {
                            return;
                        }
                        manager.addOrUpdate(removedEntry);
                        reloadAll();
                        if (delegate != null) {
                            delegate.onBookmarksChanged();
                        }
                    }
            ).show();
        }
    }

    private void preloadStrippedThumbsAndResolveMessages() {
        List<LocalBookmarkEntry> all = manager.getBookmarksForChat(dialogId, topicId);
        if (all.isEmpty()) {
            return;
        }
        // 1. Pre-decode stripped thumbnails off UI thread (B8)
        final ArrayList<LocalBookmarkEntry> needStripped = new ArrayList<>();
        final ArrayList<Integer> missingMessageIds = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            LocalBookmarkEntry e = all.get(i);
            if (!e.strippedThumb.isEmpty() && strippedThumbCache.get(e.messageId) == null) {
                needStripped.add(e);
            }
            if (messageResolver != null) {
                MessageObject cached = messageCache.get(e.messageId);
                if (cached == null) {
                    MessageObject found = messageResolver.find(e.messageId);
                    if (found != null) {
                        messageCache.put(e.messageId, found);
                    } else if (needsMessageResolution(e)) {
                        missingMessageIds.add(e.messageId);
                    }
                }
            }
        }

        if (!needStripped.isEmpty()) {
            Utilities.globalQueue.postRunnable(() -> {
                HashMap<Integer, TLRPC.TL_photoStrippedSize> decoded = new HashMap<>(needStripped.size());
                for (int i = 0; i < needStripped.size(); i++) {
                    LocalBookmarkEntry entry = needStripped.get(i);
                    TLRPC.TL_photoStrippedSize size = BookmarkThumbHelper.decodeStrippedSize(entry);
                    if (size != null) {
                        decoded.put(entry.messageId, size);
                    }
                }
                if (!decoded.isEmpty()) {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (released) {
                            return;
                        }
                        for (Map.Entry<Integer, TLRPC.TL_photoStrippedSize> item : decoded.entrySet()) {
                            strippedThumbCache.put(item.getKey(), item.getValue());
                        }
                        if (adapter.getItemCount() > 0) {
                            adapter.notifyItemRangeChanged(0, adapter.getItemCount(), PAYLOAD_MEDIA_UPDATED);
                        }
                    });
                }
            });
        }

        // 2. Single batched fetch for missing messages (B2)
        if (!batchFetchRequested && messageResolver != null && !missingMessageIds.isEmpty()) {
            batchFetchRequested = true;
            messageResolver.request(missingMessageIds, (resolved, missing) -> {
                if (released) {
                    return;
                }
                for (Map.Entry<Integer, MessageObject> item : resolved.entrySet()) {
                    if (item.getValue() != null) {
                        messageCache.put(item.getKey(), item.getValue());
                        deletedMessageIds.remove(item.getKey());
                    }
                }
                deletedMessageIds.addAll(missing);
                if (adapter.getItemCount() > 0) {
                    adapter.notifyItemRangeChanged(0, adapter.getItemCount(), PAYLOAD_MEDIA_UPDATED);
                }
            });
        }
    }

    private static boolean needsMessageResolution(@NonNull LocalBookmarkEntry entry) {
        return entry.isVisualMedia()
                || entry.contentType == LocalBookmarkEntry.ContentType.FILE
                || entry.contentType == LocalBookmarkEntry.ContentType.LINK
                || entry.contentType == LocalBookmarkEntry.ContentType.VOICE_AUDIO;
    }

    @Nullable
    private MessageObject resolveMessage(int messageId) {
        MessageObject cached = messageCache.get(messageId);
        if (cached != null) {
            return cached;
        }
        if (messageResolver != null) {
            MessageObject found = messageResolver.find(messageId);
            if (found != null) {
                messageCache.put(messageId, found);
                return found;
            }
        }
        return null;
    }

    private void openMediaOrMessage(@NonNull LocalBookmarkEntry entry) {
        if (released || isDismissed()) {
            return;
        }
        MessageObject msg = resolveMessage(entry.messageId);
        if (msg != null && entry.isVisualMedia() && !DialogObject.isEncryptedDialog(dialogId)) {
            ArrayList<MessageObject> gallery = new ArrayList<>();
            for (int i = 0; i < listItems.size(); i++) {
                LocalBookmarkEntry e = listItems.get(i).entry;
                if (e != null && e.isVisualMedia()) {
                    MessageObject m = resolveMessage(e.messageId);
                    if (m != null) {
                        gallery.add(m);
                    }
                }
            }
            if (gallery.isEmpty()) {
                gallery.add(msg);
            }
            pendingOpenEntry = entry;
            pendingOpenMedia = msg;
            pendingOpenMediaList = gallery;
            dismiss();
            return;
        }
        pendingOpenEntry = entry;
        pendingOpenMedia = null;
        pendingOpenMediaList = null;
        dismiss();
    }

    private void jumpToMessage(@NonNull LocalBookmarkEntry entry) {
        if (released || isDismissed()) {
            return;
        }
        pendingOpenEntry = entry;
        pendingOpenMedia = null;
        pendingOpenMediaList = null;
        dismiss();
    }

    private void updateSortLabel() {
        boolean newest = sortOrder == LocalBookmarksManager.SortOrder.ADDED_DESC
                || sortOrder == LocalBookmarksManager.SortOrder.MESSAGE_DATE_DESC;
        sortLabelView.setText(LocaleController.getString(newest ? R.string.ProBookmarkSortShortNew : R.string.ProBookmarkSortShortOld));
    }

    private void reloadAll() {
        if (released) {
            return;
        }
        int totalCount = manager.getCountForChat(dialogId, topicId);
        countBadgeView.setText(String.valueOf(totalCount));
        countBadgeView.setVisibility(totalCount > 0 ? View.VISIBLE : View.GONE);
        clearAllButton.setVisibility(totalCount > 0 ? View.VISIBLE : View.GONE);
        rebuildFilterChips(totalCount, manager.getTypeCountsForChat(dialogId, topicId));
        reloadList();
    }

    private void rebuildFilterChips(int totalCount, @NonNull Map<LocalBookmarkEntry.ContentType, Integer> counts) {
        chipsRow.removeAllViews();
        Context ctx = getContext();
        int mediaCount = getCount(counts, LocalBookmarkEntry.ContentType.MEDIA);
        boolean mediaFirst = totalCount > 0 && mediaCount * 2 > totalCount;

        addChip(ctx, null, LocaleController.getString(R.string.ProBookmarkFilterAll), totalCount, true);
        if (mediaFirst) {
            addChip(ctx, LocalBookmarkEntry.ContentType.MEDIA, LocaleController.getString(R.string.ProBookmarkFilterMedia), mediaCount, false);
            addChip(ctx, LocalBookmarkEntry.ContentType.TEXT, LocaleController.getString(R.string.ProBookmarkFilterText), getCount(counts, LocalBookmarkEntry.ContentType.TEXT), false);
        } else {
            addChip(ctx, LocalBookmarkEntry.ContentType.TEXT, LocaleController.getString(R.string.ProBookmarkFilterText), getCount(counts, LocalBookmarkEntry.ContentType.TEXT), false);
            addChip(ctx, LocalBookmarkEntry.ContentType.MEDIA, LocaleController.getString(R.string.ProBookmarkFilterMedia), mediaCount, false);
        }
        addChip(ctx, LocalBookmarkEntry.ContentType.FILE, LocaleController.getString(R.string.ProBookmarkFilterFiles), getCount(counts, LocalBookmarkEntry.ContentType.FILE), false);
        addChip(ctx, LocalBookmarkEntry.ContentType.LINK, LocaleController.getString(R.string.ProBookmarkFilterLinks), getCount(counts, LocalBookmarkEntry.ContentType.LINK), false);
        addChip(ctx, LocalBookmarkEntry.ContentType.VOICE_AUDIO, LocaleController.getString(R.string.ProBookmarkFilterVoice), getCount(counts, LocalBookmarkEntry.ContentType.VOICE_AUDIO), false);
        int otherCount = getCount(counts, LocalBookmarkEntry.ContentType.OTHER);
        if (otherCount > 0 || selectedType == LocalBookmarkEntry.ContentType.OTHER) {
            addChip(ctx, LocalBookmarkEntry.ContentType.OTHER, LocaleController.getString(R.string.ProBookmarkFilterOther), otherCount, false);
        }
    }

    private static int getCount(@NonNull Map<LocalBookmarkEntry.ContentType, Integer> counts, @NonNull LocalBookmarkEntry.ContentType type) {
        Integer value = counts.get(type);
        return value != null ? value : 0;
    }

    private void addChip(
            @NonNull Context ctx,
            @Nullable LocalBookmarkEntry.ContentType type,
            @NonNull String label,
            int count,
            boolean alwaysEnabled
    ) {
        boolean selected = selectedType == type;
        boolean enabled = alwaysEnabled || selected || count > 0;
        int accent = Theme.getColor(Theme.key_featuredStickers_addButton, resourcesProvider);
        int bgColor = selected ? accent : Theme.getColor(Theme.key_dialogBackgroundGray, resourcesProvider);
        int pressedColor = selected
                ? Theme.getColor(Theme.key_featuredStickers_addButtonPressed, resourcesProvider)
                : Theme.getColor(Theme.key_listSelector, resourcesProvider);
        int textColor = selected
                ? Theme.getColor(Theme.key_featuredStickers_buttonText, resourcesProvider)
                : Theme.getColor(Theme.key_dialogTextBlack, resourcesProvider);

        TextView chip = new TextView(ctx);
        chip.setText(count > 0 && type != null ? (label + " · " + count) : label);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        chip.setTypeface(selected ? AndroidUtilities.bold() : null);
        chip.setTextColor(textColor);
        chip.setGravity(Gravity.CENTER);
        chip.setSingleLine(true);
        chip.setPadding(dp(12), dp(6), dp(12), dp(6));
        chip.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(16), bgColor, pressedColor));
        chip.setEnabled(enabled);
        chip.setAlpha(enabled ? 1f : 0.45f);
        chip.setOnClickListener(enabled ? v -> {
            if (released || selectedType == type) {
                return;
            }
            selectedType = type;
            reloadAll();
        } : null);
        chipsRow.addView(chip, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 32, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));
    }

    private void reloadList() {
        if (released) {
            return;
        }
        boolean wantGrid = selectedType == LocalBookmarkEntry.ContentType.MEDIA
                && !DialogObject.isEncryptedDialog(dialogId);
        if (wantGrid != isGridMode) {
            isGridMode = wantGrid;
            recyclerView.setLayoutManager(isGridMode ? gridLayoutManager : linearLayoutManager);
            recyclerView.setPadding(
                    isGridMode ? dp(4) : dp(12),
                    dp(6),
                    isGridMode ? dp(4) : dp(12),
                    dp(14)
            );
            recyclerView.getRecycledViewPool().clear();
        }

        List<LocalBookmarkEntry> filtered = manager.getBookmarksForChat(dialogId, topicId, searchQuery, selectedType, sortOrder);
        List<BookmarkDateGrouping.ListItem> newItems = BookmarkDateGrouping.groupByDate(
                filtered,
                sortOrder,
                System.currentTimeMillis(),
                TimeZone.getDefault()
        );

        final List<BookmarkDateGrouping.ListItem> oldItems = new ArrayList<>(listItems);
        DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override
            public int getOldListSize() {
                return oldItems.size();
            }

            @Override
            public int getNewListSize() {
                return newItems.size();
            }

            @Override
            public boolean areItemsTheSame(int oldItemPosition, int newItemPosition) {
                BookmarkDateGrouping.ListItem a = oldItems.get(oldItemPosition);
                BookmarkDateGrouping.ListItem b = newItems.get(newItemPosition);
                return a.isHeader == b.isHeader && a.stableId() == b.stableId();
            }

            @Override
            public boolean areContentsTheSame(int oldItemPosition, int newItemPosition) {
                BookmarkDateGrouping.ListItem a = oldItems.get(oldItemPosition);
                BookmarkDateGrouping.ListItem b = newItems.get(newItemPosition);
                if (a.isHeader && b.isHeader) {
                    return a.bucket == b.bucket;
                }
                return a.entry != null && a.entry.equals(b.entry);
            }
        });

        listItems.clear();
        listItems.addAll(newItems);
        diff.dispatchUpdatesTo(adapter);

        boolean isEmpty = filtered.isEmpty();
        recyclerView.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
        emptyContainer.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        if (isEmpty) {
            boolean hasActiveFilter = selectedType != null || !searchQuery.trim().isEmpty();
            if (selectedType == LocalBookmarkEntry.ContentType.MEDIA && searchQuery.trim().isEmpty()) {
                emptyTitleView.setText(LocaleController.getString(R.string.ProBookmarkEmptyMediaTitle));
                emptySubtitleView.setText(LocaleController.getString(R.string.ProBookmarkEmptyTypeHint));
            } else {
                emptyTitleView.setText(LocaleController.getString(hasActiveFilter ? R.string.ProBookmarkEmptyFilterTitle : R.string.ProBookmarkEmptyTitle));
                emptySubtitleView.setText(LocaleController.getString(hasActiveFilter ? R.string.ProBookmarkEmptyFilterSubtitle : R.string.ProBookmarkEmptyTypeHint));
            }
            resetFilterButton.setVisibility(hasActiveFilter ? View.VISIBLE : View.GONE);
        }
    }

    private void showSortDialog() {
        if (released) {
            return;
        }
        dismissSubDialog();
        final LocalBookmarksManager.SortOrder[] orders = new LocalBookmarksManager.SortOrder[]{
                LocalBookmarksManager.SortOrder.ADDED_DESC,
                LocalBookmarksManager.SortOrder.ADDED_ASC,
                LocalBookmarksManager.SortOrder.MESSAGE_DATE_DESC,
                LocalBookmarksManager.SortOrder.MESSAGE_DATE_ASC
        };
        CharSequence[] labels = new CharSequence[]{
                LocaleController.getString(R.string.ProBookmarkSortAddedDesc),
                LocaleController.getString(R.string.ProBookmarkSortAddedAsc),
                LocaleController.getString(R.string.ProBookmarkSortMsgDesc),
                LocaleController.getString(R.string.ProBookmarkSortMsgAsc)
        };
        AlertDialog.Builder builder = new AlertDialog.Builder(getContext(), resourcesProvider);
        builder.setTitle(LocaleController.getString(R.string.ProBookmarkSortTitle));
        builder.setItems(labels, (d, which) -> {
            if (released || which < 0 || which >= orders.length) {
                return;
            }
            sortOrder = orders[which];
            updateSortLabel();
            reloadList();
        });
        activeSubDialog = builder.create();
        activeSubDialog.show();
    }

    private void showEntryActions(@NonNull LocalBookmarkEntry entry) {
        if (released) {
            return;
        }
        dismissSubDialog();
        CharSequence[] items = new CharSequence[]{
                LocaleController.getString(R.string.ProBookmarkJumpToMessage),
                LocaleController.getString(entry.note.isEmpty() ? R.string.ProBookmarkAddNote : R.string.ProBookmarkEditNote),
                LocaleController.getString(R.string.ProBookmarkRemove)
        };
        int[] icons = new int[]{
                R.drawable.msg_message,
                R.drawable.msg_edit,
                R.drawable.msg_delete
        };
        AlertDialog.Builder builder = new AlertDialog.Builder(getContext(), resourcesProvider);
        builder.setItems(items, icons, (d, which) -> {
            if (released) {
                return;
            }
            if (which == 0) {
                jumpToMessage(entry);
            } else if (which == 1) {
                Activity act = getOwnerActivity();
                if (act == null) {
                    act = AndroidUtilities.findActivity(getContext());
                }
                dismissSubDialog();
                activeSubDialog = showNoteEditorDialog(act, account, entry, resourcesProvider, () -> {
                    if (!released) {
                        reloadAll();
                        if (delegate != null) {
                            delegate.onBookmarksChanged();
                        }
                    }
                });
            } else if (which == 2) {
                removeBookmarkWithUndo(entry);
            }
        });
        activeSubDialog = builder.create();
        activeSubDialog.setItemColor(2, Theme.getColor(Theme.key_text_RedRegular, resourcesProvider), Theme.getColor(Theme.key_text_RedRegular, resourcesProvider));
        activeSubDialog.show();
    }

    private void confirmClearAll() {
        if (released) {
            return;
        }
        int total = manager.getCountForChat(dialogId, topicId);
        if (total <= 0) {
            return;
        }
        dismissSubDialog();
        AlertDialog.Builder builder = new AlertDialog.Builder(getContext(), resourcesProvider);
        builder.setTitle(LocaleController.getString(R.string.ProBookmarkClearAll));
        builder.setMessage(LocaleController.formatString(R.string.ProBookmarkClearAllConfirm, total));
        builder.setPositiveButton(LocaleController.getString(R.string.Delete), (d, which) -> {
            if (released) {
                return;
            }
            manager.clearChatBookmarks(dialogId, topicId);
            selectedType = null;
            reloadAll();
            if (delegate != null) {
                delegate.onBookmarksChanged();
            }
        });
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        activeSubDialog = builder.create();
        activeSubDialog.show();
        View button = activeSubDialog.getButton(DialogInterface.BUTTON_POSITIVE);
        if (button instanceof TextView) {
            ((TextView) button).setTextColor(Theme.getColor(Theme.key_text_RedRegular, resourcesProvider));
        }
    }

    private void dismissSubDialog() {
        if (activeSubDialog != null) {
            try {
                activeSubDialog.dismiss();
            } catch (Exception ignored) {
            }
            activeSubDialog = null;
        }
    }

    @Override
    public void dismissInternal() {
        if (released) {
            return;
        }
        released = true;
        if (heightAnimator != null) {
            heightAnimator.cancel();
            heightAnimator = null;
        }
        dismissSubDialog();
        AndroidUtilities.hideKeyboard(searchEditText);
        searchEditText.removeTextChangedListener(searchWatcher);
        searchClearButton.setOnClickListener(null);
        clearAllButton.setOnClickListener(null);
        resetFilterButton.setOnClickListener(null);

        LocalBookmarkEntry entryToOpen = pendingOpenEntry;
        MessageObject mediaToOpen = pendingOpenMedia;
        ArrayList<MessageObject> mediaListToOpen = pendingOpenMediaList;
        Delegate callback = entryToOpen != null ? delegate : null;
        pendingOpenEntry = null;
        pendingOpenMedia = null;
        pendingOpenMediaList = null;
        delegate = null;
        messageResolver = null;

        setDelegate(null);
        setOnHideListener(null);
        setOnDismissListener((DialogInterface.OnDismissListener) null);
        setOnCancelListener(null);
        setOnShowListener(null);

        recyclerView.stopScroll();
        recyclerView.setAdapter(null);
        recyclerView.getRecycledViewPool().clear();
        listItems.clear();
        messageCache.evictAll();
        strippedThumbCache.evictAll();
        deletedMessageIds.clear();
        chipsRow.removeAllViews();
        setCustomView(null);

        try {
            super.dismissInternal();
        } finally {
            resourcesProvider = null;
        }

        if (callback != null && entryToOpen != null) {
            if (mediaToOpen != null && mediaListToOpen != null) {
                callback.onOpenMedia(entryToOpen, mediaToOpen, mediaListToOpen);
            } else {
                callback.onOpenMessage(entryToOpen);
            }
        }
    }

    private final class BookmarkAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        @Override
        public long getItemId(int position) {
            if (position < 0 || position >= listItems.size()) {
                return RecyclerView.NO_ID;
            }
            return listItems.get(position).stableId();
        }

        @Override
        public int getItemViewType(int position) {
            BookmarkDateGrouping.ListItem item = listItems.get(position);
            if (item.isHeader) {
                return VIEW_TYPE_HEADER;
            }
            return isGridMode ? VIEW_TYPE_MEDIA_TILE : VIEW_TYPE_LIST_CARD;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Context ctx = parent.getContext();
            View view;
            if (viewType == VIEW_TYPE_HEADER) {
                view = new BookmarkCells.SectionHeaderView(ctx, resourcesProvider);
            } else if (viewType == VIEW_TYPE_MEDIA_TILE) {
                view = new BookmarkCells.BookmarkMediaGridTile(ctx, resourcesProvider);
            } else {
                view = new BookmarkCells.BookmarkListCardView(ctx, resourcesProvider);
            }
            return new RecyclerView.ViewHolder(view) {};
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            BookmarkDateGrouping.ListItem item = listItems.get(position);
            if (item.isHeader && item.bucket != null) {
                ((BookmarkCells.SectionHeaderView) holder.itemView).bind(item.bucket);
                return;
            }
            LocalBookmarkEntry entry = item.entry;
            if (entry == null) {
                return;
            }
            MessageObject msg = resolveMessage(entry.messageId);
            TLRPC.TL_photoStrippedSize stripped = strippedThumbCache.get(entry.messageId);
            boolean isDeleted = deletedMessageIds.contains(entry.messageId);

            if (holder.getItemViewType() == VIEW_TYPE_MEDIA_TILE) {
                BookmarkCells.BookmarkMediaGridTile tile = (BookmarkCells.BookmarkMediaGridTile) holder.itemView;
                tile.bind(entry, msg, stripped, isDeleted);
                tile.setOnClickListener(v -> openMediaOrMessage(entry));
                tile.setOnLongClickListener(v -> {
                    showEntryActions(entry);
                    return true;
                });
            } else {
                BookmarkCells.BookmarkListCardView card = (BookmarkCells.BookmarkListCardView) holder.itemView;
                card.bind(entry, msg, stripped, isDeleted, v -> openMediaOrMessage(entry));
                card.setOnClickListener(v -> jumpToMessage(entry));
                card.setOnLongClickListener(v -> {
                    showEntryActions(entry);
                    return true;
                });
                card.menuButton.setOnClickListener(v -> showEntryActions(entry));
                card.removeDeletedButton.setOnClickListener(v -> removeBookmarkWithUndo(entry));
            }
        }

        @Override
        public int getItemCount() {
            return listItems.size();
        }
    }

    static int iconForType(@NonNull LocalBookmarkEntry.ContentType type) {
        switch (type) {
            case MEDIA:
                return R.drawable.msg_photos;
            case FILE:
                return R.drawable.msg_view_file;
            case LINK:
                return R.drawable.msg_link;
            case VOICE_AUDIO:
                return R.drawable.msg_filled_data_voice;
            case TEXT:
                return R.drawable.msg_list;
            case OTHER:
            default:
                return R.drawable.msg_fave;
        }
    }

    @NonNull
    public static String labelForType(@NonNull LocalBookmarkEntry.ContentType type) {
        switch (type) {
            case MEDIA:
                return LocaleController.getString(R.string.ProBookmarkTypeMedia);
            case FILE:
                return LocaleController.getString(R.string.ProBookmarkTypeFile);
            case LINK:
                return LocaleController.getString(R.string.ProBookmarkTypeLink);
            case VOICE_AUDIO:
                return LocaleController.getString(R.string.ProBookmarkTypeVoice);
            case TEXT:
            case OTHER:
            default:
                return LocaleController.getString(R.string.ProBookmarkTypeMessage);
        }
    }
}
