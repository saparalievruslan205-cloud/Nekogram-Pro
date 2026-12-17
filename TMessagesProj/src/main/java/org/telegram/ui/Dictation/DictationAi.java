// [DICTATION] AI styles for the dictation island. Uses the SAME tones as the composer's AI button / AIEditorAlert
// (AiTonesController → TL_aicompose tones, rendered with their custom emoji) and the same request
// (messages.composeMessageWithAI). "Enhance" = the default style (server: the default "voice" tone, made for transcribed
// speech — drops filler words and repetitions, fixes punctuation), or a user-configured Nexus custom LLM provider.
// Encrypted (secret) chats are strictly blocked before any network request.
package org.telegram.ui.Dictation;

import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import org.telegram.messenger.AiTonesController;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_aicompose;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;

import tw.nekomimi.nekogram.nexus.dictation.NexusDictationCleaner;
import tw.nekomimi.nekogram.nexus.dictation.NexusDictationConfig;

public class DictationAi {

    /** One entry of the styles menu. */
    public static class Style {
        private final String title;
        public final long emojiId;       // custom emoji of a server tone (0 = none)
        public final TL_aicompose.AiComposeTone tone; // null = Enhance
        public final boolean enhance;
        public boolean proofread;       // [AI-INLINE] Fix: spelling / punctuation (composeMessageWithAI.proofread)
        public String translateLang;    // [AI-INLINE] Translate to this language
        public int iconRes;             // [AI-INLINE] menu icon for a style without an emoji

        Style(String title, long emojiId, TL_aicompose.AiComposeTone tone, boolean enhance) {
            this.title = title;
            this.emojiId = emojiId;
            this.tone = tone;
            this.enhance = enhance;
        }

        public String title() {
            return enhance ? LocaleController.getString(R.string.SpeechToTextEnhance) : title;
        }

        /** [AI-INLINE] Translate into {@code lang}; titled with the language's name */
        public static Style translate(String lang) {
            final Style s = new Style(org.telegram.ui.Components.TranslateAlert2.capitalFirst(org.telegram.ui.Components.TranslateAlert2.languageName(lang)), 0, null, false);
            s.translateLang = lang;
            s.iconRes = R.drawable.outline_ai_translate2;
            return s;
        }
    }

    /** [AI-INLINE] Enhance on a typed text: the AI editor's Fix (proofread), not the "voice" tone made for speech */
    public static final Style ENHANCE_TEXT = new Style(null, 0, null, true);
    static {
        ENHANCE_TEXT.proofread = true;
    }

    public interface Result {
        /** {@code text} null = failed; {@code error} is the server's (null on a timeout / custom provider failure). */
        void done(String text, TLRPC.TL_error error);
    }

    @VisibleForTesting
    public interface TelegramCallback {
        void onResult(@Nullable String resultText, @Nullable TLRPC.TL_error error);
    }

    @VisibleForTesting
    public interface Transport {
        int sendTelegramRequest(@NonNull TLRPC.TL_messages_composeMessageWithAI req, @NonNull TelegramCallback callback);
        void cancelTelegramRequest(int requestId);
        @NonNull
        NexusDictationCleaner.Handle runCustomCleaner(long dialogId, @NonNull String text, @NonNull NexusDictationCleaner.Callback callback);
        void post(@NonNull Runnable r);
        void postDelayed(@NonNull Runnable r, long delayMs);
        void cancelPosted(@NonNull Runnable r);
        long nowMs();
    }

    private static final class DefaultTransport implements Transport {
        private final int currentAccount;

        DefaultTransport(int currentAccount) {
            this.currentAccount = currentAccount;
        }

        @Override
        public int sendTelegramRequest(@NonNull TLRPC.TL_messages_composeMessageWithAI req, @NonNull TelegramCallback callback) {
            return ConnectionsManager.getInstance(currentAccount).sendRequestTyped(req, AndroidUtilities::runOnUIThread, (res, err) -> {
                final String text = res != null && res.result_text != null && !TextUtils.isEmpty(res.result_text.text)
                        ? res.result_text.text
                        : null;
                callback.onResult(text, err);
            });
        }

