package tw.nekomimi.nekogram.bookmarks;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.LayoutHelper;

import java.util.Locale;

/**
 * Redesigned RecyclerView item views for {@link LocalBookmarksSheet}:
 * section headers, rich list cards (media, file, link, voice/music, text), and 3-column media grid tiles.
 */
final class BookmarkCells {

    private BookmarkCells() {
    }

    static final class SectionHeaderView extends FrameLayout {
        private final TextView titleView;

        SectionHeaderView(@NonNull Context context, @Nullable Theme.ResourcesProvider resourcesProvider) {
            super(context);
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT
            );
            setLayoutParams(lp);
            setPadding(dp(4), dp(10), dp(4), dp(4));

            titleView = new TextView(context);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            titleView.setTypeface(AndroidUtilities.bold());
            titleView.setTextColor(Theme.getColor(Theme.key_dialogTextGray3, resourcesProvider));
            titleView.setSingleLine(true);
            titleView.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
            addView(titleView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

        void bind(@NonNull BookmarkDateGrouping.Bucket bucket) {
            int resId;
            switch (bucket) {
                case TODAY:
                    resId = R.string.ProBookmarkSectionToday;
                    break;
                case THIS_WEEK:
                    resId = R.string.ProBookmarkSectionThisWeek;
                    break;
                case EARLIER:
                default:
                    resId = R.string.ProBookmarkSectionEarlier;
                    break;
            }
            titleView.setText(LocaleController.getString(resId));
        }
    }

    static final class BookmarkListCardView extends LinearLayout {
        @Nullable
        private final Theme.ResourcesProvider resourcesProvider;

        // Leading slot: either visual thumbnail, file ext badge, or type icon
        private final FrameLayout leadingFrame;
        private final FrameLayout thumbContainer;
        final BackupImageView thumbView;
        private final TextView thumbBottomBadge;
        private final TextView thumbTopBadge;
        private final FrameLayout fileBadgeContainer;
        private final TextView fileExtText;
        private final ImageView typeIconView;

        // Text quote accent bar (shown for TEXT bookmarks)
        private final View quoteBar;

        // Body texts
        private final TextView senderView;
        private final TextView dateView;
        private final TextView metaLineView;
        private final TextView previewView;
        private final TextView noteView;

        // Deleted message banner
        private final LinearLayout deletedRow;
        final TextView removeDeletedButton;

        // Trailing menu button
        final ImageView menuButton;

        BookmarkListCardView(@NonNull Context context, @Nullable Theme.ResourcesProvider resourcesProvider) {
            super(context);
            this.resourcesProvider = resourcesProvider;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.TOP);
            setPadding(dp(10), dp(10), dp(6), dp(10));

            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT
            );
            lp.bottomMargin = dp(6);
            setLayoutParams(lp);

