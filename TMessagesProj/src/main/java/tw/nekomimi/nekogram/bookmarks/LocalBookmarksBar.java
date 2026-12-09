package tw.nekomimi.nekogram.bookmarks;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BackupImageView;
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
    private final FrameLayout leadingContainer;
    private final ImageView iconView;
    private final BackupImageView thumbView;
    private final TextView titleView;
    private final TextView previewView;
    private final ImageView closeView;
    private int boundMessageId;
    private boolean released;

    public LocalBookmarksBar(@NonNull Context context, @Nullable Theme.ResourcesProvider resourcesProvider) {
        super(context);
        this.resourcesProvider = resourcesProvider;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(dp(12), dp(4), dp(4), dp(4));
        setClickable(true);
        setFocusable(true);
        setOnClickListener(v -> {
            if (callback != null) {
                callback.onOpenBookmarks();
            }
        });

        leadingContainer = new FrameLayout(context);

        iconView = new ImageView(context);
        iconView.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iconView.setImageResource(R.drawable.msg_fave);
        leadingContainer.addView(iconView, LayoutHelper.createFrame(20, 20, Gravity.CENTER));

        thumbView = new BackupImageView(context);
        thumbView.setRoundRadius(dp(6));
        thumbView.setAspectFit(false);
        thumbView.setVisibility(GONE);
        leadingContainer.addView(thumbView, LayoutHelper.createFrame(32, 32, Gravity.CENTER));

        addView(leadingContainer, LayoutHelper.createLinear(32, 32, Gravity.CENTER_VERTICAL, 0, 0, 10, 0));

        LinearLayout textCol = new LinearLayout(context);
        textCol.setOrientation(VERTICAL);
        textCol.setGravity(Gravity.CENTER_VERTICAL);

        titleView = new TextView(context);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        titleView.setTypeface(AndroidUtilities.bold());
        titleView.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        textCol.addView(titleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        previewView = new TextView(context);
        previewView.setSingleLine(true);
        previewView.setEllipsize(TextUtils.TruncateAt.END);
        previewView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        previewView.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
        textCol.addView(previewView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        addView(textCol, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 0, 0, 4, 0));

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
        bind(count, latest, null);
    }

    public void bind(int count, @Nullable LocalBookmarkEntry latest, @Nullable MessageObject latestMessage) {
        boundMessageId = latest != null ? latest.messageId : 0;
        titleView.setText(LocaleController.formatString(R.string.ProBookmarkBarTitle, count));

        boolean showMediaThumb = latest != null
                && !DialogObject.isEncryptedDialog(latest.dialogId)
                && (latest.isVisualMedia() || BookmarkThumbHelper.hasLinkPreviewPhoto(latest, latestMessage));

        if (showMediaThumb) {
            iconView.setVisibility(GONE);
            thumbView.setVisibility(VISIBLE);
            thumbView.setRoundRadius(LocalBookmarkEntry.KIND_ROUND.equals(latest.mediaKind) ? dp(16) : dp(6));
            int placeholderColor = Theme.getColor(Theme.key_chat_topPanelBackground, resourcesProvider);
            Drawable placeholder = Theme.createRoundRectDrawable(
                    LocalBookmarkEntry.KIND_ROUND.equals(latest.mediaKind) ? dp(16) : dp(6),
                    Theme.multAlpha(Theme.getColor(Theme.key_chat_topPanelTitle, resourcesProvider), 0.14f)
            );
            if (placeholderColor == 0) {
                placeholder = Theme.createRoundRectDrawable(dp(6), 0x22888888);
            }
            if (latestMessage != null || latest.strippedThumb.isEmpty()) {
                BookmarkThumbHelper.bindThumbnail(thumbView, latest, latestMessage, null, placeholder, true);
            } else {
                thumbView.setImageDrawable(placeholder);
                final int targetId = latest.messageId;
                final Drawable bgPlaceholder = placeholder;
                Utilities.globalQueue.postRunnable(() -> {
                    TLRPC.TL_photoStrippedSize stripped = BookmarkThumbHelper.decodeStrippedSize(latest);
                    AndroidUtilities.runOnUIThread(() -> {
                        if (!released && boundMessageId == targetId) {
                            BookmarkThumbHelper.bindThumbnail(thumbView, latest, latestMessage, stripped, bgPlaceholder, true);
                        }
                    });
                });
            }
            thumbView.setContentDescription(BookmarkThumbHelper.buildMediaContentDescription(latest));
        } else {
            thumbView.setVisibility(GONE);
            thumbView.setImageDrawable(null);
            iconView.setVisibility(VISIBLE);
        }

        String snippet = "";
        if (latest != null) {
            if (!latest.note.isEmpty()) {
                snippet = latest.note;
            } else if (!latest.previewText.isEmpty()) {
                snippet = latest.previewText;
            } else if (!latest.fileName.isEmpty()) {
                snippet = latest.fileName;
            } else if (DialogObject.isEncryptedDialog(latest.dialogId)) {
                snippet = LocaleController.getString(R.string.ProBookmarkSecretPlaceholder);
            } else {
                snippet = BookmarkThumbHelper.kindLabel(latest);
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
        released = true;
        boundMessageId = 0;
        callback = null;
        setOnClickListener(null);
        closeView.setOnClickListener(null);
        thumbView.setImageDrawable(null);
        resourcesProvider = null;
    }
}
