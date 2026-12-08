package tw.nekomimi.nekogram.bookmarks;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Bottom sheet displaying private local bookmarks ("personal pins") for a single chat or topic.
 */
public final class LocalBookmarksSheet extends BottomSheet {

    public interface Delegate {
        void onOpenMessage(@NonNull LocalBookmarkEntry entry);
        void onBookmarksChanged();
    }

    private final int account;
    private final long dialogId;
    private final long topicId;
    private final LocalBookmarksManager manager;

    @Nullable
    private Delegate delegate;
    @Nullable
    private LocalBookmarkEntry pendingOpenEntry;
    @Nullable
    private AlertDialog activeSubDialog;

    private final ArrayList<LocalBookmarkEntry> visibleEntries = new ArrayList<>();
    private final TextView countBadgeView;
    private final TextView sortLabelView;
    private final ImageView clearAllButton;
    private final EditTextBoldCursor searchEditText;
    private final ImageView searchClearButton;
    private final TextWatcher searchWatcher;
    private final LinearLayout chipsRow;
    private final RecyclerView recyclerView;
    private final BookmarkAdapter adapter;
    private final LinearLayout emptyContainer;
    private final TextView emptyTitleView;
    private final TextView emptySubtitleView;
    private final TextView resetFilterButton;

    @Nullable
    private LocalBookmarkEntry.ContentType selectedType;
    @NonNull
    private LocalBookmarksManager.SortOrder sortOrder = LocalBookmarksManager.SortOrder.ADDED_DESC;
    @NonNull
    private String searchQuery = "";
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
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || dialogId == 0L) {
            return null;
        }
        LocalBookmarksSheet sheet = new LocalBookmarksSheet(activity, account, dialogId, topicId, resourcesProvider, delegate);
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
            @Nullable Delegate delegate
    ) {
        super(activity, true, resourcesProvider);
        this.account = account;
        this.dialogId = dialogId;
        this.topicId = topicId;
        this.manager = LocalBookmarksManager.getInstance(account);
        this.delegate = delegate;

        setApplyTopPadding(false);
        setApplyBottomPadding(false);
        int bgColor = Theme.getColor(Theme.key_dialogBackground, this.resourcesProvider);
        fixNavigationBar(bgColor);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bgColor);

        // Drag handle
        View handle = new View(activity);
        handle.setBackground(Theme.createRoundRectDrawable(dp(2), Theme.getColor(Theme.key_sheet_scrollUp, this.resourcesProvider)));
        root.addView(handle, LayoutHelper.createLinear(36, 4, Gravity.CENTER_HORIZONTAL, 0, 10, 0, 6));

        // Header row
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(18), dp(6), dp(12), dp(8));

        TextView titleView = new TextView(activity);
        titleView.setText(LocaleController.getString(R.string.ProBookmarkSheetTitle));
        titleView.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, this.resourcesProvider));
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 19);
        titleView.setTypeface(AndroidUtilities.bold());
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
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
        int maxListHeight = AndroidUtilities.displaySize.y > 0
                ? Math.max(dp(260), (int) (AndroidUtilities.displaySize.y * 0.58f))
                : dp(420);
        FrameLayout listContainer = new FrameLayout(activity);

        recyclerView = new RecyclerView(activity);
        recyclerView.setLayoutManager(new LinearLayoutManager(activity));
        recyclerView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        recyclerView.setClipToPadding(false);
        recyclerView.setPadding(dp(12), dp(8), dp(12), dp(14));
        adapter = new BookmarkAdapter();
        recyclerView.setAdapter(adapter);
        listContainer.addView(recyclerView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, maxListHeight));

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

        listContainer.addView(emptyContainer, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, maxListHeight));
        root.addView(listContainer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        setCustomView(root);
        updateSortLabel();
        reloadAll();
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
        addChip(ctx, null, LocaleController.getString(R.string.ProBookmarkFilterAll), totalCount, true);
        addChip(ctx, LocalBookmarkEntry.ContentType.TEXT, LocaleController.getString(R.string.ProBookmarkFilterText), getCount(counts, LocalBookmarkEntry.ContentType.TEXT), false);
        addChip(ctx, LocalBookmarkEntry.ContentType.MEDIA, LocaleController.getString(R.string.ProBookmarkFilterMedia), getCount(counts, LocalBookmarkEntry.ContentType.MEDIA), false);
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
        List<LocalBookmarkEntry> items = manager.getBookmarksForChat(dialogId, topicId, searchQuery, selectedType, sortOrder);
        visibleEntries.clear();
        visibleEntries.addAll(items);
        adapter.notifyDataSetChanged();

        boolean isEmpty = visibleEntries.isEmpty();
        recyclerView.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
        emptyContainer.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        if (isEmpty) {
            boolean hasActiveFilter = selectedType != null || !searchQuery.trim().isEmpty();
            emptyTitleView.setText(LocaleController.getString(hasActiveFilter ? R.string.ProBookmarkEmptyFilterTitle : R.string.ProBookmarkEmptyTitle));
            emptySubtitleView.setText(LocaleController.getString(hasActiveFilter ? R.string.ProBookmarkEmptyFilterSubtitle : R.string.ProBookmarkEmptySubtitle));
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
                LocaleController.getString(entry.note.isEmpty() ? R.string.ProBookmarkAddNote : R.string.ProBookmarkEditNote),
                LocaleController.getString(R.string.ProBookmarkRemove)
        };
        int[] icons = new int[]{
                R.drawable.msg_edit,
                R.drawable.msg_delete
        };
        AlertDialog.Builder builder = new AlertDialog.Builder(getContext(), resourcesProvider);
        builder.setItems(items, icons, (d, which) -> {
            if (released) {
                return;
            }
            if (which == 0) {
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
            } else if (which == 1) {
                manager.remove(entry.dialogId, entry.topicId, entry.messageId);
                reloadAll();
                if (delegate != null) {
                    delegate.onBookmarksChanged();
                }
            }
        });
        activeSubDialog = builder.create();
        activeSubDialog.setItemColor(1, Theme.getColor(Theme.key_text_RedRegular, resourcesProvider), Theme.getColor(Theme.key_text_RedRegular, resourcesProvider));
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
        dismissSubDialog();
        AndroidUtilities.hideKeyboard(searchEditText);
        searchEditText.removeTextChangedListener(searchWatcher);
        searchClearButton.setOnClickListener(null);
        clearAllButton.setOnClickListener(null);
        resetFilterButton.setOnClickListener(null);

        LocalBookmarkEntry entryToOpen = pendingOpenEntry;
        Delegate callback = entryToOpen != null ? delegate : null;
        pendingOpenEntry = null;
        delegate = null;

        setDelegate(null);
        setOnHideListener(null);
        setOnDismissListener((DialogInterface.OnDismissListener) null);
        setOnCancelListener(null);
        setOnShowListener(null);

        recyclerView.stopScroll();
        recyclerView.setAdapter(null);
        recyclerView.getRecycledViewPool().clear();
        visibleEntries.clear();
        chipsRow.removeAllViews();
        setCustomView(null);

        try {
            super.dismissInternal();
        } finally {
            resourcesProvider = null;
        }

        if (callback != null && entryToOpen != null) {
            callback.onOpenMessage(entryToOpen);
        }
    }

    private final class BookmarkAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new RecyclerView.ViewHolder(new BookmarkCardView(parent.getContext(), resourcesProvider)) {};
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            LocalBookmarkEntry entry = visibleEntries.get(position);
            BookmarkCardView card = (BookmarkCardView) holder.itemView;
            card.bind(entry);
            card.setOnClickListener(v -> {
                if (!released && !isDismissed()) {
                    pendingOpenEntry = entry;
                    dismiss();
                }
            });
            card.setOnLongClickListener(v -> {
                showEntryActions(entry);
                return true;
            });
            card.menuButton.setOnClickListener(v -> showEntryActions(entry));
        }

        @Override
        public int getItemCount() {
            return visibleEntries.size();
        }
    }

    private static final class BookmarkCardView extends LinearLayout {
        private final ImageView typeIconView;
        private final TextView senderView;
        private final TextView dateView;
        private final TextView previewView;
        private final TextView noteView;
        final ImageView menuButton;

        BookmarkCardView(@NonNull Context context, @Nullable Theme.ResourcesProvider resourcesProvider) {
            super(context);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.TOP);
            setPadding(dp(12), dp(10), dp(6), dp(10));

            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(6);
            setLayoutParams(lp);

            int cardBg = Theme.getColor(Theme.key_dialogBackgroundGray, resourcesProvider);
            int selector = Theme.getColor(Theme.key_listSelector, resourcesProvider);
            int accent = Theme.getColor(Theme.key_featuredStickers_addButton, resourcesProvider);
            setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(12), cardBg, selector));

            typeIconView = new ImageView(context);
            typeIconView.setScaleType(ImageView.ScaleType.CENTER);
            typeIconView.setBackground(Theme.createRoundRectDrawable(dp(18), Theme.multAlpha(accent, 0.14f)));
            typeIconView.setColorFilter(new PorterDuffColorFilter(accent, PorterDuff.Mode.MULTIPLY));
            addView(typeIconView, LayoutHelper.createLinear(36, 36, Gravity.TOP, 0, 2, 12, 0));

            LinearLayout body = new LinearLayout(context);
            body.setOrientation(LinearLayout.VERTICAL);

            LinearLayout topRow = new LinearLayout(context);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            senderView = new TextView(context);
            senderView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
            senderView.setTypeface(AndroidUtilities.bold());
            senderView.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, resourcesProvider));
            senderView.setSingleLine(true);
            senderView.setEllipsize(TextUtils.TruncateAt.END);
            topRow.addView(senderView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));

            dateView = new TextView(context);
            dateView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            dateView.setTextColor(Theme.getColor(Theme.key_dialogTextGray3, resourcesProvider));
            dateView.setSingleLine(true);
            topRow.addView(dateView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));

            body.addView(topRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            previewView = new TextView(context);
            previewView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            previewView.setTextColor(Theme.getColor(Theme.key_dialogTextGray2, resourcesProvider));
            previewView.setMaxLines(2);
            previewView.setEllipsize(TextUtils.TruncateAt.END);
            body.addView(previewView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 3, 0, 0));

            noteView = new TextView(context);
            noteView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            noteView.setTextColor(accent);
            noteView.setMaxLines(2);
            noteView.setEllipsize(TextUtils.TruncateAt.END);
            noteView.setPadding(dp(8), dp(3), dp(8), dp(3));
            noteView.setBackground(Theme.createRoundRectDrawable(dp(8), Theme.multAlpha(accent, 0.12f)));
            noteView.setVisibility(View.GONE);
            body.addView(noteView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 0));

            addView(body, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

            menuButton = new ImageView(context);
            menuButton.setScaleType(ImageView.ScaleType.CENTER);
            menuButton.setImageResource(R.drawable.ic_ab_other);
            menuButton.setColorFilter(new PorterDuffColorFilter(Theme.getColor(Theme.key_dialogIcon, resourcesProvider), PorterDuff.Mode.MULTIPLY));
            menuButton.setBackground(Theme.createSelectorDrawable(selector, 1));
            menuButton.setContentDescription(LocaleController.getString(R.string.ProBookmarkMoreActions));
            addView(menuButton, LayoutHelper.createLinear(34, 34, Gravity.TOP, 2, 0, 0, 0));
        }

        void bind(@NonNull LocalBookmarkEntry entry) {
            typeIconView.setImageResource(iconForType(entry.contentType));
            senderView.setText(entry.senderName.isEmpty() ? labelForType(entry.contentType) : entry.senderName);
            dateView.setText(entry.messageDate > 0 ? LocaleController.formatDate(entry.messageDate) : "");
            previewView.setText(entry.previewText.isEmpty() ? labelForType(entry.contentType) : entry.previewText);
            if (entry.note.isEmpty()) {
                noteView.setVisibility(View.GONE);
                noteView.setText("");
            } else {
                noteView.setVisibility(View.VISIBLE);
                noteView.setText(entry.note);
            }
        }
    }

    private static int iconForType(@NonNull LocalBookmarkEntry.ContentType type) {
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
