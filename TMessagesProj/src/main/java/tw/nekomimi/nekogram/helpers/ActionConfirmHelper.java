package tw.nekomimi.nekogram.helpers;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import org.telegram.messenger.AccountInstance;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.DocumentObject;
import org.telegram.messenger.Emoji;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MediaDataController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.SvgHelper;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.WebFile;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.LaunchActivity;

import java.lang.ref.WeakReference;

/**
 * Unified helper and pure policy for Anti-Oops action confirmations (calls, stickers, GIFs,
 * voice/video message stuck-state recovery, and destructive clear/delete chat countdown).
 */
public final class ActionConfirmHelper {

    public static final boolean DEFAULT_ASK_BEFORE_CALL = true;
    public static final boolean DEFAULT_CONFIRM_AV_MESSAGE = false;
    public static final boolean DEFAULT_CONFIRM_MEDIA_WITHOUT_PREVIEW = true;
    public static final boolean DEFAULT_CONFIRM_SEND_STICKER = false;
    public static final boolean DEFAULT_CONFIRM_SEND_GIF = false;
    public static final boolean DEFAULT_CONFIRM_CLEAR_OR_DELETE_CHAT = true;

    public static final long DESTRUCTIVE_CONFIRM_DELAY_MS = 1500L;

    private static WeakReference<AlertDialog> activeConfirmDialogRef;

    private ActionConfirmHelper() {
    }

    public static boolean shouldConfirmCall(boolean askBeforeCall, boolean alreadyConfirmed) {
        return askBeforeCall && !alreadyConfirmed;
    }

    /**
     * Determines whether sending a sticker requires a confirmation dialog.
     * When {@code confirmWithoutPreview} is enabled and the preview is not ready, confirmation is
     * required even for scheduled or silent sends because the user cannot see what they tapped.
     */
    public static boolean shouldConfirmStickerSend(
            boolean alwaysConfirm,
            boolean confirmWithoutPreview,
            boolean previewReady,
            boolean fromUserTap,
            boolean alreadyConfirmed,
            int scheduleDate,
            boolean silent
    ) {
        if (!fromUserTap || alreadyConfirmed) {
            return false;
        }
        if (confirmWithoutPreview && !previewReady) {
            return true;
        }
        return alwaysConfirm && scheduleDate == 0 && !silent;
    }

    /**
     * Determines whether sending a GIF requires a confirmation dialog.
     * Matches {@link #shouldConfirmStickerSend}: missing-preview protection applies even for
     * scheduled or silent sends.
     */
    public static boolean shouldConfirmGifSend(
            boolean alwaysConfirm,
            boolean confirmWithoutPreview,
            boolean previewReady,
            boolean fromUserTap,
            boolean alreadyConfirmed,
            int scheduleDate,
            boolean silent
    ) {
        if (!fromUserTap || alreadyConfirmed) {
            return false;
        }
        if (confirmWithoutPreview && !previewReady) {
            return true;
        }
        return alwaysConfirm && scheduleDate == 0 && !silent;
    }

    public static boolean shouldConfirmSingleTapSticker(
            boolean confirmSendSticker,
            boolean fromSingleTap,
            boolean alreadyConfirmed,
            int scheduleDate,
            boolean silent
    ) {
        return shouldConfirmStickerSend(confirmSendSticker, false, true, fromSingleTap, alreadyConfirmed, scheduleDate, silent);
    }

    public static boolean shouldConfirmSingleTapGif(
            boolean confirmSendGif,
            boolean fromSingleTap,
            boolean alreadyConfirmed,
            int scheduleDate,
            boolean silent
    ) {
        return shouldConfirmGifSend(confirmSendGif, false, true, fromSingleTap, alreadyConfirmed, scheduleDate, silent);
    }

    public static boolean shouldDelayDestructiveChatAction(boolean confirmClearOrDeleteChat) {
        return confirmClearOrDeleteChat;
    }

    public static boolean shouldKeepButtonLocked(long remainingMs) {
        return remainingMs > 0L;
    }

