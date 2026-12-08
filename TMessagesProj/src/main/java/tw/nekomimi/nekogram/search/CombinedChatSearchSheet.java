package tw.nekomimi.nekogram.search;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AlertsCreator;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.Switch;

import java.util.TimeZone;

/**
 * Bottom sheet for composing combined in-chat search filters simultaneously:
 * exact phrase, forwarded-only, sender, content type, and date range presets/custom pickers.
 */
public final class CombinedChatSearchSheet extends BottomSheet {

    private static final long MIN_TELEGRAM_DATE_MS = 1375315200000L; // Aug 2013

    public interface Delegate {
        void onApplyFilters(@NonNull CombinedChatSearchQuery query);
        void onPickAuthor(@NonNull CombinedChatSearchQuery draftQuery);
    }

    @Nullable
    private Delegate delegate;
    @NonNull
    private CombinedChatSearchQuery draftQuery;

    private final TextView resetHeaderButton;
    private final Switch exactPhraseSwitch;
    private final Switch forwardedSwitch;
    @Nullable
    private final TextView authorValueView;
    @Nullable
    private final ImageView authorClearView;
    private final ChipFlowLayout mediaChipsLayout;
    private final ChipFlowLayout presetChipsLayout;
    private final TextView dateFromValueView;
    private final ImageView dateFromClearView;
    private final TextView dateToValueView;
    private final ImageView dateToClearView;
    private final TextView applyButton;

    @Nullable
    private BottomSheet activeCalendarSheet;
    @Nullable
    private CombinedChatSearchQuery pendingApplyQuery;
    @Nullable
    private CombinedChatSearchQuery pendingPickAuthorQuery;
    private boolean released;