        @Override
        public void cancelTelegramRequest(int requestId) {
            ConnectionsManager.getInstance(currentAccount).cancelRequest(requestId, true);
        }

        @NonNull
        @Override
        public NexusDictationCleaner.Handle runCustomCleaner(long dialogId, @NonNull String text, @NonNull NexusDictationCleaner.Callback callback) {
            return NexusDictationCleaner.clean(ApplicationLoader.applicationContext, dialogId, text, callback);
        }

        @Override
        public void post(@NonNull Runnable r) {
            AndroidUtilities.runOnUIThread(r);
        }

        @Override
        public void postDelayed(@NonNull Runnable r, long delayMs) {
            AndroidUtilities.runOnUIThread(r, delayMs);
        }

        @Override
        public void cancelPosted(@NonNull Runnable r) {
            AndroidUtilities.cancelRunOnUIThread(r);
        }

        @Override
        public long nowMs() {
            return System.currentTimeMillis();
        }
    }

    private final class ActiveCall {
        final long callId;
        volatile boolean finished;
        volatile int tgRequestId = -1;
        volatile NexusDictationCleaner.Handle customHandle;
        volatile Runnable timeoutRunnable;
        volatile Runnable deliverRunnable;

        ActiveCall(long callId) {
            this.callId = callId;
        }

        void cancel() {
            if (finished) {
                return;
            }
            finished = true;
            final Runnable t = timeoutRunnable;
            timeoutRunnable = null;
            if (t != null) {
                transport.cancelPosted(t);
            }
            final Runnable d = deliverRunnable;
            deliverRunnable = null;
            if (d != null) {
                transport.cancelPosted(d);
            }
            final int reqId = tgRequestId;
            tgRequestId = -1;
            if (reqId >= 0) {
                transport.cancelTelegramRequest(reqId);
            }
            final NexusDictationCleaner.Handle handle = customHandle;
            customHandle = null;
            if (handle != null) {
                handle.cancel();
            }
        }
    }

    public static final Style ENHANCE = new Style(null, 0, null, true);

    private static final long TIMEOUT_MS = 25_000L;
    private static final long CUSTOM_TIMEOUT_MS = 12_500L;
    private static final long TELEGRAM_MIN_SHIMMER_MS = 900L;

    private final int currentAccount;
    private final Transport transport;
    private final AtomicLong callIdSeq = new AtomicLong(0);
    private volatile ActiveCall activeCall;

    public DictationAi(int currentAccount) {
        this.currentAccount = currentAccount;
        this.transport = new DefaultTransport(currentAccount);
        try {
            MessagesController.getInstance(currentAccount).getTonesController().load();
        } catch (Exception ignore) {}
    }

    @VisibleForTesting
    public DictationAi(int currentAccount, @NonNull Transport transport) {
        this.currentAccount = currentAccount;
        this.transport = transport;
    }

    /** The account's AI tones (from the server); empty until they're loaded. */
    public ArrayList<Style> styles() {
        final ArrayList<Style> list = new ArrayList<>();
        final AiTonesController c = MessagesController.getInstance(currentAccount).getTonesController();
        if (c != null) {
            for (TL_aicompose.AiComposeTone tone : c.tones) {
                if (tone == null || TextUtils.isEmpty(tone.title)) continue;
                list.add(new Style(tone.title, tone.emoji_id, tone, false));
            }
        }
        return list;
    }

    public static boolean shouldUseCustomProvider(@Nullable Style style) {
        return style != null
                && style.enhance
                && !style.proofread
                && style.translateLang == null
                && style.tone == null
                && NexusDictationConfig.isUsingCustomProvider();
    }

    public void cancel() {
        final ActiveCall prev = activeCall;
        activeCall = null;
        if (prev != null) {
            prev.cancel();
        }
    }

    public void apply(Style style, String text, Result result) {
        apply(style, text, 0L, result);
    }