    public static int computeRemainingCountdownSeconds(long remainingMs) {
        if (remainingMs <= 0L) {
            return 0;
        }
        return (int) ((remainingMs + 999L) / 1000L);
    }

    public static long computeNextTickDelayMs(long remainingMs) {
        if (remainingMs <= 0L) {
            return 0L;
        }
        int currentSeconds = computeRemainingCountdownSeconds(remainingMs);
        long nextBoundaryMs = (currentSeconds - 1L) * 1000L;
        return Math.max(16L, remainingMs - nextBoundaryMs);
    }

    public static CharSequence formatCountdownButtonText(CharSequence baseText, long remainingMs) {
        if (baseText == null) {
            return "";
        }
        int seconds = computeRemainingCountdownSeconds(remainingMs);
        if (seconds <= 0) {
            return baseText;
        }
        return baseText + " (" + seconds + ")";
    }

    /**
     * Detects when releasing or stopping an audio/video message in {@code confirmAVMessage} mode
     * occurred before recording actually started, so the enter-view can reset its UI immediately
     * instead of waiting forever for {@code audioDidSent}.
     */
    public static boolean shouldResetStuckAVRecording(
            boolean confirmAVMessage,
            boolean isVideoMode,
            boolean cameraInitied,
            boolean isRecordingAudio,
            boolean hasPendingPreview
    ) {
        if (!confirmAVMessage || hasPendingPreview) {
            return false;
        }
        return isVideoMode ? !cameraInitied : !isRecordingAudio;
    }

    public static String resolveCallTargetName(String formattedName, String fallback) {
        if (formattedName != null) {
            String trimmed = formattedName.trim();
            if (!trimmed.isEmpty()) {
                return trimmed;
            }
        }
        return fallback != null ? fallback : "";
    }

    public static void confirmCall(
            Activity activity,
            TLRPC.User user,
            boolean videoCall,
            AccountInstance accountInstance,
            Runnable onConfirmed
    ) {
        if (!isActivityAlive(activity) || user == null || onConfirmed == null) {
            return;
        }
        BaseFragment lastFragment = null;
        if (activity instanceof LaunchActivity) {
            LaunchActivity launchActivity = (LaunchActivity) activity;
            if (launchActivity.getActionBarLayout() != null) {
                lastFragment = launchActivity.getActionBarLayout().getLastFragment();
            }
        }
        confirmCall(activity, lastFragment, user, videoCall, accountInstance, onConfirmed);
    }

    public static void confirmCall(
            BaseFragment fragment,
            TLRPC.User user,
            boolean videoCall,
            Runnable onConfirmed
    ) {
        if (fragment == null || fragment.getParentActivity() == null || user == null || onConfirmed == null) {
            return;
        }
        confirmCall(fragment.getParentActivity(), fragment, user, videoCall, fragment.getAccountInstance(), onConfirmed);
    }