    @Nullable
    public static CombinedChatSearchSheet show(
            @Nullable Activity activity,
            @NonNull CombinedChatSearchQuery initialQuery,
            boolean canFilterBySender,
            @Nullable Theme.ResourcesProvider resourcesProvider,
            @Nullable Delegate delegate
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return null;
        }
        CombinedChatSearchSheet sheet = new CombinedChatSearchSheet(activity, initialQuery, canFilterBySender, resourcesProvider, delegate);
        sheet.show();
        return sheet;
    }

    private CombinedChatSearchSheet(
            @NonNull Activity activity,
            @NonNull CombinedChatSearchQuery initialQuery,
            boolean canFilterBySender,
            @Nullable Theme.ResourcesProvider resourcesProvider,
            @Nullable Delegate delegate
    ) {
        super(activity, false, resourcesProvider);
        this.draftQuery = initialQuery;
        this.delegate = delegate;

        setApplyTopPadding(false);
        setApplyBottomPadding(false);
        int bgColor = Theme.getColor(Theme.key_dialogBackground, this.resourcesProvider);
        fixNavigationBar(bgColor);

        int accent = Theme.getColor(Theme.key_featuredStickers_addButton, this.resourcesProvider);
        int accentPressed = Theme.getColor(Theme.key_featuredStickers_addButtonPressed, this.resourcesProvider);
        int textPrimary = Theme.getColor(Theme.key_dialogTextBlack, this.resourcesProvider);
        int textSecondary = Theme.getColor(Theme.key_dialogTextGray3, this.resourcesProvider);
        int surfaceColor = Theme.getColor(Theme.key_dialogBackgroundGray, this.resourcesProvider);
        int selectorColor = Theme.getColor(Theme.key_listSelector, this.resourcesProvider);
        int iconColor = Theme.getColor(Theme.key_dialogIcon, this.resourcesProvider);
        int dividerColor = Theme.getColor(Theme.key_divider, this.resourcesProvider);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bgColor);

        // Drag handle
        View handle = new View(activity);
        handle.setBackground(Theme.createRoundRectDrawable(dp(2), Theme.getColor(Theme.key_sheet_scrollUp, this.resourcesProvider)));
        root.addView(handle, LayoutHelper.createLinear(36, 4, Gravity.CENTER_HORIZONTAL, 0, 10, 0, 6));

        // Header
        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(20), dp(6), dp(14), dp(10));

        TextView titleView = new TextView(activity);
        titleView.setText(LocaleController.getString(R.string.ProSearchFiltersTitle));
        titleView.setTextColor(textPrimary);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 19);
        titleView.setTypeface(AndroidUtilities.bold());
        header.addView(titleView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL));

        resetHeaderButton = new TextView(activity);
        resetHeaderButton.setText(LocaleController.getString(R.string.ProSearchReset));
        resetHeaderButton.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        resetHeaderButton.setTypeface(AndroidUtilities.bold());
        resetHeaderButton.setTextColor(Theme.getColor(Theme.key_text_RedRegular, this.resourcesProvider));
        resetHeaderButton.setPadding(dp(10), dp(6), dp(10), dp(6));
        resetHeaderButton.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(8), 0, selectorColor));
        resetHeaderButton.setOnClickListener(v -> {
            if (released) return;
            draftQuery = draftQuery.clearFiltersKeepingText();
            refreshUi(true);
        });
        header.addView(resetHeaderButton, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));

        root.addView(header, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        View topDivider = new View(activity);
        topDivider.setBackgroundColor(dividerColor);
        root.addView(topDivider, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));

        // Scrollable content
        ScrollView scrollView = new ScrollView(activity);
        scrollView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scrollView.setVerticalScrollBarEnabled(false);

        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18), dp(12), dp(18), dp(12));

        // Section: Options
        content.addView(createSectionHeader(activity, LocaleController.getString(R.string.ProSearchSectionOptions), accent),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 6));

        exactPhraseSwitch = createNonClickableSwitch(activity);
        content.addView(createToggleRow(
                activity,
                LocaleController.getString(R.string.ProSearchExactPhrase),
                LocaleController.getString(R.string.ProSearchExactPhraseHint),
                exactPhraseSwitch,
                textPrimary,
                textSecondary,
                surfaceColor,
                selectorColor,
                () -> {
                    boolean next = !draftQuery.hasExactPhraseActive();
                    if (!next && CombinedChatSearchFilter.parseQuery(draftQuery.rawText, false).hasExactPhrases()) {
                        draftQuery = draftQuery.withRawText(CombinedChatSearchFilter.stripQuotes(draftQuery.rawText)).withExactPhrase(false);
                    } else {
                        draftQuery = draftQuery.withExactPhrase(next);
                    }
                    refreshUi(true);
                }
        ), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        forwardedSwitch = createNonClickableSwitch(activity);
        content.addView(createToggleRow(
                activity,
                LocaleController.getString(R.string.ProSearchForwardedOnly),
                LocaleController.getString(R.string.ProSearchForwardedOnlyHint),
                forwardedSwitch,
                textPrimary,
                textSecondary,
                surfaceColor,
                selectorColor,
                () -> {
                    draftQuery = draftQuery.withForwardedOnly(!draftQuery.forwardedOnly);
                    refreshUi(true);
                }
        ), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 14));

        // Section: Author (groups / supergroups)
        if (canFilterBySender) {
            content.addView(createSectionHeader(activity, LocaleController.getString(R.string.ProSearchSectionAuthor), accent),
                    LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 6));

            LinearLayout authorRow = new LinearLayout(activity);
            authorRow.setOrientation(LinearLayout.HORIZONTAL);
            authorRow.setGravity(Gravity.CENTER_VERTICAL);
            authorRow.setPadding(dp(12), dp(10), dp(8), dp(10));
            authorRow.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(12), surfaceColor, selectorColor));
            authorRow.setOnClickListener(v -> {
                if (!released && !isDismissed()) {
                    pendingPickAuthorQuery = draftQuery;
                    dismiss();
                }
            });

            ImageView userIcon = new ImageView(activity);
            userIcon.setImageResource(R.drawable.msg_usersearch);
            userIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            userIcon.setColorFilter(new PorterDuffColorFilter(iconColor, PorterDuff.Mode.MULTIPLY));
            authorRow.addView(userIcon, LayoutHelper.createLinear(22, 22, Gravity.CENTER_VERTICAL, 0, 0, 12, 0));

            LinearLayout authorTextCol = new LinearLayout(activity);
            authorTextCol.setOrientation(LinearLayout.VERTICAL);

            authorValueView = new TextView(activity);
            authorValueView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            authorValueView.setTypeface(AndroidUtilities.bold());
            authorValueView.setSingleLine(true);
            authorValueView.setEllipsize(TextUtils.TruncateAt.END);
            authorTextCol.addView(authorValueView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            TextView authorSub = new TextView(activity);
            authorSub.setText(LocaleController.getString(R.string.ProSearchAuthorPickHint));
            authorSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            authorSub.setTextColor(textSecondary);
            authorSub.setSingleLine(true);
            authorSub.setEllipsize(TextUtils.TruncateAt.END);
            authorTextCol.addView(authorSub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 1, 0, 0));

            authorRow.addView(authorTextCol, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL));

            authorClearView = new ImageView(activity);
            authorClearView.setImageResource(R.drawable.msg_close);
            authorClearView.setScaleType(ImageView.ScaleType.CENTER);
            authorClearView.setColorFilter(new PorterDuffColorFilter(iconColor, PorterDuff.Mode.MULTIPLY));
            authorClearView.setBackground(Theme.createSelectorDrawable(selectorColor, 1));
            authorClearView.setOnClickListener(v -> {
                if (released) return;
                draftQuery = draftQuery.withFromPeer(0L, "");
                refreshUi(false);
            });
            authorRow.addView(authorClearView, LayoutHelper.createLinear(32, 32, Gravity.CENTER_VERTICAL));

            content.addView(authorRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 14));
        } else {
            authorValueView = null;
            authorClearView = null;
        }

        // Section: Content type
        content.addView(createSectionHeader(activity, LocaleController.getString(R.string.ProSearchSectionType), accent),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        mediaChipsLayout = new ChipFlowLayout(activity, dp(8), dp(8));
        content.addView(mediaChipsLayout, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 16));

        // Section: Date range
        content.addView(createSectionHeader(activity, LocaleController.getString(R.string.ProSearchSectionDate), accent),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        presetChipsLayout = new ChipFlowLayout(activity, dp(8), dp(8));
        content.addView(presetChipsLayout, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));

        LinearLayout dateRow = new LinearLayout(activity);
        dateRow.setOrientation(LinearLayout.HORIZONTAL);

        dateFromValueView = new TextView(activity);
        dateFromClearView = new ImageView(activity);
        dateRow.addView(createDateButton(
                activity,
                LocaleController.getString(R.string.ProSearchDateFrom),
                dateFromValueView,
                dateFromClearView,
                textPrimary,
                textSecondary,
                iconColor,
                surfaceColor,
                selectorColor,
                () -> openDatePicker(true),
                () -> {
                    draftQuery = draftQuery.withDateRange(0, draftQuery.dateToSec);
                    refreshUi(false);
                }
        ), LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 5, 0));

        dateToValueView = new TextView(activity);
        dateToClearView = new ImageView(activity);
        dateRow.addView(createDateButton(
                activity,
                LocaleController.getString(R.string.ProSearchDateTo),
                dateToValueView,
                dateToClearView,
                textPrimary,
                textSecondary,
                iconColor,
                surfaceColor,
                selectorColor,
                () -> openDatePicker(false),
                () -> {
                    draftQuery = draftQuery.withDateRange(draftQuery.dateFromSec, 0);
                    refreshUi(false);
                }
        ), LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 5, 0, 0, 0));

        content.addView(dateRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 4));

        scrollView.addView(content, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        int maxScrollHeight = AndroidUtilities.displaySize.y > 0
                ? (int) (AndroidUtilities.displaySize.y * 0.62f)
                : dp(460);
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scrollLp.weight = 1f;
        root.addView(scrollView, scrollLp);
        scrollView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b - t > maxScrollHeight) {
                ViewGroup.LayoutParams lp = v.getLayoutParams();
                if (lp.height != maxScrollHeight) {
                    lp.height = maxScrollHeight;
                    v.setLayoutParams(lp);
                }
            }
        });

        // Bottom apply bar
        View bottomDivider = new View(activity);
        bottomDivider.setBackgroundColor(dividerColor);
        root.addView(bottomDivider, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1));

        applyButton = new TextView(activity);
        applyButton.setGravity(Gravity.CENTER);
        applyButton.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        applyButton.setTypeface(AndroidUtilities.bold());
        applyButton.setTextColor(Theme.getColor(Theme.key_featuredStickers_buttonText, this.resourcesProvider));
        applyButton.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(12), accent, accentPressed));
        applyButton.setOnClickListener(v -> {
            if (!released && !isDismissed()) {
                pendingApplyQuery = draftQuery;
                dismiss();
            }
        });
        root.addView(applyButton, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48, 16, 12, 16, 14));

        setCustomView(root);
        refreshUi(false);
    }

    private Switch createNonClickableSwitch(@NonNull Context context) {
        Switch sw = new Switch(context, resourcesProvider);
        sw.setClickable(false);
        sw.setFocusable(false);
        sw.setColors(Theme.key_switchTrack, Theme.key_switchTrackChecked, Theme.key_dialogBackground, Theme.key_dialogBackground);
        return sw;
    }

    private TextView createSectionHeader(@NonNull Context context, @NonNull String title, int color) {
        TextView tv = new TextView(context);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(color);
        return tv;
    }

    private LinearLayout createToggleRow(
            @NonNull Context context,
            @NonNull String title,
            @NonNull String subtitle,
            @NonNull Switch sw,
            int textPrimary,
            int textSecondary,
            int surfaceColor,
            int selectorColor,
            @NonNull Runnable onToggle
    ) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(12), surfaceColor, selectorColor));
        row.setOnClickListener(v -> {
            if (!released) {
                onToggle.run();
            }
        });

        LinearLayout textCol = new LinearLayout(context);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView titleTv = new TextView(context);
        titleTv.setText(title);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        titleTv.setTypeface(AndroidUtilities.bold());
        titleTv.setTextColor(textPrimary);
        textCol.addView(titleTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        TextView subTv = new TextView(context);
        subTv.setText(subtitle);
        subTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        subTv.setTextColor(textSecondary);
        textCol.addView(subTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 1, 0, 0));

        row.addView(textCol, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 0, 0, 10, 0));
        row.addView(sw, LayoutHelper.createLinear(37, 20, Gravity.CENTER_VERTICAL));
        return row;
    }

    private LinearLayout createDateButton(
            @NonNull Context context,
            @NonNull String label,
            @NonNull TextView valueView,
            @NonNull ImageView clearView,
            int textPrimary,
            int textSecondary,
            int iconColor,
            int surfaceColor,
            int selectorColor,
            @NonNull Runnable onPick,
            @NonNull Runnable onClear
    ) {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(12), dp(9), dp(6), dp(9));
        box.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(12), surfaceColor, selectorColor));
        box.setOnClickListener(v -> {
            if (!released) {
                onPick.run();
            }
        });

        ImageView calIcon = new ImageView(context);
        calIcon.setImageResource(R.drawable.msg_calendar);
        calIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        calIcon.setColorFilter(new PorterDuffColorFilter(iconColor, PorterDuff.Mode.MULTIPLY));
        box.addView(calIcon, LayoutHelper.createLinear(18, 18, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));

        LinearLayout textCol = new LinearLayout(context);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView labelTv = new TextView(context);
        labelTv.setText(label);
        labelTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        labelTv.setTextColor(textSecondary);
        labelTv.setSingleLine(true);
        textCol.addView(labelTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        valueView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        valueView.setTypeface(AndroidUtilities.bold());
        valueView.setTextColor(textPrimary);
        valueView.setSingleLine(true);
        valueView.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(valueView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 1, 0, 0));

        box.addView(textCol, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL));

        clearView.setImageResource(R.drawable.msg_close);
        clearView.setScaleType(ImageView.ScaleType.CENTER);
        clearView.setColorFilter(new PorterDuffColorFilter(iconColor, PorterDuff.Mode.MULTIPLY));
        clearView.setBackground(Theme.createSelectorDrawable(selectorColor, 1));
        clearView.setOnClickListener(v -> {
            if (!released) {
                onClear.run();
            }
        });
        box.addView(clearView, LayoutHelper.createLinear(28, 28, Gravity.CENTER_VERTICAL));
        return box;
    }

    private void openDatePicker(boolean isFrom) {
        if (released) {
            return;
        }
        dismissCalendarSheet();
        Activity act = getOwnerActivity();
        if (act == null) {
            act = AndroidUtilities.findActivity(getContext());
        }
        if (act == null || act.isFinishing() || act.isDestroyed()) {
            return;
        }
        BottomSheet.Builder builder = AlertsCreator.createCalendarPickerDialog(act, MIN_TELEGRAM_DATE_MS, pickedSec -> {
            if (released) {
                return;
            }
            TimeZone tz = TimeZone.getDefault();
            if (isFrom) {
                int startSec = CombinedChatSearchFilter.startOfDaySec(pickedSec, tz);
                int endSec = draftQuery.dateToSec;
                if (endSec > 0 && startSec > endSec) {
                    endSec = CombinedChatSearchFilter.endOfDaySec(pickedSec, tz);
                }
                draftQuery = draftQuery.withDateRange(startSec, endSec);
            } else {
                int endSec = CombinedChatSearchFilter.endOfDaySec(pickedSec, tz);
                int startSec = draftQuery.dateFromSec;
                if (startSec > 0 && startSec > endSec) {
                    startSec = CombinedChatSearchFilter.startOfDaySec(pickedSec, tz);
                }
                draftQuery = draftQuery.withDateRange(startSec, endSec);
            }
            refreshUi(false);
        }, resourcesProvider);
        if (builder != null) {
            activeCalendarSheet = builder.create();
            activeCalendarSheet.show();
        }
    }

    private void refreshUi(boolean animateSwitches) {
        if (released) {
            return;
        }
        int activeCount = draftQuery.getActiveFilterCount();
        resetHeaderButton.setVisibility(activeCount > 0 ? View.VISIBLE : View.INVISIBLE);

        exactPhraseSwitch.setChecked(draftQuery.hasExactPhraseActive(), animateSwitches);
        forwardedSwitch.setChecked(draftQuery.forwardedOnly, animateSwitches);

        if (authorValueView != null && authorClearView != null) {
            if (draftQuery.hasFromPeer()) {
                authorValueView.setText(draftQuery.fromPeerName.isEmpty()
                        ? String.valueOf(draftQuery.fromPeerId)
                        : draftQuery.fromPeerName);
                authorValueView.setTextColor(Theme.getColor(Theme.key_featuredStickers_addButton, resourcesProvider));
                authorClearView.setVisibility(View.VISIBLE);
            } else {
                authorValueView.setText(LocaleController.getString(R.string.ProSearchAuthorAnyone));
                authorValueView.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, resourcesProvider));
                authorClearView.setVisibility(View.GONE);
            }
        }

        rebuildMediaChips();
        rebuildDatePresets();

        int textPrimary = Theme.getColor(Theme.key_dialogTextBlack, resourcesProvider);
        int textMuted = Theme.getColor(Theme.key_dialogTextGray3, resourcesProvider);
        if (draftQuery.dateFromSec > 0) {
            dateFromValueView.setText(CombinedChatSearchBar.formatShortDate(draftQuery.dateFromSec, true));
            dateFromValueView.setTextColor(textPrimary);
            dateFromClearView.setVisibility(View.VISIBLE);
        } else {
            dateFromValueView.setText(LocaleController.getString(R.string.ProSearchDateAny));
            dateFromValueView.setTextColor(textMuted);
            dateFromClearView.setVisibility(View.GONE);
        }
        if (draftQuery.dateToSec > 0) {
            dateToValueView.setText(CombinedChatSearchBar.formatShortDate(draftQuery.dateToSec, true));
            dateToValueView.setTextColor(textPrimary);
            dateToClearView.setVisibility(View.VISIBLE);
        } else {
            dateToValueView.setText(LocaleController.getString(R.string.ProSearchDateAny));
            dateToValueView.setTextColor(textMuted);
            dateToClearView.setVisibility(View.GONE);
        }

        applyButton.setText(activeCount > 0
                ? LocaleController.formatString(R.string.ProSearchApplyCount, activeCount)
                : LocaleController.getString(R.string.ProSearchApply));
    }

    private void rebuildMediaChips() {
        mediaChipsLayout.removeAllViews();
        Context ctx = getContext();
        for (CombinedChatSearchQuery.MediaType type : CombinedChatSearchQuery.MediaType.values()) {
            boolean selected = draftQuery.mediaType == type;
            TextView chip = buildSelectableChip(ctx, CombinedChatSearchBar.mediaTypeLabel(type), selected, () -> {
                if (released) return;
                draftQuery = draftQuery.withMediaType(type);
                refreshUi(false);
            });
            mediaChipsLayout.addView(chip);
        }
    }

    private void rebuildDatePresets() {
        presetChipsLayout.removeAllViews();
        Context ctx = getContext();
        long now = System.currentTimeMillis();
        TimeZone tz = TimeZone.getDefault();

        int[] today = CombinedChatSearchFilter.presetToday(now, tz);
        int[] days7 = CombinedChatSearchFilter.presetLastDays(7, now, tz);
        int[] days30 = CombinedChatSearchFilter.presetLastDays(30, now, tz);
        int[] thisYear = CombinedChatSearchFilter.presetThisYear(now, tz);

        addPresetChip(ctx, LocaleController.getString(R.string.ProSearchPresetToday), today);
        addPresetChip(ctx, LocaleController.getString(R.string.ProSearchPreset7Days), days7);
        addPresetChip(ctx, LocaleController.getString(R.string.ProSearchPreset30Days), days30);
        addPresetChip(ctx, LocaleController.getString(R.string.ProSearchPresetThisYear), thisYear);
        if (draftQuery.hasDateRange()) {
            TextView clearChip = buildSelectableChip(ctx, LocaleController.getString(R.string.ProSearchPresetCustom), false, () -> {
                if (released) return;
                draftQuery = draftQuery.withDateRange(0, 0);
                refreshUi(false);
            });
            clearChip.setTextColor(Theme.getColor(Theme.key_text_RedRegular, resourcesProvider));
            presetChipsLayout.addView(clearChip);
        }
    }

    private void addPresetChip(@NonNull Context ctx, @NonNull String label, @NonNull int[] range) {
        boolean selected = draftQuery.dateFromSec == range[0] && draftQuery.dateToSec == range[1];
        TextView chip = buildSelectableChip(ctx, label, selected, () -> {
            if (released) return;
            if (selected) {
                draftQuery = draftQuery.withDateRange(0, 0);
            } else {
                draftQuery = draftQuery.withDateRange(range[0], range[1]);
            }
            refreshUi(false);
        });
        presetChipsLayout.addView(chip);
    }

    private TextView buildSelectableChip(@NonNull Context ctx, @NonNull String label, boolean selected, @NonNull Runnable onClick) {
        int accent = Theme.getColor(Theme.key_featuredStickers_addButton, resourcesProvider);
        int bg = selected ? accent : Theme.getColor(Theme.key_dialogBackgroundGray, resourcesProvider);
        int pressed = selected
                ? Theme.getColor(Theme.key_featuredStickers_addButtonPressed, resourcesProvider)
                : Theme.getColor(Theme.key_listSelector, resourcesProvider);
        int fg = selected
                ? Theme.getColor(Theme.key_featuredStickers_buttonText, resourcesProvider)
                : Theme.getColor(Theme.key_dialogTextBlack, resourcesProvider);

        TextView chip = new TextView(ctx);
        chip.setText(label);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        chip.setTypeface(selected ? AndroidUtilities.bold() : null);
        chip.setTextColor(fg);
        chip.setGravity(Gravity.CENTER);
        chip.setSingleLine(true);
        chip.setPadding(dp(12), dp(7), dp(12), dp(7));
        chip.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(16), bg, pressed));
        chip.setOnClickListener(v -> onClick.run());
        return chip;
    }

    private void dismissCalendarSheet() {
        if (activeCalendarSheet != null) {
            try {
                activeCalendarSheet.dismiss();
            } catch (Exception ignored) {
            }
            activeCalendarSheet = null;
        }
    }

    @Override
    public void dismissInternal() {
        if (released) {
            return;
        }
        released = true;
        dismissCalendarSheet();

        Delegate callback = delegate;
        CombinedChatSearchQuery apply = pendingApplyQuery;
        CombinedChatSearchQuery pickAuthor = pendingPickAuthorQuery;
        delegate = null;
        pendingApplyQuery = null;
        pendingPickAuthorQuery = null;

        resetHeaderButton.setOnClickListener(null);
        applyButton.setOnClickListener(null);
        dateFromClearView.setOnClickListener(null);
        dateToClearView.setOnClickListener(null);
        if (authorClearView != null) {
            authorClearView.setOnClickListener(null);
        }
        mediaChipsLayout.removeAllViews();
        presetChipsLayout.removeAllViews();

        setDelegate(null);
        setOnHideListener(null);
        setOnDismissListener((DialogInterface.OnDismissListener) null);
        setOnCancelListener(null);
        setOnShowListener(null);
        setCustomView(null);

        try {
            super.dismissInternal();
        } finally {
            resourcesProvider = null;
        }

        if (callback != null) {
            if (pickAuthor != null) {
                callback.onPickAuthor(pickAuthor);
            } else if (apply != null) {
                callback.onApplyFilters(apply);
            }
        }
    }

    /**
     * Minimal wrapping flow layout for filter chips.
     */
    private static final class ChipFlowLayout extends ViewGroup {
        private final int hSpacing;
        private final int vSpacing;

        ChipFlowLayout(@NonNull Context context, int hSpacing, int vSpacing) {
            super(context);
            this.hSpacing = hSpacing;
            this.vSpacing = vSpacing;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int maxWidth = MeasureSpec.getSize(widthMeasureSpec);
            int widthMode = MeasureSpec.getMode(widthMeasureSpec);
            int availableWidth = widthMode == MeasureSpec.UNSPECIFIED ? Integer.MAX_VALUE : Math.max(0, maxWidth - getPaddingLeft() - getPaddingRight());

            int x = 0;
            int y = 0;
            int rowHeight = 0;
            int measuredWidth = 0;

            int childCount = getChildCount();
            for (int i = 0; i < childCount; i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                child.measure(
                        widthMode == MeasureSpec.UNSPECIFIED
                                ? MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                                : MeasureSpec.makeMeasureSpec(availableWidth, MeasureSpec.AT_MOST),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                );
                int cw = child.getMeasuredWidth();
                int ch = child.getMeasuredHeight();
                if (x > 0 && x + cw > availableWidth) {
                    y += rowHeight + vSpacing;
                    x = 0;
                    rowHeight = 0;
                }
                x += cw + hSpacing;
                measuredWidth = Math.max(measuredWidth, x - hSpacing);
                rowHeight = Math.max(rowHeight, ch);
            }
            int totalHeight = y + rowHeight + getPaddingTop() + getPaddingBottom();
            int finalWidth = widthMode == MeasureSpec.EXACTLY ? maxWidth : measuredWidth + getPaddingLeft() + getPaddingRight();
            setMeasuredDimension(resolveSize(finalWidth, widthMeasureSpec), resolveSize(totalHeight, heightMeasureSpec));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int padLeft = getPaddingLeft();
            int padRight = getPaddingRight();
            int availableWidth = Math.max(0, (r - l) - padLeft - padRight);
            int x = 0;
            int y = getPaddingTop();
            int rowHeight = 0;
            boolean rtl = LocaleController.isRTL;

            int childCount = getChildCount();
            for (int i = 0; i < childCount; i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                int cw = child.getMeasuredWidth();
                int ch = child.getMeasuredHeight();
                if (x > 0 && x + cw > availableWidth) {
                    y += rowHeight + vSpacing;
                    x = 0;
                    rowHeight = 0;
                }
                int left = rtl ? (r - l - padRight - x - cw) : (padLeft + x);
                child.layout(left, y, left + cw, y + ch);
                x += cw + hSpacing;
                rowHeight = Math.max(rowHeight, ch);
            }
        }
    }
}