            int cardBg = Theme.getColor(Theme.key_dialogBackgroundGray, resourcesProvider);
            int selector = Theme.getColor(Theme.key_listSelector, resourcesProvider);
            int accent = Theme.getColor(Theme.key_featuredStickers_addButton, resourcesProvider);
            int redColor = Theme.getColor(Theme.key_text_RedRegular, resourcesProvider);
            setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(12), cardBg, selector));

            // Leading container
            leadingFrame = new FrameLayout(context);

            // 1. Media / link thumbnail with overlay badges
            thumbContainer = new FrameLayout(context);
            thumbView = new BackupImageView(context);
            thumbView.setAspectFit(false);
            thumbView.setRoundRadius(dp(10));
            thumbContainer.addView(thumbView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

            thumbBottomBadge = new TextView(context);
            thumbBottomBadge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.5f);
            thumbBottomBadge.setTypeface(AndroidUtilities.bold());
            thumbBottomBadge.setTextColor(Color.WHITE);
            thumbBottomBadge.setSingleLine(true);
            thumbBottomBadge.setPadding(dp(5), dp(1.5f), dp(5), dp(1.5f));
            thumbBottomBadge.setBackground(Theme.createRoundRectDrawable(dp(5), 0xAA000000));
            thumbBottomBadge.setVisibility(GONE);
            thumbContainer.addView(thumbBottomBadge, LayoutHelper.createFrame(
                    LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT,
                    Gravity.BOTTOM | (LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT),
                    4, 0, 4, 4
            ));

            thumbTopBadge = new TextView(context);
            thumbTopBadge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.5f);
            thumbTopBadge.setTypeface(AndroidUtilities.bold());
            thumbTopBadge.setTextColor(Color.WHITE);
            thumbTopBadge.setSingleLine(true);
            thumbTopBadge.setPadding(dp(5), dp(1.5f), dp(5), dp(1.5f));
            thumbTopBadge.setBackground(Theme.createRoundRectDrawable(dp(5), 0xAA000000));
            thumbTopBadge.setVisibility(GONE);
            thumbContainer.addView(thumbTopBadge, LayoutHelper.createFrame(
                    LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT,
                    Gravity.TOP | (LocaleController.isRTL ? Gravity.LEFT : Gravity.RIGHT),
                    4, 4, 4, 0
            ));

            leadingFrame.addView(thumbContainer, LayoutHelper.createFrame(72, 72, Gravity.CENTER));

            // 2. File extension colored square badge
            fileBadgeContainer = new FrameLayout(context);
            fileExtText = new TextView(context);
            fileExtText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            fileExtText.setTypeface(AndroidUtilities.bold());
            fileExtText.setTextColor(Color.WHITE);
            fileExtText.setGravity(Gravity.CENTER);
            fileExtText.setSingleLine(true);
            fileExtText.setEllipsize(TextUtils.TruncateAt.END);
            fileExtText.setPadding(dp(4), 0, dp(4), 0);
            fileBadgeContainer.addView(fileExtText, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.CENTER));
            fileBadgeContainer.setVisibility(GONE);
            leadingFrame.addView(fileBadgeContainer, LayoutHelper.createFrame(48, 48, Gravity.CENTER));

            // 3. Fallback circular type icon (voice/audio/link without photo/other)
            typeIconView = new ImageView(context);
            typeIconView.setScaleType(ImageView.ScaleType.CENTER);
            typeIconView.setBackground(Theme.createRoundRectDrawable(dp(22), Theme.multAlpha(accent, 0.14f)));
            typeIconView.setColorFilter(new PorterDuffColorFilter(accent, PorterDuff.Mode.MULTIPLY));
            typeIconView.setVisibility(GONE);
            leadingFrame.addView(typeIconView, LayoutHelper.createFrame(44, 44, Gravity.CENTER));

            addView(leadingFrame, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP, 0, 1, 10, 0));

            // Accent vertical bar for TEXT quotes
            quoteBar = new View(context);
            quoteBar.setBackground(Theme.createRoundRectDrawable(dp(1.5f), accent));
            quoteBar.setVisibility(GONE);
            addView(quoteBar, LayoutHelper.createLinear(3, LayoutHelper.MATCH_PARENT, 0, 2, 10, 2));

            // Body column
            LinearLayout body = new LinearLayout(context);
            body.setOrientation(VERTICAL);

            LinearLayout topRow = new LinearLayout(context);
            topRow.setOrientation(HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            senderView = new TextView(context);
            senderView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
            senderView.setTypeface(AndroidUtilities.bold());
            senderView.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, resourcesProvider));
            senderView.setSingleLine(true);
            senderView.setEllipsize(TextUtils.TruncateAt.END);
            senderView.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
            topRow.addView(senderView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));

            dateView = new TextView(context);
            dateView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
            dateView.setTextColor(Theme.getColor(Theme.key_dialogTextGray3, resourcesProvider));
            dateView.setSingleLine(true);
            topRow.addView(dateView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));

            body.addView(topRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            metaLineView = new TextView(context);
            metaLineView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
            metaLineView.setTextColor(accent);
            metaLineView.setSingleLine(true);
            metaLineView.setEllipsize(TextUtils.TruncateAt.END);
            metaLineView.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
            metaLineView.setVisibility(GONE);
            body.addView(metaLineView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));

            previewView = new TextView(context);
            previewView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
            previewView.setTextColor(Theme.getColor(Theme.key_dialogTextGray2, resourcesProvider));
            previewView.setMaxLines(2);
            previewView.setEllipsize(TextUtils.TruncateAt.END);
            previewView.setGravity(LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT);
            body.addView(previewView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 3, 0, 0));

            noteView = new TextView(context);
            noteView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
            noteView.setTextColor(accent);
            noteView.setMaxLines(2);
            noteView.setEllipsize(TextUtils.TruncateAt.END);
            noteView.setPadding(dp(8), dp(2.5f), dp(8), dp(2.5f));
            noteView.setBackground(Theme.createRoundRectDrawable(dp(8), Theme.multAlpha(accent, 0.12f)));
            noteView.setVisibility(GONE);
            body.addView(noteView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 0));

            deletedRow = new LinearLayout(context);
            deletedRow.setOrientation(HORIZONTAL);
            deletedRow.setGravity(Gravity.CENTER_VERTICAL);
            deletedRow.setPadding(dp(8), dp(4), dp(8), dp(4));
            deletedRow.setBackground(Theme.createRoundRectDrawable(dp(8), Theme.multAlpha(redColor, 0.12f)));
            deletedRow.setVisibility(GONE);

            TextView deletedLabel = new TextView(context);
            deletedLabel.setText(LocaleController.getString(R.string.ProBookmarkMessageDeleted));
            deletedLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
            deletedLabel.setTextColor(redColor);
            deletedLabel.setSingleLine(true);
            deletedRow.addView(deletedLabel, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));

            removeDeletedButton = new TextView(context);
            removeDeletedButton.setText(LocaleController.getString(R.string.ProBookmarkRemoveDeleted));
            removeDeletedButton.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
            removeDeletedButton.setTypeface(AndroidUtilities.bold());
            removeDeletedButton.setTextColor(redColor);
            removeDeletedButton.setPadding(dp(6), dp(2), dp(6), dp(2));
            removeDeletedButton.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(6), 0, Theme.multAlpha(redColor, 0.18f)));
            deletedRow.addView(removeDeletedButton, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL));

            body.addView(deletedRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 0));

            addView(body, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

            menuButton = new ImageView(context);
            menuButton.setScaleType(ImageView.ScaleType.CENTER);
            menuButton.setImageResource(R.drawable.ic_ab_other);
            menuButton.setColorFilter(new PorterDuffColorFilter(Theme.getColor(Theme.key_dialogIcon, resourcesProvider), PorterDuff.Mode.MULTIPLY));
            menuButton.setBackground(Theme.createSelectorDrawable(selector, 1));
            menuButton.setContentDescription(LocaleController.getString(R.string.ProBookmarkMoreActions));
            addView(menuButton, LayoutHelper.createLinear(32, 32, Gravity.TOP, 2, 0, 0, 0));
        }

        void bind(
                @NonNull LocalBookmarkEntry entry,
                @Nullable MessageObject msg,
                @Nullable TLRPC.TL_photoStrippedSize strippedSize,
                boolean isDeleted,
                @Nullable OnClickListener onThumbClick
        ) {
            boolean isEncrypted = DialogObject.isEncryptedDialog(entry.dialogId);
            int accent = Theme.getColor(Theme.key_featuredStickers_addButton, resourcesProvider);
            int placeholderColor = Theme.multAlpha(accent, 0.14f);

            // Reset visibility
            leadingFrame.setVisibility(VISIBLE);
            thumbContainer.setVisibility(GONE);
            thumbBottomBadge.setVisibility(GONE);
            thumbTopBadge.setVisibility(GONE);
            fileBadgeContainer.setVisibility(GONE);
            typeIconView.setVisibility(GONE);
            quoteBar.setVisibility(GONE);
            metaLineView.setVisibility(GONE);
            thumbView.setOnClickListener(null);
            thumbView.setClickable(false);
            previewView.setMaxLines(2);

            boolean isVisual = entry.isVisualMedia() && !isEncrypted;
            boolean isLinkWithPhoto = !isEncrypted && BookmarkThumbHelper.hasLinkPreviewPhoto(entry, msg);

            if (isVisual) {
                thumbContainer.setVisibility(VISIBLE);
                boolean isRound = LocalBookmarkEntry.KIND_ROUND.equals(entry.mediaKind);
                int thumbW = dp(72);
                int thumbH = dp(72);
                if (!isRound && entry.mediaW > 0 && entry.mediaH > 0) {
                    float ratio = (float) entry.mediaH / (float) entry.mediaW;
                    int computedH = Math.round(thumbW * ratio);
                    thumbH = Math.max(dp(56), Math.min(dp(96), computedH));
                }
                FrameLayout.LayoutParams tlp = (FrameLayout.LayoutParams) thumbContainer.getLayoutParams();
                if (tlp.width != thumbW || tlp.height != thumbH) {
                    tlp.width = thumbW;
                    tlp.height = thumbH;
                    thumbContainer.setLayoutParams(tlp);
                }
                int radius = isRound ? dp(36) : dp(10);
                thumbView.setRoundRadius(radius);
                Drawable placeholder = Theme.createRoundRectDrawable(radius, placeholderColor);
                BookmarkThumbHelper.bindThumbnail(thumbView, entry, msg, strippedSize, placeholder, false);
                thumbView.setContentDescription(BookmarkThumbHelper.buildMediaContentDescription(entry));
                if (onThumbClick != null) {
                    thumbView.setClickable(true);
                    thumbView.setOnClickListener(onThumbClick);
                }

                // Bottom-start badge: video duration or GIF
                if (entry.isVideoLike()) {
                    String dur = BookmarkThumbHelper.formatDuration(entry.durationSec);
                    thumbBottomBadge.setText(dur.isEmpty() ? "▶" : ("▶ " + dur));
                    thumbBottomBadge.setVisibility(VISIBLE);
                } else if (LocalBookmarkEntry.KIND_GIF.equals(entry.mediaKind)) {
                    thumbBottomBadge.setText("GIF");
                    thumbBottomBadge.setVisibility(VISIBLE);
                }

                // Top-end badge: album +N
                if (entry.albumCount > 1) {
                    thumbTopBadge.setText("+" + (entry.albumCount - 1));
                    thumbTopBadge.setVisibility(VISIBLE);
                }
            } else if (isLinkWithPhoto) {
                thumbContainer.setVisibility(VISIBLE);
                int size = dp(56);
                FrameLayout.LayoutParams tlp = (FrameLayout.LayoutParams) thumbContainer.getLayoutParams();
                if (tlp.width != size || tlp.height != size) {
                    tlp.width = size;
                    tlp.height = size;
                    thumbContainer.setLayoutParams(tlp);
                }
                thumbView.setRoundRadius(dp(10));
                Drawable placeholder = Theme.createRoundRectDrawable(dp(10), placeholderColor);
                BookmarkThumbHelper.bindThumbnail(thumbView, entry, msg, strippedSize, placeholder, false);
                thumbView.setContentDescription(BookmarkThumbHelper.buildMediaContentDescription(entry));
            } else if (entry.contentType == LocalBookmarkEntry.ContentType.FILE) {
                fileBadgeContainer.setVisibility(VISIBLE);
                int extColor = BookmarkThumbHelper.colorForExtension(entry.mimeExt);
                fileBadgeContainer.setBackground(Theme.createRoundRectDrawable(dp(10), extColor));
                String extLabel = !entry.mimeExt.isEmpty()
                        ? entry.mimeExt.toUpperCase(Locale.ROOT)
                        : "FILE";
                if (extLabel.length() > 5) {
                    extLabel = extLabel.substring(0, 5);
                }
                fileExtText.setText(extLabel);
            } else if (entry.contentType == LocalBookmarkEntry.ContentType.TEXT) {
                leadingFrame.setVisibility(GONE);
                quoteBar.setVisibility(VISIBLE);
                previewView.setMaxLines(3);
            } else {
                typeIconView.setVisibility(VISIBLE);
                if (entry.contentType == LocalBookmarkEntry.ContentType.VOICE_AUDIO) {
                    typeIconView.setImageResource(R.drawable.msg_round_play_m);
                } else {
                    typeIconView.setImageResource(LocalBookmarksSheet.iconForType(entry.contentType));
                }
            }

            // Sender & relative date
            String senderText = !entry.senderName.isEmpty()
                    ? entry.senderName
                    : (isEncrypted ? LocaleController.getString(R.string.ProBookmarkSecretPlaceholder) : BookmarkThumbHelper.kindLabel(entry));
            senderView.setText(senderText);
            dateView.setText(BookmarkThumbHelper.formatRelativeDate(entry.messageDate));

            // Type-specific meta line + preview text
            String previewText;
            if (isEncrypted && entry.previewText.isEmpty()) {
                previewText = LocaleController.getString(R.string.ProBookmarkSecretPlaceholder);
            } else if (entry.contentType == LocalBookmarkEntry.ContentType.FILE) {
                String name = !entry.fileName.isEmpty() ? entry.fileName : entry.previewText;
                previewText = !name.isEmpty() ? name : LocalBookmarksSheet.labelForType(entry.contentType);
                if (entry.fileSize > 0L) {
                    metaLineView.setText(AndroidUtilities.formatFileSize(entry.fileSize));
                    metaLineView.setVisibility(VISIBLE);
                }
            } else if (entry.contentType == LocalBookmarkEntry.ContentType.LINK) {
                String domain = BookmarkThumbHelper.extractDomain(msg, entry);
                if (!domain.isEmpty()) {
                    metaLineView.setText(domain);
                    metaLineView.setVisibility(VISIBLE);
                }
                previewText = !entry.previewText.isEmpty() ? entry.previewText : LocalBookmarksSheet.labelForType(entry.contentType);
            } else if (entry.contentType == LocalBookmarkEntry.ContentType.VOICE_AUDIO) {
                String dur = BookmarkThumbHelper.formatDuration(entry.durationSec);
                if (LocalBookmarkEntry.KIND_MUSIC.equals(entry.mediaKind) && msg != null) {
                    String author = msg.getMusicAuthor();
                    String title = msg.getMusicTitle();
                    StringBuilder musicMeta = new StringBuilder();
                    if (!TextUtils.isEmpty(author)) {
                        musicMeta.append(author);
                    }
                    if (!dur.isEmpty()) {
                        if (musicMeta.length() > 0) musicMeta.append(" · ");
                        musicMeta.append(dur);
                    }
                    if (musicMeta.length() > 0) {
                        metaLineView.setText(musicMeta.toString());
                        metaLineView.setVisibility(VISIBLE);
                    }
                    previewText = !TextUtils.isEmpty(title) ? title : (!entry.previewText.isEmpty() ? entry.previewText : BookmarkThumbHelper.kindLabel(entry));
                } else {
                    if (!dur.isEmpty()) {
                        metaLineView.setText(dur);
                        metaLineView.setVisibility(VISIBLE);
                    }
                    previewText = !entry.previewText.isEmpty() ? entry.previewText : BookmarkThumbHelper.kindLabel(entry);
                }
            } else {
                previewText = !entry.previewText.isEmpty() ? entry.previewText : BookmarkThumbHelper.kindLabel(entry);
            }
            previewView.setText(previewText);

            // Personal note chip
            if (entry.note.isEmpty()) {
                noteView.setVisibility(GONE);
                noteView.setText("");
            } else {
                noteView.setVisibility(VISIBLE);
                noteView.setText(entry.note);
            }

            // Deleted banner
            deletedRow.setVisibility(isDeleted ? VISIBLE : GONE);
        }
    }

    static final class BookmarkMediaGridTile extends FrameLayout {
        @Nullable
        private final Theme.ResourcesProvider resourcesProvider;
        final BackupImageView thumbView;
        private final TextView bottomBadge;
        private final TextView topEndBadge;
        private final ImageView noteIcon;
        private final TextView deletedOverlay;

        BookmarkMediaGridTile(@NonNull Context context, @Nullable Theme.ResourcesProvider resourcesProvider) {
            super(context);
            this.resourcesProvider = resourcesProvider;
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT
            );
            int m = dp(1);
            lp.setMargins(m, m, m, m);
            setLayoutParams(lp);

            thumbView = new BackupImageView(context);
            thumbView.setAspectFit(false);
            thumbView.setRoundRadius(dp(4));
            addView(thumbView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

            bottomBadge = new TextView(context);
            bottomBadge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f);
            bottomBadge.setTypeface(AndroidUtilities.bold());
            bottomBadge.setTextColor(Color.WHITE);
            bottomBadge.setSingleLine(true);
            bottomBadge.setPadding(dp(5), dp(2), dp(5), dp(2));
            bottomBadge.setBackground(Theme.createRoundRectDrawable(dp(5), 0xAA000000));
            bottomBadge.setVisibility(GONE);
            addView(bottomBadge, LayoutHelper.createFrame(
                    LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT,
                    Gravity.BOTTOM | (LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT),
                    5, 0, 5, 5
            ));

            topEndBadge = new TextView(context);
            topEndBadge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f);
            topEndBadge.setTypeface(AndroidUtilities.bold());
            topEndBadge.setTextColor(Color.WHITE);
            topEndBadge.setSingleLine(true);
            topEndBadge.setPadding(dp(5), dp(2), dp(5), dp(2));
            topEndBadge.setBackground(Theme.createRoundRectDrawable(dp(5), 0xAA000000));
            topEndBadge.setVisibility(GONE);
            addView(topEndBadge, LayoutHelper.createFrame(
                    LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT,
                    Gravity.TOP | (LocaleController.isRTL ? Gravity.LEFT : Gravity.RIGHT),
                    5, 5, 5, 0
            ));

            noteIcon = new ImageView(context);
            noteIcon.setImageResource(R.drawable.msg_edit);
            noteIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            noteIcon.setColorFilter(new PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.MULTIPLY));
            noteIcon.setPadding(dp(4), dp(4), dp(4), dp(4));
            noteIcon.setBackground(Theme.createRoundRectDrawable(dp(10), 0xAA000000));
            noteIcon.setVisibility(GONE);
            addView(noteIcon, LayoutHelper.createFrame(
                    22, 22,
                    Gravity.TOP | (LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT),
                    5, 5, 5, 0
            ));

            deletedOverlay = new TextView(context);
            deletedOverlay.setText(LocaleController.getString(R.string.ProBookmarkMessageDeleted));
            deletedOverlay.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f);
            deletedOverlay.setTypeface(AndroidUtilities.bold());
            deletedOverlay.setTextColor(Color.WHITE);
            deletedOverlay.setGravity(Gravity.CENTER);
            deletedOverlay.setPadding(dp(6), dp(4), dp(6), dp(4));
            deletedOverlay.setBackgroundColor(0x99000000);
            deletedOverlay.setVisibility(GONE);
            addView(deletedOverlay, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            super.onMeasure(widthMeasureSpec, widthMeasureSpec);
        }

        void bind(
                @NonNull LocalBookmarkEntry entry,
                @Nullable MessageObject msg,
                @Nullable TLRPC.TL_photoStrippedSize strippedSize,
                boolean isDeleted
        ) {
            int placeholderColor = Theme.getColor(Theme.key_dialogBackgroundGray, resourcesProvider);
            Drawable placeholder = Theme.createRoundRectDrawable(dp(4), placeholderColor);
            BookmarkThumbHelper.bindThumbnail(thumbView, entry, msg, strippedSize, placeholder, false);
            setContentDescription(BookmarkThumbHelper.buildMediaContentDescription(entry));

            if (entry.isVideoLike()) {
                String dur = BookmarkThumbHelper.formatDuration(entry.durationSec);
                bottomBadge.setText(dur.isEmpty() ? "▶" : ("▶ " + dur));
                bottomBadge.setVisibility(VISIBLE);
            } else if (LocalBookmarkEntry.KIND_GIF.equals(entry.mediaKind)) {
                bottomBadge.setText("GIF");
                bottomBadge.setVisibility(VISIBLE);
            } else {
                bottomBadge.setVisibility(GONE);
            }

            if (entry.albumCount > 1) {
                topEndBadge.setText("+" + (entry.albumCount - 1));
                topEndBadge.setVisibility(VISIBLE);
            } else {
                topEndBadge.setVisibility(GONE);
            }

            noteIcon.setVisibility(entry.note.isEmpty() ? GONE : VISIBLE);
            deletedOverlay.setVisibility(isDeleted ? VISIBLE : GONE);
        }
    }
}
