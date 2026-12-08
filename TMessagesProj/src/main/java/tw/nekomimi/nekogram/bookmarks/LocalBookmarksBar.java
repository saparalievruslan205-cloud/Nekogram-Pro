package tw.nekomimi.nekogram.bookmarks;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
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

/**
 * Compact quick-access strip rendered inside {@code ChatActivityTopPanelLayout}
 * whenever the current chat has at least one personal bookmark.
 */
public final class LocalBookmarksBar extends LinearLayout {

    public interface Callback {
        void onOpenBookmarks();
        void onDismissBar();
    }

    @Nullable
    private Theme.ResourcesProvider resourcesProvider;
    @Nullable
    private Callback callback;
    private final ImageView iconView;
    private final TextView titleView;
    private final TextView previewView;
    private final ImageView closeView;

    public LocalBookmarksBar(@NonNull Context context, @Nullable Theme.ResourcesProvider resourcesProvider) {
        super(context);
        this.resourcesProvider = resourcesProvider;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(dp(12), 0, dp(4), 0);
        setClickable(true);
        setFocusable(true);
        setOnClickListener(v -> {
            if (callback != null) {
                callback.onOpenBookmarks();
            }
        });

        iconView = new ImageView(context);
        iconView.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iconView.setImageResource(R.drawable.msg_fave);
        addView(iconView, LayoutHelper.createLinear(18, 18, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));

        titleView = new TextView(context);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        titleView.setTypeface(AndroidUtilities.bold());
        addView(titleView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));

        previewView = new TextView(context);
        previewView.setSingleLine(true);
        previewView.setEllipsize(TextUtils.TruncateAt.END);
        previewView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        addView(previewView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 0, 0, 2, 0));

        closeView = new ImageView(context);
        closeView.setScaleType(ImageView.ScaleType.CENTER);
        closeView.setImageResource(R.drawable.msg_close);
        closeView.setContentDescription(LocaleController.getString(R.string.Close));
        closeView.setOnClickListener(v -> {
            if (callback != null) {
                callback.onDismissBar();
            }
        });
        addView(closeView, LayoutHelper.createLinear(32, 32, Gravity.CENTER_VERTICAL));

        updateColors();
    }

    public void setCallback(@Nullable Callback callback) {
        this.callback = callback;
    }

    public void bind(int count, @Nullable LocalBookmarkEntry latest) {
        titleView.setText(LocaleController.formatString(R.string.ProBookmarkBarTitle, count));
        String snippet = "";
        if (latest != null) {
            if (!latest.note.isEmpty()) {
                snippet = latest.note;
            } else if (!latest.previewText.isEmpty()) {
                snippet = latest.previewText;
            }
        }
        if (snippet.isEmpty()) {
            previewView.setVisibility(GONE);
            previewView.setText("");
        } else {
            previewView.setVisibility(VISIBLE);
            previewView.setText(snippet);
        }
        setContentDescription(LocaleController.formatString(R.string.ProBookmarkMenuTitleCount, count));
    }

    public void updateColors() {
        setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector, resourcesProvider), Theme.RIPPLE_MASK_ALL));
        int accent = Theme.getColor(Theme.key_chat_topPanelTitle, resourcesProvider);
        iconView.setColorFilter(new PorterDuffColorFilter(accent, PorterDuff.Mode.MULTIPLY));
        titleView.setTextColor(accent);
        previewView.setTextColor(Theme.getColor(Theme.key_chat_topPanelMessage, resourcesProvider));
        closeView.setColorFilter(new PorterDuffColorFilter(Theme.getColor(Theme.key_chat_topPanelClose, resourcesProvider), PorterDuff.Mode.MULTIPLY));
        closeView.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_actionBarActionModeDefaultSelector, resourcesProvider), 1));
    }

    public void release() {
        callback = null;
        setOnClickListener(null);
        closeView.setOnClickListener(null);
        resourcesProvider = null;
    }
}