    private static void confirmCall(
            Activity activity,
            BaseFragment fragment,
            TLRPC.User user,
            boolean videoCall,
            AccountInstance accountInstance,
            Runnable onConfirmed
    ) {
        if (!isActivityAlive(activity) || user == null || onConfirmed == null) {
            return;
        }
        int account = accountInstance != null
                ? accountInstance.getCurrentAccount()
                : (fragment != null ? fragment.getCurrentAccount() : UserConfig.selectedAccount);

        TLRPC.User resolvedUser = null;
        if (accountInstance != null) {
            resolvedUser = accountInstance.getMessagesController().getUser(user.id);
        } else if (fragment != null) {
            resolvedUser = fragment.getMessagesController().getUser(user.id);
        }
        if (resolvedUser == null) {
            resolvedUser = user;
        }
        if (UserObject.isDeleted(resolvedUser) || UserConfig.getInstance(account).getClientUserId() == resolvedUser.id) {
            return;
        }
        if (isActiveConfirmDialogShowing()) {
            return;
        }

        final Theme.ResourcesProvider resourcesProvider = fragment != null ? fragment.getResourceProvider() : null;
        final FrameLayout frameLayout = new FrameLayout(activity);

        final String targetName = resolveCallTargetName(UserObject.getUserName(resolvedUser), "");
        final String title = LocaleController.getString(videoCall ? R.string.ProConfirmCallVideoTitle : R.string.ProConfirmCallAudioTitle);
        final String message = LocaleController.formatString(
                videoCall ? R.string.ProConfirmCallVideoMessage : R.string.ProConfirmCallAudioMessage,
                targetName
        );

        TextView messageTextView = new TextView(activity) {
            @Override
            public void setText(CharSequence text, BufferType type) {
                text = Emoji.replaceEmoji(text, getPaint().getFontMetricsInt(), false);
                super.setText(text, type);
            }
        };
        NotificationCenter.listenEmojiLoading(messageTextView);
        ThemeBind.textColor(messageTextView, Theme.key_dialogTextBlack, resourcesProvider);
        messageTextView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        messageTextView.setGravity((LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT) | Gravity.TOP);
        messageTextView.setText(AndroidUtilities.replaceTags(message));

        AvatarDrawable avatarDrawable = new AvatarDrawable();
        avatarDrawable.setTextSize(AndroidUtilities.dp(12));
        avatarDrawable.setScaleSize(1f);
        avatarDrawable.setInfo(account, resolvedUser);

        BackupImageView imageView = new BackupImageView(activity);
        imageView.setRoundRadius(AndroidUtilities.dp(20));
        imageView.setForUserOrChat(resolvedUser, avatarDrawable);
        frameLayout.addView(imageView, LayoutHelper.createFrame(40, 40, (LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT) | Gravity.TOP, 22, 5, 22, 0));

        TextView titleTextView = new TextView(activity);
        ThemeBind.textColor(titleTextView, Theme.key_actionBarDefaultSubmenuItem, resourcesProvider);
        titleTextView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
        titleTextView.setTypeface(AndroidUtilities.bold());
        titleTextView.setLines(1);
        titleTextView.setMaxLines(1);
        titleTextView.setSingleLine(true);
        titleTextView.setGravity((LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT) | Gravity.CENTER_VERTICAL);
        titleTextView.setEllipsize(TextUtils.TruncateAt.END);
        titleTextView.setText(title);
        frameLayout.addView(titleTextView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, (LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT) | Gravity.TOP, (LocaleController.isRTL ? 21 : 76), 11, (LocaleController.isRTL ? 76 : 21), 0));
        frameLayout.addView(messageTextView, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, (LocaleController.isRTL ? Gravity.RIGHT : Gravity.LEFT) | Gravity.TOP, 24, 57, 24, 9));

        AlertDialog dialog = new AlertDialog.Builder(activity, resourcesProvider)
                .setView(frameLayout)
                .setPositiveButton(LocaleController.getString(R.string.Call), (dialogInterface, which) -> onConfirmed.run())
                .setNegativeButton(LocaleController.getString(R.string.Cancel), null)
                .create();
        if (!showDialogSafely(activity, fragment, dialog) && !isActiveConfirmDialogShowing()) {
            onConfirmed.run();
        }
    }

    public static void confirmSendSticker(
            Context context,
            BaseFragment fragment,
            Theme.ResourcesProvider resourcesProvider,
            Runnable onConfirmed
    ) {
        confirmSendSticker(context, fragment, resourcesProvider, null, null, false, onConfirmed);
    }

    public static void confirmSendSticker(
            Context context,
            BaseFragment fragment,
            Theme.ResourcesProvider resourcesProvider,
            @Nullable TLRPC.Document sticker,
            @Nullable Object parentObject,
            boolean missingPreview,
            Runnable onConfirmed
    ) {
        CharSequence title = LocaleController.getString(R.string.ProConfirmSendStickerTitle);
        CharSequence message = LocaleController.getString(
                missingPreview ? R.string.ProConfirmSendStickerNoPreviewMessage : R.string.ProConfirmSendStickerMessage
        );
        if (sticker == null) {
            showSimpleSendConfirm(context, fragment, resourcesProvider, title, message, onConfirmed);
            return;
        }
        showMediaSendConfirm(context, fragment, resourcesProvider, title, message, sticker, parentObject, false, onConfirmed);
    }

    public static void confirmSendGif(
            Context context,
            BaseFragment fragment,
            Theme.ResourcesProvider resourcesProvider,
            Runnable onConfirmed
    ) {
        confirmSendGif(context, fragment, resourcesProvider, null, null, false, onConfirmed);
    }

    public static void confirmSendGif(
            Context context,
            BaseFragment fragment,
            Theme.ResourcesProvider resourcesProvider,
            @Nullable Object gif,
            @Nullable Object parentObject,
            boolean missingPreview,
            Runnable onConfirmed
    ) {
        CharSequence title = LocaleController.getString(R.string.ProConfirmSendGifTitle);
        CharSequence message = LocaleController.getString(
                missingPreview ? R.string.ProConfirmSendGifNoPreviewMessage : R.string.ProConfirmSendGifMessage
        );
        if (gif == null) {
            showSimpleSendConfirm(context, fragment, resourcesProvider, title, message, onConfirmed);
            return;
        }
        showMediaSendConfirm(context, fragment, resourcesProvider, title, message, gif, parentObject, true, onConfirmed);
    }

    private static void showMediaSendConfirm(
            Context context,
            BaseFragment fragment,
            Theme.ResourcesProvider resourcesProvider,
            CharSequence title,
            CharSequence message,
            Object media,
            @Nullable Object parentObject,
            boolean isGif,
            Runnable onConfirmed
    ) {
        if (context == null || onConfirmed == null) {
            return;
        }
        Activity activity = AndroidUtilities.findActivity(context);
        if (activity != null && !isActivityAlive(activity)) {
            return;
        }
        if (isActiveConfirmDialogShowing()) {
            return;
        }

        int account = fragment != null ? fragment.getCurrentAccount() : UserConfig.selectedAccount;
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        content.setPadding(AndroidUtilities.dp(24), AndroidUtilities.dp(8), AndroidUtilities.dp(24), AndroidUtilities.dp(4));

        FrameLayout previewFrame = new FrameLayout(context);
        int previewSizeDp = 140;

        TextView emojiFallbackView = new TextView(context);
        emojiFallbackView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 44);
        emojiFallbackView.setGravity(Gravity.CENTER);
        ThemeBind.textColor(emojiFallbackView, Theme.key_dialogTextBlack, resourcesProvider);
        String fallbackEmoji = extractStickerEmoji(media, account);
        if (!TextUtils.isEmpty(fallbackEmoji)) {
            emojiFallbackView.setText(Emoji.replaceEmoji(fallbackEmoji, emojiFallbackView.getPaint().getFontMetricsInt(), false));
        } else if (isGif) {
            emojiFallbackView.setText("GIF");
            emojiFallbackView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
            emojiFallbackView.setTypeface(AndroidUtilities.bold());
            ThemeBind.textColor(emojiFallbackView, Theme.key_dialogTextGray3, resourcesProvider);
        }
        previewFrame.addView(emojiFallbackView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.CENTER));

        BackupImageView previewImageView = new BackupImageView(context);
        previewImageView.setAspectFit(true);
        previewImageView.setLayerNum(7);
        if (isGif) {
            previewImageView.setRoundRadius(AndroidUtilities.dp(10));
        }
        previewImageView.getImageReceiver().setDelegate((imageReceiver, set, thumb, memCache) -> {
            if (MediaPreviewState.isPreviewReady(imageReceiver)) {
                emojiFallbackView.setVisibility(View.GONE);
            }
        });
        bindPreviewMedia(previewImageView, media, parentObject, isGif);
        if (MediaPreviewState.isPreviewReady(previewImageView.getImageReceiver())) {
            emojiFallbackView.setVisibility(View.GONE);
        }
        previewFrame.addView(previewImageView, LayoutHelper.createFrame(previewSizeDp, previewSizeDp, Gravity.CENTER));
        content.addView(previewFrame, LayoutHelper.createLinear(previewSizeDp, previewSizeDp, Gravity.CENTER_HORIZONTAL, 0, 8, 0, 8));

        if (!isGif) {
            String packTitle = extractStickerPackTitle(media, parentObject, account);
            if (!TextUtils.isEmpty(packTitle)) {
                TextView packView = new TextView(context);
                packView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
                packView.setGravity(Gravity.CENTER);
                packView.setMaxLines(1);
                packView.setEllipsize(TextUtils.TruncateAt.END);
                ThemeBind.textColor(packView, Theme.key_dialogTextGray3, resourcesProvider);
                packView.setText(packTitle);
                content.addView(packView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 0, 0, 6));
            }
        }

        TextView messageView = new TextView(context);
        messageView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        messageView.setGravity(Gravity.CENTER);
        ThemeBind.textColor(messageView, Theme.key_dialogTextBlack, resourcesProvider);
        messageView.setText(message);
        content.addView(messageView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 2, 0, 4));

        AlertDialog dialog = new AlertDialog.Builder(context, resourcesProvider)
                .setTitle(title)
                .setView(content)
                .setPositiveButton(LocaleController.getString(R.string.ProConfirmSendAction), (dialogInterface, which) -> onConfirmed.run())
                .setNegativeButton(LocaleController.getString(R.string.Cancel), null)
                .create();
        showDialogSafely(activity, fragment, dialog);
    }

    private static void bindPreviewMedia(
            BackupImageView imageView,
            Object media,
            @Nullable Object parentObject,
            boolean isGif
    ) {
        TLRPC.Document document = null;
        TLRPC.BotInlineResult inlineResult = null;
        if (media instanceof TLRPC.Document) {
            document = (TLRPC.Document) media;
        } else if (media instanceof TLRPC.BotInlineResult) {
            inlineResult = (TLRPC.BotInlineResult) media;
            document = inlineResult.document;
        }

        if (isGif) {
            imageView.getImageReceiver().setAllowStartAnimation(true);
            if (document != null) {
                TLRPC.PhotoSize photoThumb = FileLoader.getClosestPhotoSizeWithSize(document.thumbs, 320);
                TLRPC.VideoSize videoThumb = MessageObject.getDocumentVideoThumb(document);
                if (videoThumb != null) {
                    imageView.setImage(
                            ImageLocation.getForDocument(videoThumb, document), "140_140",
                            ImageLocation.getForDocument(photoThumb, document), "140_140",
                            null, null, null, 0L, 1, parentObject
                    );
                } else {
                    imageView.setImage(
                            ImageLocation.getForDocument(document), "140_140",
                            ImageLocation.getForDocument(photoThumb, document), "140_140",
                            null, document.size, 0, parentObject
                    );
                }
            } else if (inlineResult != null && inlineResult.content != null) {
                WebFile webFile = WebFile.createWithWebDocument(inlineResult.content);
                WebFile thumbWebFile = inlineResult.thumb != null ? WebFile.createWithWebDocument(inlineResult.thumb) : null;
                imageView.setImage(
                        ImageLocation.getForWebFile(webFile), "140_140",
                        thumbWebFile != null ? ImageLocation.getForWebFile(thumbWebFile) : null, "140_140",
                        null, 0L, 1, parentObject
                );
            }
            imageView.getImageReceiver().startAnimation();
        } else if (document != null) {
            TLRPC.PhotoSize thumb = FileLoader.getClosestPhotoSizeWithSize(document.thumbs, 90);
            SvgHelper.SvgDrawable svgThumb = DocumentObject.getSvgThumb(document, Theme.key_windowBackgroundGray, 0.5f);
            if (MessageObject.isAnimatedStickerDocument(document, true) || MessageObject.isVideoSticker(document)) {
                imageView.setImage(
                        ImageLocation.getForDocument(document), "140_140",
                        ImageLocation.getForDocument(thumb, document), null,
                        svgThumb, parentObject
                );
            } else {
                imageView.setImage(
                        ImageLocation.getForDocument(document), "140_140",
                        ImageLocation.getForDocument(thumb, document), null,
                        "webp", document.size, 1, parentObject
                );
            }
        }
    }

    @Nullable
    private static String extractStickerEmoji(Object media, int account) {
        TLRPC.Document document = media instanceof TLRPC.Document
                ? (TLRPC.Document) media
                : (media instanceof TLRPC.BotInlineResult ? ((TLRPC.BotInlineResult) media).document : null);
        if (document == null) {
            return null;
        }
        String emoticon = MessageObject.findAnimatedEmojiEmoticon(document, null);
        if (!TextUtils.isEmpty(emoticon)) {
            return emoticon;
        }
        if (document.attributes != null) {
            for (int i = 0; i < document.attributes.size(); i++) {
                TLRPC.DocumentAttribute attr = document.attributes.get(i);
                if (attr instanceof TLRPC.TL_documentAttributeSticker && !TextUtils.isEmpty(attr.alt)) {
                    return attr.alt;
                }
            }
        }
        try {
            return MediaDataController.getInstance(account).getEmojiForSticker(document.id);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    private static String extractStickerPackTitle(Object media, @Nullable Object parentObject, int account) {
        if (parentObject instanceof TLRPC.TL_messages_stickerSet) {
            TLRPC.TL_messages_stickerSet set = (TLRPC.TL_messages_stickerSet) parentObject;
            if (set.set != null && !TextUtils.isEmpty(set.set.title)) {
                return set.set.title;
            }
        } else if (parentObject instanceof TLRPC.StickerSetCovered) {
            TLRPC.StickerSetCovered covered = (TLRPC.StickerSetCovered) parentObject;
            if (covered.set != null && !TextUtils.isEmpty(covered.set.title)) {
                return covered.set.title;
            }
        }
        TLRPC.Document document = media instanceof TLRPC.Document
                ? (TLRPC.Document) media
                : (media instanceof TLRPC.BotInlineResult ? ((TLRPC.BotInlineResult) media).document : null);
        if (document != null) {
            long setId = MessageObject.getStickerSetId(document);
            if (setId != 0) {
                try {
                    TLRPC.TL_messages_stickerSet set = MediaDataController.getInstance(account).getStickerSetById(setId);
                    if (set != null && set.set != null && !TextUtils.isEmpty(set.set.title)) {
                        return set.set.title;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static void showSimpleSendConfirm(
            Context context,
            BaseFragment fragment,
            Theme.ResourcesProvider resourcesProvider,
            CharSequence title,
            CharSequence message,
            Runnable onConfirmed
    ) {
        if (context == null || onConfirmed == null) {
            return;
        }
        Activity activity = AndroidUtilities.findActivity(context);
        if (activity != null && !isActivityAlive(activity)) {
            return;
        }
        if (isActiveConfirmDialogShowing()) {
            return;
        }
        AlertDialog dialog = new AlertDialog.Builder(context, resourcesProvider)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton(LocaleController.getString(R.string.ProConfirmSendAction), (dialogInterface, which) -> onConfirmed.run())
                .setNegativeButton(LocaleController.getString(R.string.Cancel), null)
                .create();
        showDialogSafely(activity, fragment, dialog);
    }

    /**
     * Temporarily locks a destructive dialog's red confirmation button for
     * {@link #DESTRUCTIVE_CONFIRM_DELAY_MS} with a live countdown label (e.g. {@code Delete (2)} ->
     * {@code Delete (1)} -> {@code Delete}). Does not replace {@code AlertDialog}'s dismiss
     * listener so {@link BaseFragment#showDialog} retains ownership of lifecycle cleanup.
     */
    public static DestructiveButtonGuard attachDestructiveButtonDelay(
            AlertDialog dialog,
            TextView button,
            CharSequence baseText,
            boolean enabled
    ) {
        DestructiveButtonGuard guard = new DestructiveButtonGuard(dialog, button, baseText, enabled);
        guard.start();
        return guard;
    }

    public static final class DestructiveButtonGuard {
        private final AlertDialog dialog;
        private final TextView button;
        private final boolean delayEnabled;
        private CharSequence baseText;
        private long unlockAtElapsedMs;
        private boolean cancelled;
        private boolean unlocked;
        private final Runnable tickRunnable = this::onTick;
        private final View.OnAttachStateChangeListener detachListener = new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                cancel();
            }
        };

        private DestructiveButtonGuard(AlertDialog dialog, TextView button, CharSequence baseText, boolean delayEnabled) {
            this.dialog = dialog;
            this.button = button;
            this.baseText = baseText != null ? baseText : "";
            this.delayEnabled = delayEnabled;
        }

        private void start() {
            if (button == null || dialog == null) {
                unlocked = true;
                return;
            }
            if (!shouldDelayDestructiveChatAction(delayEnabled)) {
                unlocked = true;
                button.setText(baseText);
                return;
            }
            unlockAtElapsedMs = SystemClock.elapsedRealtime() + DESTRUCTIVE_CONFIRM_DELAY_MS;
            button.addOnAttachStateChangeListener(detachListener);
            onTick();
        }

        public void updateBaseText(CharSequence newBaseText) {
            this.baseText = newBaseText != null ? newBaseText : "";
            if (button == null || cancelled) {
                return;
            }
            if (unlocked || !shouldDelayDestructiveChatAction(delayEnabled)) {
                button.setText(this.baseText);
                return;
            }
            long remainingMs = unlockAtElapsedMs - SystemClock.elapsedRealtime();
            if (shouldKeepButtonLocked(remainingMs)) {
                button.setText(formatCountdownButtonText(this.baseText, remainingMs));
            } else {
                unlock();
            }
        }

        private void onTick() {
            if (cancelled || button == null || dialog == null || !dialog.isShowing()) {
                cancel();
                return;
            }
            long remainingMs = unlockAtElapsedMs - SystemClock.elapsedRealtime();
            if (shouldKeepButtonLocked(remainingMs)) {
                button.setEnabled(false);
                button.setClickable(false);
                button.setAlpha(0.5f);
                button.setText(formatCountdownButtonText(baseText, remainingMs));
                AndroidUtilities.runOnUIThread(tickRunnable, computeNextTickDelayMs(remainingMs));
            } else {
                unlock();
            }
        }

        private void unlock() {
            if (cancelled || dialog == null || !dialog.isShowing()) {
                cancel();
                return;
            }
            unlocked = true;
            AndroidUtilities.cancelRunOnUIThread(tickRunnable);
            if (button != null) {
                button.removeOnAttachStateChangeListener(detachListener);
                button.setEnabled(true);
                button.setClickable(true);
                button.setFocusable(true);
                button.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
                button.setAlpha(1.0f);
                button.setText(baseText);
                button.setContentDescription(baseText);
                button.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
            }
        }

        public void cancel() {
            cancelled = true;
            AndroidUtilities.cancelRunOnUIThread(tickRunnable);
            if (button != null) {
                button.removeOnAttachStateChangeListener(detachListener);
            }
        }
    }

    private static boolean isActiveConfirmDialogShowing() {
        AlertDialog existing = activeConfirmDialogRef != null ? activeConfirmDialogRef.get() : null;
        return existing != null && existing.isShowing();
    }

    private static boolean isActivityAlive(Activity activity) {
        if (activity == null || activity.isFinishing()) {
            return false;
        }
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.JELLY_BEAN_MR1 || !activity.isDestroyed();
    }

    private static boolean showDialogSafely(Activity activity, BaseFragment fragment, AlertDialog dialog) {
        try {
            if (fragment != null && fragment.getParentActivity() != null && (activity == null || fragment.getParentActivity() == activity)) {
                if (fragment.showDialog(dialog) != null) {
                    activeConfirmDialogRef = new WeakReference<>(dialog);
                    return true;
                }
                return false;
            } else if (activity == null || isActivityAlive(activity)) {
                dialog.show();
                activeConfirmDialogRef = new WeakReference<>(dialog);
                return true;
            }
        } catch (Exception e) {
            FileLog.e(e);
        }
        return false;
    }
}
