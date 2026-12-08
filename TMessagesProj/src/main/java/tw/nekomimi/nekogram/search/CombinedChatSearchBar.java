package tw.nekomimi.nekogram.search;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * Compact horizontal ribbon of removable active-filter chips shown under the chat search header.
 */
public final class CombinedChatSearchBar extends HorizontalScrollView {

    public interface Callback {
        void onRemoveFromPeer();
        void onRemoveMediaType();
        void onRemoveDateRange();
        void onRemoveForwarded();
        void onRemoveExactPhrase();
        void onResetAll();
    }

    @Nullable
    private Theme.ResourcesProvider resourcesProvider;
    @Nullable
    private Callback callback;
    private final LinearLayout chipsLayout;
    @NonNull
    private CombinedChatSearchQuery currentQuery = CombinedChatSearchQuery.EMPTY;

    public CombinedChatSearchBar(@NonNull Context context, @Nullable Theme.ResourcesProvider resourcesProvider) {
        super(context);
        this.resourcesProvider = resourcesProvider;
        setHorizontalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setClipToPadding(false);
        setPadding(dp(10), dp(4), dp(10), dp(4));

        chipsLayout = new LinearLayout(context);
        chipsLayout.setOrientation(LinearLayout.HORIZONTAL);
        chipsLayout.setGravity(Gravity.CENTER_VERTICAL);
        addView(chipsLayout, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    public void setCallback(@Nullable Callback callback) {
        this.callback = callback;
    }

    public void setQuery(@NonNull CombinedChatSearchQuery query) {
        this.currentQuery = query;
        rebuild();
    }

    public void updateColors() {
        rebuild();
    }

    private void rebuild() {
        chipsLayout.removeAllViews();
        if (!currentQuery.hasAnyActiveFilter()) {
            return;
        }
        Context ctx = getContext();
        int accent = Theme.getColor(Theme.key_featuredStickers_addButton, resourcesProvider);
        int chipBg = Theme.multAlpha(accent, 0.14f);
        int chipPressed = Theme.multAlpha(accent, 0.24f);

        if (currentQuery.hasFromPeer()) {
            String name = currentQuery.fromPeerName.isEmpty()
                    ? String.valueOf(currentQuery.fromPeerId)
                    : currentQuery.fromPeerName;
            addRemovableChip(
                    ctx,
                    LocaleController.formatString(R.string.ProSearchAuthorChip, name),
                    accent,
                    chipBg,
                    chipPressed,
                    () -> {
                        if (callback != null) callback.onRemoveFromPeer();
                    }
            );
        }

        if (currentQuery.hasMediaType()) {
            addRemovableChip(
                    ctx,
                    mediaTypeLabel(currentQuery.mediaType),
                    accent,
                    chipBg,
                    chipPressed,
                    () -> {
                        if (callback != null) callback.onRemoveMediaType();
                    }
            );
        }

        if (currentQuery.forwardedOnly) {
            addRemovableChip(
                    ctx,
                    LocaleController.getString(R.string.ProSearchForwardedChip),
                    accent,
                    chipBg,
                    chipPressed,
                    () -> {
                        if (callback != null) callback.onRemoveForwarded();
                    }
            );
        }

        if (currentQuery.hasDateRange()) {
            addRemovableChip(
                    ctx,
                    formatDateRangeChip(currentQuery.dateFromSec, currentQuery.dateToSec),
                    accent,
                    chipBg,
                    chipPressed,
                    () -> {
                        if (callback != null) callback.onRemoveDateRange();
                    }
            );
        }

        if (currentQuery.hasExactPhraseActive()) {
            addRemovableChip(
                    ctx,
                    LocaleController.getString(R.string.ProSearchExactPhrase),
                    accent,
                    chipBg,
                    chipPressed,
                    () -> {
                        if (callback != null) callback.onRemoveExactPhrase();
                    }
            );
        }

        int resetColor = Theme.getColor(Theme.key_text_RedRegular, resourcesProvider);
        TextView resetChip = new TextView(ctx);
        resetChip.setText(LocaleController.getString(R.string.ProSearchReset));
        resetChip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        resetChip.setTypeface(AndroidUtilities.bold());
        resetChip.setTextColor(resetColor);
        resetChip.setGravity(Gravity.CENTER);
        resetChip.setSingleLine(true);
        resetChip.setPadding(dp(10), 0, dp(10), 0);
        resetChip.setBackground(Theme.createSimpleSelectorRoundRectDrawable(
                dp(14),
                Theme.multAlpha(resetColor, 0.10f),
                Theme.multAlpha(resetColor, 0.20f)
        ));
        resetChip.setOnClickListener(v -> {
            if (callback != null) callback.onResetAll();
        });
        chipsLayout.addView(resetChip, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 28, Gravity.CENTER_VERTICAL));
    }

    private void addRemovableChip(
            @NonNull Context ctx,
            @NonNull String label,
            int textColor,
            int bgColor,
            int pressedColor,
            @NonNull Runnable onRemove
    ) {
        LinearLayout pill = new LinearLayout(ctx);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(10), 0, dp(6), 0);
        pill.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(14), bgColor, pressedColor));
        pill.setOnClickListener(v -> onRemove.run());

        TextView text = new TextView(ctx);
        text.setText(label);
        text.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        text.setTypeface(AndroidUtilities.bold());
        text.setTextColor(textColor);
        text.setSingleLine(true);
        text.setMaxWidth(dp(180));
        text.setEllipsize(TextUtils.TruncateAt.END);
        pill.addView(text, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 0, 0, 4, 0));

        ImageView closeIcon = new ImageView(ctx);
        closeIcon.setImageResource(R.drawable.msg_close);
        closeIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        closeIcon.setColorFilter(new PorterDuffColorFilter(textColor, PorterDuff.Mode.MULTIPLY));
        pill.addView(closeIcon, LayoutHelper.createLinear(14, 14, Gravity.CENTER_VERTICAL));

        chipsLayout.addView(pill, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 28, Gravity.CENTER_VERTICAL, 0, 0, 6, 0));
    }

    public void release() {
        callback = null;
        chipsLayout.removeAllViews();
        resourcesProvider = null;
    }

    @NonNull
    public static String mediaTypeLabel(@NonNull CombinedChatSearchQuery.MediaType type) {
        switch (type) {
            case PHOTO_VIDEO:
                return LocaleController.getString(R.string.ProSearchTypePhotoVideo);
            case FILES:
                return LocaleController.getString(R.string.ProSearchTypeFiles);
            case LINKS:
                return LocaleController.getString(R.string.ProSearchTypeLinks);
            case VOICE_ROUND:
                return LocaleController.getString(R.string.ProSearchTypeVoiceRound);
            case MUSIC:
                return LocaleController.getString(R.string.ProSearchTypeMusic);
            case GIF:
                return LocaleController.getString(R.string.ProSearchTypeGif);
            case LOCATION:
                return LocaleController.getString(R.string.ProSearchTypeLocation);
            case MENTIONS:
                return LocaleController.getString(R.string.ProSearchTypeMentions);
            case ALL:
            default:
                return LocaleController.getString(R.string.ProSearchTypeAll);
        }
    }

    @NonNull
    public static String formatShortDate(int epochSec, boolean includeYear) {
        String pattern = includeYear ? "dd.MM.yy" : "dd.MM";
        SimpleDateFormat fmt = new SimpleDateFormat(pattern, Locale.getDefault());
        return fmt.format(new Date(epochSec * 1000L));
    }

    @NonNull
    public static String formatDateRangeChip(int fromSec, int toSec) {
        int currentYear = Calendar.getInstance().get(Calendar.YEAR);
        if (fromSec > 0 && toSec > 0) {
            Calendar cFrom = Calendar.getInstance();
            cFrom.setTimeInMillis(fromSec * 1000L);
            Calendar cTo = Calendar.getInstance();
            cTo.setTimeInMillis(toSec * 1000L);
            boolean sameDay = cFrom.get(Calendar.YEAR) == cTo.get(Calendar.YEAR)
                    && cFrom.get(Calendar.DAY_OF_YEAR) == cTo.get(Calendar.DAY_OF_YEAR);
            boolean showYear = cFrom.get(Calendar.YEAR) != currentYear || cTo.get(Calendar.YEAR) != currentYear;
            if (sameDay) {
                return formatShortDate(fromSec, showYear);
            }
            return formatShortDate(fromSec, showYear) + "–" + formatShortDate(toSec, showYear);
        }
        if (fromSec > 0) {
            Calendar cFrom = Calendar.getInstance();
            cFrom.setTimeInMillis(fromSec * 1000L);
            return LocaleController.formatString(R.string.ProSearchDateFromChip, formatShortDate(fromSec, cFrom.get(Calendar.YEAR) != currentYear));
        }
        if (toSec > 0) {
            Calendar cTo = Calendar.getInstance();
            cTo.setTimeInMillis(toSec * 1000L);
            return LocaleController.formatString(R.string.ProSearchDateToChip, formatShortDate(toSec, cTo.get(Calendar.YEAR) != currentYear));
        }
        return "";
    }
}
