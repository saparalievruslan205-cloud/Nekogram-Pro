package tw.nekomimi.nekogram.helpers;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.telegram.messenger.AccountInstance;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.Emoji;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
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

    public static boolean shouldConfirmSingleTapSticker(
            boolean confirmSendSticker,
            boolean fromSingleTap,
            boolean alreadyConfirmed,
            int scheduleDate,
            boolean silent
    ) {
        return confirmSendSticker && fromSingleTap && !alreadyConfirmed && scheduleDate == 0 && !silent;
    }

    public static boolean shouldConfirmSingleTapGif(
            boolean confirmSendGif,
            boolean fromSingleTap,
            boolean alreadyConfirmed,
            int scheduleDate,
            boolean silent
    ) {
        return confirmSendGif && fromSingleTap && !alreadyConfirmed && scheduleDate == 0 && !silent;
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
        showDialogSafely(activity, fragment, dialog);
    }

    public static void confirmSendSticker(
            Context context,
            BaseFragment fragment,
            Theme.ResourcesProvider resourcesProvider,
            Runnable onConfirmed
    ) {
        showSimpleSendConfirm(
                context,
                fragment,
                resourcesProvider,
                LocaleController.getString(R.string.ProConfirmSendStickerTitle),
                LocaleController.getString(R.string.ProConfirmSendStickerMessage),
                onConfirmed
        );
    }

    public static void confirmSendGif(
            Context context,
            BaseFragment fragment,
            Theme.ResourcesProvider resourcesProvider,
            Runnable onConfirmed
    ) {
        showSimpleSendConfirm(
                context,
                fragment,
                resourcesProvider,
                LocaleController.getString(R.string.ProConfirmSendGifTitle),
                LocaleController.getString(R.string.ProConfirmSendGifMessage),
                onConfirmed
        );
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
            unlocked = true;
            AndroidUtilities.cancelRunOnUIThread(tickRunnable);
            if (button != null) {
                button.removeOnAttachStateChangeListener(detachListener);
                button.setEnabled(true);
                button.setClickable(true);
                button.setAlpha(1.0f);
                button.setText(baseText);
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

    private static void showDialogSafely(Activity activity, BaseFragment fragment, AlertDialog dialog) {
        try {
            if (fragment != null && fragment.getParentActivity() != null && (activity == null || fragment.getParentActivity() == activity)) {
                if (fragment.showDialog(dialog) != null) {
                    activeConfirmDialogRef = new WeakReference<>(dialog);
                }
            } else if (activity == null || isActivityAlive(activity)) {
                dialog.show();
                activeConfirmDialogRef = new WeakReference<>(dialog);
            }
        } catch (Exception e) {
            FileLog.e(e);
        }
    }
}