    public void apply(Style style, String text, long dialogId, Result result) {
        cancel();
        if (result == null) {
            return;
        }
        if (DialogObject.isEncryptedDialog(dialogId)) {
            transport.post(() -> result.done(null, null));
            return;
        }
        if (style == null || TextUtils.isEmpty(text)
                || (!style.enhance && style.tone == null && !style.proofread && style.translateLang == null)) {
            transport.post(() -> result.done(null, null));
            return;
        }

        final ActiveCall call = new ActiveCall(callIdSeq.incrementAndGet());
        activeCall = call;

        if (shouldUseCustomProvider(style)) {
            final Runnable timeoutRunnable = () -> {
                if (activeCall != call || call.finished) {
                    return;
                }
                activeCall = null;
                call.cancel();
                result.done(null, null);
            };
            call.timeoutRunnable = timeoutRunnable;
            transport.postDelayed(timeoutRunnable, CUSTOM_TIMEOUT_MS);

            call.customHandle = transport.runCustomCleaner(dialogId, text, new NexusDictationCleaner.Callback() {
                @Override
                public void onSuccess(@NonNull String cleanedText) {
                    transport.post(() -> {
                        if (activeCall != call || call.finished) {
                            return;
                        }
                        activeCall = null;
                        call.finished = true;
                        final Runnable t = call.timeoutRunnable;
                        call.timeoutRunnable = null;
                        if (t != null) {
                            transport.cancelPosted(t);
                        }
                        call.customHandle = null;
                        // No artificial 900ms delay for third-party providers
                        result.done(cleanedText, null);
                    });
                }

                @Override
                public void onFailure(@NonNull String errorCode) {
                    transport.post(() -> {
                        if (activeCall != call || call.finished) {
                            return;
                        }
                        activeCall = null;
                        call.finished = true;
                        final Runnable t = call.timeoutRunnable;
                        call.timeoutRunnable = null;
                        if (t != null) {
                            transport.cancelPosted(t);
                        }
                        call.customHandle = null;
                        result.done(null, null);
                    });
                }
            });
            return;
        }

        final long started = transport.nowMs();
        final TLRPC.TL_messages_composeMessageWithAI req = new TLRPC.TL_messages_composeMessageWithAI();
        final TLRPC.TL_textWithEntities t = new TLRPC.TL_textWithEntities();
        t.text = text;
        req.text = t;
        if (style.translateLang != null) {
            req.translate_to_lang = style.translateLang;
        } else if (style.proofread) {
            req.proofread = true;
        } else if (style.enhance) {
            req.tone = TL_aicompose.InputAiComposeTone.fromDefault("voice");
        } else {
            req.tone = TL_aicompose.InputAiComposeTone.from(style.tone);
        }

        // Per-call timeout bound strictly to this ActiveCall token; stale timers cannot cancel newer calls.
        final Runnable timeoutRunnable = () -> {
            if (activeCall != call || call.finished) {
                return;
            }
            activeCall = null;
            call.cancel();
            result.done(null, null);
        };
        call.timeoutRunnable = timeoutRunnable;
        transport.postDelayed(timeoutRunnable, TIMEOUT_MS);

        final int reqId = transport.sendTelegramRequest(req, (resText, err) -> {
            if (activeCall != call || call.finished) {
                return;
            }
            final Runnable tr = call.timeoutRunnable;
            call.timeoutRunnable = null;
            if (tr != null) {
                transport.cancelPosted(tr);
            }
            call.tgRequestId = -1;
            if (!TextUtils.isEmpty(resText)) {
                // Keep the "Enhancing…" shimmer on screen for at least a beat for Telegram AI
                final long wait = Math.max(0L, TELEGRAM_MIN_SHIMMER_MS - (transport.nowMs() - started));
                if (wait == 0L) {
                    activeCall = null;
                    call.finished = true;
                    result.done(resText, null);
                } else {
                    final Runnable deliver = () -> {
                        if (activeCall != call || call.finished) {
                            return;
                        }
                        activeCall = null;
                        call.finished = true;
                        call.deliverRunnable = null;
                        result.done(resText, null);
                    };
                    call.deliverRunnable = deliver;
                    transport.postDelayed(deliver, wait);
                }
            } else {
                activeCall = null;
                call.finished = true;
                result.done(null, err);
            }
        });
        if (activeCall == call && !call.finished) {
            call.tgRequestId = reqId;
        } else if (reqId >= 0) {
            transport.cancelTelegramRequest(reqId);
        }
    }
}
