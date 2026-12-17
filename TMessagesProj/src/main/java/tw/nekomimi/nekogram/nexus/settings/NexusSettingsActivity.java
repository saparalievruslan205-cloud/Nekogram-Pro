package tw.nekomimi.nekogram.nexus.settings;

import android.content.Context;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.widget.FrameLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.DownloadController;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationsService;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.browser.Browser;
import org.telegram.messenger.video.VideoAds;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.TextCheckCell;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.RoundVideoSettingsActivity;

import java.util.ArrayList;
import java.util.Locale;

import tw.nekomimi.nekogram.NekoConfig;
import tw.nekomimi.nekogram.downloads.DownloadQueuePolicy;
import tw.nekomimi.nekogram.helpers.remote.UpdateHelper;
import tw.nekomimi.nekogram.nexus.NexusVisualConfig;
import tw.nekomimi.nekogram.nexus.avatarframe.NexusAvatarFrameEditorActivity;
import tw.nekomimi.nekogram.nexus.bubbles.NexusBubbleEditorActivity;
import tw.nekomimi.nekogram.nexus.dictation.NexusDictationConfig;
import tw.nekomimi.nekogram.nexus.profile.NexusProfileEditorActivity;
import tw.nekomimi.nekogram.nexus.push.NexusPushConfig;
import tw.nekomimi.nekogram.nexus.push.NexusPushWatchdog;
import tw.nekomimi.nekogram.nexus.push.NexusRomOptimizationHelper;
import tw.nekomimi.nekogram.playback.MediaPlaybackResumeStore;
import tw.nekomimi.nekogram.roundvideo.RoundVideoQualityConfig;
import tw.nekomimi.nekogram.settings.BaseNekoSettingsActivity;

/**
 * Unified Nexus settings screen holding all Pro/Nexus features while keeping
 * original {@link tw.nekomimi.nekogram.settings.NekoSettingsActivity} intact.
 * Preserves existing {@link NekoConfig}, {@link RoundVideoQualityConfig}, and
 * {@link MediaPlaybackResumeStore} preference keys so user settings migrate seamlessly.
 */
public class NexusSettingsActivity extends BaseNekoSettingsActivity {

    // Media & Quality
    private final int sendMaxMediaQualityRow = rowId++;
    private final int sendMaxMediaQualityWifiOnlyRow = rowId++;
    private final int preferOriginalQualityRow = rowId++;
    private final int roundVideoQualityRow = rowId++;
    private final int roundVideoSettingsRow = rowId++;
    private final int rememberMediaPositionRow = rowId++;
    private final int downloadQueueRow = rowId++;

    // Camera & Safety
    private final int disabledInstantCameraRow = rowId++;
    private final int askBeforeCallRow = rowId++;
    private final int confirmMediaWithoutPreviewRow = rowId++;
    private final int confirmSendStickerRow = rowId++;
    private final int confirmSendGifRow = rowId++;
    private final int confirmAVRow = rowId++;
    private final int confirmClearOrDeleteChatRow = rowId++;

    // Appearance
    private final int inputSnowflakesRow = rowId++;
    private final int bubbleStudioRow = rowId++;
    private final int avatarFrameStudioRow = rowId++;
    private final int profileStudioRow = rowId++;

    // Privacy & Notifications
    private final int hideSponsoredRow = rowId++;
    private final int pushKeepAliveRow = rowId++;
    private final int pushAggressiveReconnectRow = rowId++;
    private final int pushOpenAutoStartRow = rowId++;
    private final int pushOpenBatteryRow = rowId++;
    private final int pushOpenBackgroundRow = rowId++;

    // Dictation & AI
    private final int dictationProviderRow = rowId++;
    private final int dictationApiKeyRow = rowId++;
    private final int dictationGetGeminiKeyRow = rowId++;
    private final int dictationModelRow = rowId++;
    private final int dictationBaseUrlRow = rowId++;
    private final int dictationCleanupLevelRow = rowId++;
    private final int dictationAutoEnhanceRow = rowId++;
    private final int dictationRemoveSelfCorrectionsRow = rowId++;
    private final int dictationEnhanceWholeDraftRow = rowId++;
    private final int dictationCustomPromptRow = rowId++;

    // Updates
    private final int checkUpdateRow = rowId++;
    private final int buildVersionRow = rowId++;

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        // 1. Media & Quality
        items.add(UItem.asHeader(LocaleController.getString(R.string.NexusSectionMediaQuality)));
        items.add(UItem.asCheck(
                sendMaxMediaQualityRow,
                LocaleController.getString(R.string.ProSendMaxMediaQuality),
                LocaleController.getString(R.string.ProSendMaxMediaQualityDesc)
        ).slug("sendMaxMediaQuality").setChecked(NekoConfig.sendMaxMediaQuality));
        if (NekoConfig.sendMaxMediaQuality) {
            items.add(UItem.asCheck(
                    sendMaxMediaQualityWifiOnlyRow,
                    LocaleController.getString(R.string.ProSendMaxMediaQualityWifiOnly),
                    LocaleController.getString(R.string.ProSendMaxMediaQualityWifiOnlyDesc)
            ).slug("sendMaxMediaQualityWifiOnly").setChecked(NekoConfig.sendMaxMediaQualityWifiOnly));
        }
        items.add(UItem.asCheck(
                preferOriginalQualityRow,
                LocaleController.getString(R.string.ProWatchVideoOriginalQuality),
                LocaleController.getString(R.string.ProWatchVideoOriginalQualityDesc)
        ).slug("preferOriginalQuality").setChecked(NekoConfig.preferOriginalQuality));
        items.add(UItem.asCheck(
                roundVideoQualityRow,
                LocaleController.getString(R.string.ProRoundVideoQualityTitle),
                LocaleController.getString(R.string.ProRoundVideoQualityDesc)
        ).slug("roundVideoQuality").setChecked(RoundVideoQualityConfig.isEnabled()));
        items.add(TextDetailSettingsCellFactory.of(
                roundVideoSettingsRow,
                LocaleController.getString(R.string.RoundVideoSettings),
                LocaleController.getString(R.string.NexusRoundVideoSettingsDesc)
        ).slug("roundVideoSettings"));
        items.add(UItem.asCheck(
                rememberMediaPositionRow,
                LocaleController.getString(R.string.ProResumePlaybackTitle),
                LocaleController.getString(R.string.ProResumePlaybackDesc)
        ).slug("rememberMediaPosition").setChecked(MediaPlaybackResumeStore.getInstance().isEnabled()));
        items.add(TextDetailSettingsCellFactory.of(
                downloadQueueRow,
                LocaleController.getString(R.string.NexusDownloadQueueTitle),
                formatDownloadQueueSubtitle()
        ).slug("downloadQueue"));
        items.add(UItem.asShadow(null));

        // 2. Camera & Safety
        items.add(UItem.asHeader(LocaleController.getString(R.string.NexusSectionCameraSafety)));
        items.add(UItem.asCheck(
                disabledInstantCameraRow,
                LocaleController.getString(R.string.DisableInstantCamera),
                LocaleController.getString(R.string.ProAttachCameraDisableDesc)
        ).slug("disabledInstantCamera").setChecked(NekoConfig.disableInstantCamera));
        items.add(UItem.asCheck(
                askBeforeCallRow,
                LocaleController.getString(R.string.AskBeforeCalling)
        ).slug("confirmCall").setChecked(NekoConfig.askBeforeCall));
        items.add(UItem.asCheck(
                confirmMediaWithoutPreviewRow,
                LocaleController.getString(R.string.ProConfirmMediaWithoutPreview),
                LocaleController.getString(R.string.ProConfirmMediaWithoutPreviewDesc)
        ).slug("confirmMediaWithoutPreview").setChecked(NekoConfig.confirmMediaWithoutPreview));
        items.add(UItem.asCheck(
                confirmSendStickerRow,
                LocaleController.getString(R.string.ProConfirmSendSticker)
        ).slug("confirmSendSticker").setChecked(NekoConfig.confirmSendSticker));
        items.add(UItem.asCheck(
                confirmSendGifRow,
                LocaleController.getString(R.string.ProConfirmSendGif)
        ).slug("confirmSendGif").setChecked(NekoConfig.confirmSendGif));
        items.add(UItem.asCheck(
                confirmAVRow,
                LocaleController.getString(R.string.ConfirmAVMessage)
        ).slug("confirmAV").setChecked(NekoConfig.confirmAVMessage));
        items.add(UItem.asCheck(
                confirmClearOrDeleteChatRow,
                LocaleController.getString(R.string.ProConfirmClearOrDeleteChat),
                LocaleController.getString(R.string.ProConfirmClearOrDeleteChatDesc)
        ).slug("confirmClearOrDeleteChat").setChecked(NekoConfig.confirmClearOrDeleteChat));
        items.add(UItem.asShadow(LocaleController.getString(R.string.ProConfirmSectionFooter)));

        // 3. Appearance
        items.add(UItem.asHeader(LocaleController.getString(R.string.NexusSectionAppearance)));
        items.add(UItem.asCheck(
                inputSnowflakesRow,
                LocaleController.getString(R.string.NexusInputSnowflakesTitle),
                LocaleController.getString(R.string.NexusInputSnowflakesDesc)
        ).slug("inputPanelSnowflakes").setChecked(NexusVisualConfig.isInputPanelSnowflakesEnabled()));
        items.add(TextDetailSettingsCellFactory.of(
                bubbleStudioRow,
                LocaleController.getString(R.string.NexusBubbleStudioTitle),
                LocaleController.getString(R.string.NexusBubbleStudioDesc)
        ).slug("nexusBubbleStudio"));
        items.add(TextDetailSettingsCellFactory.of(
                avatarFrameStudioRow,
                LocaleController.getString(R.string.NexusAvatarFrameTitle),
                LocaleController.getString(R.string.NexusAvatarFrameSubtitle)
        ).slug("nexusAvatarFrameStudio"));
        items.add(TextDetailSettingsCellFactory.of(
                profileStudioRow,
                LocaleController.getString(R.string.NexusProfileStudio),
                LocaleController.getString(R.string.NexusProfileStudioSubtitle)
        ).slug("nexusProfileStudio"));
        items.add(UItem.asShadow(null));

        // 4. Privacy & Notifications
        items.add(UItem.asHeader(LocaleController.getString(R.string.NexusSectionPrivacyNotifications)));
        items.add(UItem.asCheck(
                hideSponsoredRow,
                LocaleController.getString(R.string.HideSponsored)
        ).slug("hideSponsored").setChecked(NekoConfig.hideSponsored));
        fillPushNotificationItems(items);
        items.add(UItem.asShadow(null));

        // 5. Dictation & AI
        fillDictationAiItems(items);

        // 6. Updates
        items.add(UItem.asHeader(LocaleController.getString(R.string.NexusSectionUpdates)));
        if (getParentActivity() instanceof LaunchActivity) {
            items.add(TextDetailSettingsCellFactory.of(
                    checkUpdateRow,
                    LocaleController.getString(R.string.CheckUpdate),
                    UpdateHelper.formatDateUpdate(SharedConfig.lastUpdateCheckTime)
            ).slug("checkUpdate"));
        }
        items.add(TextSettingsCellFactory.of(
                buildVersionRow,
                LocaleController.getString(R.string.NexusVersionTitle),
                String.format(Locale.US, "%s (%d)", BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        ).slug("buildVersion"));
        items.add(UItem.asShadow(null));
    }

    private void fillPushNotificationItems(ArrayList<UItem> items) {
        items.add(UItem.asCheck(
                pushKeepAliveRow,
                LocaleController.getString(R.string.NexusPushKeepAliveTitle),
                LocaleController.getString(R.string.NexusPushKeepAliveSummary)
        ).slug("nexusPushKeepAlive").setChecked(NexusPushConfig.isEffectiveForegroundPushEnabled()));
        items.add(UItem.asCheck(
                pushAggressiveReconnectRow,
                LocaleController.getString(R.string.NexusPushAggressiveReconnectTitle),
                LocaleController.getString(R.string.NexusPushAggressiveReconnectSummary)
        ).slug("nexusPushAggressiveReconnect").setChecked(NexusPushConfig.isAggressiveReconnectEnabled()));

        Context ctx = getParentActivity();
        if (ctx != null) {
            if (NexusPushConfig.isChineseRomDetected() || NexusRomOptimizationHelper.hasAutoStartSettings(ctx)) {
                String romName = NexusPushConfig.getDetectedRomName();
                items.add(TextDetailSettingsCellFactory.of(
                        pushOpenAutoStartRow,
                        LocaleController.getString(R.string.NexusPushOpenAutoStart),
                        TextUtils.isEmpty(romName) ? LocaleController.getString(R.string.NexusPushKeepAliveSummary) : romName
                ).slug("nexusPushAutoStart"));
            }
            items.add(TextSettingsCellFactory.of(
                    pushOpenBatteryRow,
                    LocaleController.getString(R.string.NexusPushOpenBatteryOptimization),
                    NexusRomOptimizationHelper.isIgnoringBatteryOptimizations(ctx) ? "✓" : ""
            ).slug("nexusPushBattery"));
            if (NexusRomOptimizationHelper.hasBackgroundActivitySettings(ctx)) {
                items.add(TextSettingsCellFactory.of(
                        pushOpenBackgroundRow,
                        LocaleController.getString(R.string.NexusPushOpenBackgroundActivity),
                        ""
                ).slug("nexusPushBackground"));
            }
        }
    }

    private void fillDictationAiItems(ArrayList<UItem> items) {
        items.add(UItem.asHeader(LocaleController.getString(R.string.NexusSectionDictationAi)));
        NexusDictationConfig.Provider provider = NexusDictationConfig.getProvider();
        items.add(TextSettingsCellFactory.of(
                dictationProviderRow,
                LocaleController.getString(R.string.NexusDictationProvider),
                formatDictationProvider(provider)
        ).slug("nexusDictationProvider"));
        if (provider != NexusDictationConfig.Provider.TELEGRAM_AI) {
            items.add(TextSettingsCellFactory.of(
                    dictationApiKeyRow,
                    LocaleController.getString(R.string.NexusDictationApiKey),
                    LocaleController.getString(NexusDictationConfig.hasApiKey(provider)
                            ? R.string.NexusDictationApiKeySet
                            : R.string.NexusDictationApiKeyNotSet)
            ).slug("nexusDictationApiKey"));
            if (provider == NexusDictationConfig.Provider.GEMINI) {
                items.add(TextDetailSettingsCellFactory.of(
                        dictationGetGeminiKeyRow,
                        LocaleController.getString(R.string.NexusDictationGetGeminiKey),
                        LocaleController.getString(R.string.NexusDictationGetGeminiKeyInfo)
                ).slug("nexusDictationGetGeminiKey"));
            }
            items.add(TextSettingsCellFactory.of(
                    dictationModelRow,
                    LocaleController.getString(R.string.NexusDictationModel),
                    NexusDictationConfig.getEffectiveModel()
            ).slug("nexusDictationModel"));
            if (provider == NexusDictationConfig.Provider.OPENAI_COMPATIBLE) {
                items.add(TextDetailSettingsCellFactory.of(
                        dictationBaseUrlRow,
                        LocaleController.getString(R.string.NexusDictationBaseUrl),
                        NexusDictationConfig.getEffectiveBaseUrl()
                ).slug("nexusDictationBaseUrl"));
            }
            items.add(TextSettingsCellFactory.of(
                    dictationCleanupLevelRow,
                    LocaleController.getString(R.string.NexusDictationCleanupLevel),
                    formatCleanupLevel(NexusDictationConfig.getCleanupLevel())
            ).slug("nexusDictationCleanupLevel"));
            String customPrompt = NexusDictationConfig.getCustomSystemPrompt();
            items.add(TextDetailSettingsCellFactory.of(
                    dictationCustomPromptRow,
                    LocaleController.getString(R.string.NexusDictationCustomPrompt),
                    TextUtils.isEmpty(customPrompt)
                            ? LocaleController.getString(R.string.NexusDictationCustomPromptDefault)
                            : customPrompt
            ).slug("nexusDictationCustomPrompt"));
        }
        items.add(UItem.asCheck(
                dictationAutoEnhanceRow,
                LocaleController.getString(R.string.NexusDictationAutoEnhance),
                LocaleController.getString(R.string.NexusDictationAutoEnhanceInfo)
        ).slug("nexusDictationAutoEnhance").setChecked(NexusDictationConfig.isAutoEnhanceEnabled()));
        items.add(UItem.asCheck(
                dictationRemoveSelfCorrectionsRow,
                LocaleController.getString(R.string.NexusDictationRemoveSelfCorrections),
                LocaleController.getString(R.string.NexusDictationRemoveSelfCorrectionsInfo)
        ).slug("nexusDictationRemoveSelfCorrections").setChecked(NexusDictationConfig.isRemoveSelfCorrectionsEnabled()));
        items.add(UItem.asCheck(
                dictationEnhanceWholeDraftRow,
                LocaleController.getString(R.string.NexusDictationEnhanceWholeDraft),
                LocaleController.getString(R.string.NexusDictationEnhanceWholeDraftInfo)
        ).slug("nexusDictationEnhanceWholeDraft").setChecked(NexusDictationConfig.isEnhanceWholeDraftEnabled()));
        items.add(UItem.asShadow(null));
    }

    @Override
    protected void onItemClick(UItem item, View view, int position, float x, float y) {
        final int id = item.id;

        if (id == sendMaxMediaQualityRow) {
            NekoConfig.toggleSendMaxMediaQuality();
            item.setChecked(NekoConfig.sendMaxMediaQuality);
            listView.adapter.update(true);
        } else if (id == sendMaxMediaQualityWifiOnlyRow) {
            NekoConfig.toggleSendMaxMediaQualityWifiOnly();
            setItemChecked(item, view, NekoConfig.sendMaxMediaQualityWifiOnly);
        } else if (id == preferOriginalQualityRow) {
            NekoConfig.togglePreferOriginalQuality();
            setItemChecked(item, view, NekoConfig.preferOriginalQuality);
        } else if (id == roundVideoQualityRow) {
            boolean enabled = !RoundVideoQualityConfig.isEnabled();
            RoundVideoQualityConfig.setEnabled(enabled);
            setItemChecked(item, view, enabled);
        } else if (id == roundVideoSettingsRow) {
            presentFragment(new RoundVideoSettingsActivity());
        } else if (id == rememberMediaPositionRow) {
            boolean enabled = !MediaPlaybackResumeStore.getInstance().isEnabled();
            MediaPlaybackResumeStore.getInstance().setEnabled(enabled);
            setItemChecked(item, view, enabled);
        } else if (id == downloadQueueRow) {
            handleDownloadQueueClick(item, position);
        } else if (id == disabledInstantCameraRow) {
            NekoConfig.toggleDisableInstantCamera();
            setItemChecked(item, view, NekoConfig.disableInstantCamera);
        } else if (id == askBeforeCallRow) {
            NekoConfig.toggleAskBeforeCall();
            setItemChecked(item, view, NekoConfig.askBeforeCall);
        } else if (id == confirmMediaWithoutPreviewRow) {
            NekoConfig.toggleConfirmMediaWithoutPreview();
            setItemChecked(item, view, NekoConfig.confirmMediaWithoutPreview);
        } else if (id == confirmSendStickerRow) {
            NekoConfig.toggleConfirmSendSticker();
            setItemChecked(item, view, NekoConfig.confirmSendSticker);
        } else if (id == confirmSendGifRow) {
            NekoConfig.toggleConfirmSendGif();
            setItemChecked(item, view, NekoConfig.confirmSendGif);
        } else if (id == confirmAVRow) {
            NekoConfig.toggleConfirmAVMessage();
            setItemChecked(item, view, NekoConfig.confirmAVMessage);
        } else if (id == confirmClearOrDeleteChatRow) {
            NekoConfig.toggleConfirmClearOrDeleteChat();
            setItemChecked(item, view, NekoConfig.confirmClearOrDeleteChat);
        } else if (id == inputSnowflakesRow) {
            boolean enabled = NexusVisualConfig.toggleInputPanelSnowflakes();
            setItemChecked(item, view, enabled);
        } else if (id == bubbleStudioRow) {
            presentFragment(new NexusBubbleEditorActivity());
        } else if (id == avatarFrameStudioRow) {
            presentFragment(new NexusAvatarFrameEditorActivity());
        } else if (id == profileStudioRow) {
            presentFragment(new NexusProfileEditorActivity());
        } else if (id == hideSponsoredRow) {
            NekoConfig.toggleHideSponsored();
            setItemChecked(item, view, NekoConfig.hideSponsored);
            VideoAds.dropCache();
            for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
                if (UserConfig.getInstance(a).isClientActivated()) {
                    MessagesController controller = MessagesController.getInstance(a);
                    controller.clearSponsoredMessagesCache();
                    if (NekoConfig.shouldHideSponsored()) {
                        controller.clearProxyPromoDialog();
                    } else {
                        controller.checkPromoInfo(true);
                    }
                }
            }
        } else if (id == checkUpdateRow) {
            if (getParentActivity() instanceof LaunchActivity launchActivity) {
                launchActivity.checkAppUpdate(true, new Browser.Progress() {
                    @Override
                    public void end() {
                        item.subtext = UpdateHelper.formatDateUpdate(SharedConfig.lastUpdateCheckTime);
                        if (listView != null && listView.adapter != null) {
                            listView.adapter.notifyItemChanged(position);
                        }
                    }
                });
                item.subtext = LocaleController.getString(R.string.CheckingUpdate);
                listView.adapter.notifyItemChanged(position);
            }
        } else if (onPushNotificationItemClick(item, view, position)) {
            return;
        } else {
            onDictationAiItemClick(item, view, position);
        }
    }

    private boolean onPushNotificationItemClick(UItem item, View view, int position) {
        final int id = item.id;
        Context ctx = getParentActivity();
        if (id == pushKeepAliveRow) {
            boolean enabled = !NexusPushConfig.isEffectiveForegroundPushEnabled();
            NexusPushConfig.setKeepAliveForegroundEnabled(enabled);
            setItemChecked(item, view, enabled);
            NotificationsService.resetForegroundRetryBackoff();
            ApplicationLoader.startPushService();
            return true;
        } else if (id == pushAggressiveReconnectRow) {
            boolean enabled = !NexusPushConfig.isAggressiveReconnectEnabled();
            NexusPushConfig.setAggressiveReconnectEnabled(enabled);
            setItemChecked(item, view, enabled);
            if (ctx != null) {
                if (enabled) {
                    NexusPushWatchdog.schedule(ctx);
                } else {
                    NexusPushWatchdog.cancel(ctx);
                }
            }
            return true;
        } else if (id == pushOpenAutoStartRow && ctx != null) {
            NexusRomOptimizationHelper.openAutoStartSettings(ctx);
            return true;
        } else if (id == pushOpenBatteryRow && ctx != null) {
            NexusRomOptimizationHelper.openBatteryOptimizationSettings(ctx);
            return true;
        } else if (id == pushOpenBackgroundRow && ctx != null) {
            NexusRomOptimizationHelper.openBackgroundActivitySettings(ctx);
            return true;
        }
        return false;
    }

    private boolean onDictationAiItemClick(UItem item, View view, int position) {
        final int id = item.id;
        Context ctx = getParentActivity();
        if (id == dictationProviderRow && ctx != null) {
            final NexusDictationConfig.Provider[] providers = new NexusDictationConfig.Provider[]{
                    NexusDictationConfig.Provider.TELEGRAM_AI,
                    NexusDictationConfig.Provider.GEMINI,
                    NexusDictationConfig.Provider.OPENAI_COMPATIBLE
            };
            CharSequence[] titles = new CharSequence[]{
                    formatDictationProvider(providers[0]),
                    formatDictationProvider(providers[1]),
                    formatDictationProvider(providers[2])
            };
            AlertDialog.Builder builder = new AlertDialog.Builder(ctx, resourcesProvider);
            builder.setTitle(LocaleController.getString(R.string.NexusDictationProvider));
            builder.setItems(titles, (dialog, which) -> {
                NexusDictationConfig.setProvider(providers[which]);
                listView.adapter.update(true);
            });
            showDialog(builder.create());
            return true;
        } else if (id == dictationApiKeyRow && ctx != null) {
            final NexusDictationConfig.Provider provider = NexusDictationConfig.getProvider();
            showTextInputDialog(
                    LocaleController.getString(R.string.NexusDictationApiKey),
                    "",
                    true,
                    false,
                    null,
                    value -> {
                        NexusDictationConfig.setApiKey(provider, value.trim());
                        listView.adapter.update(true);
                    }
            );
            return true;
        } else if (id == dictationGetGeminiKeyRow && ctx != null) {
            org.telegram.messenger.browser.Browser.openUrl(ctx, "https://aistudio.google.com/apikey");
            return true;
        } else if (id == dictationModelRow && ctx != null) {
            if (NexusDictationConfig.getProvider() == NexusDictationConfig.Provider.GEMINI) {
                final String[] presets = new String[]{
                        "gemini-2.5-flash",
                        "gemini-2.5-flash-lite",
                        "gemini-2.5-pro",
                        "gemini-3-flash-preview"
                };
                CharSequence[] labels = new CharSequence[]{
                        presets[0],
                        presets[1],
                        presets[2],
                        presets[3],
                        LocaleController.getString(R.string.NexusDictationModelCustom)
                };
                AlertDialog.Builder builder = new AlertDialog.Builder(ctx, resourcesProvider);
                builder.setTitle(LocaleController.getString(R.string.NexusDictationModel));
                builder.setItems(labels, (dialog, which) -> {
                    if (which < presets.length) {
                        NexusDictationConfig.setModel(presets[which]);
                        listView.adapter.update(true);
                    } else {
                        showTextInputDialog(
                                LocaleController.getString(R.string.NexusDictationModel),
                                NexusDictationConfig.getEffectiveModel(),
                                false,
                                false,
                                null,
                                value -> {
                                    NexusDictationConfig.setModel(value.trim());
                                    listView.adapter.update(true);
                                }
                        );
                    }
                });
                showDialog(builder.create());
            } else {
                showTextInputDialog(
                        LocaleController.getString(R.string.NexusDictationModel),
                        NexusDictationConfig.getEffectiveModel(),
                        false,
                        false,
                        null,
                        value -> {
                            NexusDictationConfig.setModel(value.trim());
                            listView.adapter.update(true);
                        }
                );
            }
            return true;
        } else if (id == dictationBaseUrlRow && ctx != null) {
            showTextInputDialog(
                    LocaleController.getString(R.string.NexusDictationBaseUrl),
                    NexusDictationConfig.getEffectiveBaseUrl(),
                    false,
                    false,
                    null,
                    value -> {
                        NexusDictationConfig.setBaseUrl(value.trim());
                        listView.adapter.update(true);
                    }
            );
            return true;
        } else if (id == dictationCleanupLevelRow && ctx != null) {
            final NexusDictationConfig.CleanupLevel[] levels = new NexusDictationConfig.CleanupLevel[]{
                    NexusDictationConfig.CleanupLevel.LIGHT,
                    NexusDictationConfig.CleanupLevel.MODERATE,
                    NexusDictationConfig.CleanupLevel.CONCISE
            };
            CharSequence[] titles = new CharSequence[]{
                    formatCleanupLevel(levels[0]),
                    formatCleanupLevel(levels[1]),
                    formatCleanupLevel(levels[2])
            };
            AlertDialog.Builder builder = new AlertDialog.Builder(ctx, resourcesProvider);
            builder.setTitle(LocaleController.getString(R.string.NexusDictationCleanupLevel));
            builder.setItems(titles, (dialog, which) -> {
                NexusDictationConfig.setCleanupLevel(levels[which]);
                listView.adapter.update(true);
            });
            showDialog(builder.create());
            return true;
        } else if (id == dictationCustomPromptRow && ctx != null) {
            showTextInputDialog(
                    LocaleController.getString(R.string.NexusDictationCustomPrompt),
                    NexusDictationConfig.getCustomSystemPrompt(),
                    false,
                    true,
                    () -> {
                        NexusDictationConfig.resetCustomSystemPrompt();
                        listView.adapter.update(true);
                    },
                    value -> {
                        NexusDictationConfig.setCustomSystemPrompt(value.trim());
                        listView.adapter.update(true);
                    }
            );
            return true;
        } else if (id == dictationAutoEnhanceRow) {
            boolean enabled = !NexusDictationConfig.isAutoEnhanceEnabled();
            NexusDictationConfig.setAutoEnhanceEnabled(enabled);
            setItemChecked(item, view, enabled);
            return true;
        } else if (id == dictationRemoveSelfCorrectionsRow) {
            boolean enabled = !NexusDictationConfig.isRemoveSelfCorrectionsEnabled();
            NexusDictationConfig.setRemoveSelfCorrectionsEnabled(enabled);
            setItemChecked(item, view, enabled);
            return true;
        } else if (id == dictationEnhanceWholeDraftRow) {
            boolean enabled = !NexusDictationConfig.isEnhanceWholeDraftEnabled();
            NexusDictationConfig.setEnhanceWholeDraftEnabled(enabled);
            setItemChecked(item, view, enabled);
            return true;
        }
        return false;
    }

    private void showTextInputDialog(
            String title,
            String initialValue,
            boolean password,
            boolean multiline,
            Runnable onReset,
            org.telegram.messenger.Utilities.Callback<String> onSave
    ) {
        Context ctx = getParentActivity();
        if (ctx == null) return;
        EditTextBoldCursor editText = new EditTextBoldCursor(ctx);
        editText.setTextSize(16);
        editText.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, resourcesProvider));
        editText.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint, resourcesProvider));
        editText.setCursorColor(Theme.getColor(Theme.key_dialogTextBlack, resourcesProvider));
        editText.setCursorSize(AndroidUtilities.dp(20));
        editText.setCursorWidth(1.5f);
        if (password) {
            editText.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            editText.setSingleLine(true);
        } else if (multiline) {
            editText.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            editText.setMinLines(3);
            editText.setMaxLines(6);
        } else {
            editText.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            editText.setSingleLine(true);
        }
        if (!TextUtils.isEmpty(initialValue)) {
            editText.setText(initialValue);
            editText.setSelection(initialValue.length());
        }
        FrameLayout container = new FrameLayout(ctx);
        container.addView(editText, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 24, 8, 24, 8));

        AlertDialog.Builder builder = new AlertDialog.Builder(ctx, resourcesProvider);
        builder.setTitle(title);
        builder.setView(container);
        builder.setPositiveButton(LocaleController.getString(R.string.Save), (dialog, which) -> {
            String value = editText.getText() == null ? "" : editText.getText().toString();
            onSave.run(value);
        });
        if (onReset != null) {
            builder.setNeutralButton(LocaleController.getString(R.string.NexusDictationResetPrompt), (dialog, which) -> onReset.run());
        }
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        showDialog(builder.create());
    }

    private static String formatDictationProvider(NexusDictationConfig.Provider provider) {
        if (provider == NexusDictationConfig.Provider.GEMINI) {
            return LocaleController.getString(R.string.NexusDictationProviderGemini);
        }
        if (provider == NexusDictationConfig.Provider.OPENAI_COMPATIBLE) {
            return LocaleController.getString(R.string.NexusDictationProviderOpenAi);
        }
        return LocaleController.getString(R.string.NexusDictationProviderTelegram);
    }

    private static String formatCleanupLevel(NexusDictationConfig.CleanupLevel level) {
        if (level == NexusDictationConfig.CleanupLevel.LIGHT) {
            return LocaleController.getString(R.string.NexusDictationCleanupLight);
        }
        if (level == NexusDictationConfig.CleanupLevel.CONCISE) {
            return LocaleController.getString(R.string.NexusDictationCleanupConcise);
        }
        return LocaleController.getString(R.string.NexusDictationCleanupModerate);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (listView != null) {
            var roundItem = listView.findItemByItemId(roundVideoQualityRow);
            boolean roundEnabled = RoundVideoQualityConfig.isEnabled();
            if (roundItem != null && roundItem.checked != roundEnabled) {
                roundItem.setChecked(roundEnabled);
                notifyItemChanged(roundVideoQualityRow, PARTIAL);
            }
            var queueItem = listView.findItemByItemId(downloadQueueRow);
            if (queueItem != null) {
                CharSequence subtitle = formatDownloadQueueSubtitle();
                if (!subtitle.equals(queueItem.subtext)) {
                    queueItem.subtext = subtitle;
                    notifyItemChanged(downloadQueueRow);
                }
            }
        }
    }

    private void handleDownloadQueueClick(UItem item, int position) {
        DownloadController controller = getDownloadController();
        DownloadQueuePolicy.QueueSummary summary = controller.getDownloadQueueSummary();
        if (summary.isEmpty()) {
            BulletinFactory.of(this).createSimpleBulletin(
                    R.raw.info,
                    LocaleController.getString(R.string.NexusDownloadQueueEmpty)
            ).show();
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity(), resourcesProvider);
        builder.setTitle(LocaleController.getString(R.string.NexusDownloadQueueTitle));
        builder.setMessage(formatDownloadQueueSubtitle());
        if (summary.hasRunningDownloads()) {
            builder.setPositiveButton(LocaleController.getString(R.string.NexusDownloadQueuePauseAll), (dialog, which) -> {
                controller.pauseAllDownloads();
                item.subtext = formatDownloadQueueSubtitle();
                if (listView != null && listView.adapter != null) {
                    listView.adapter.notifyItemChanged(position);
                }
                BulletinFactory.of(this).createSimpleBulletin(
                        R.raw.info,
                        LocaleController.getString(R.string.NexusDownloadQueuePausedNotice)
                ).show();
            });
        }
        if (summary.pausedCount > 0) {
            builder.setNeutralButton(LocaleController.getString(R.string.NexusDownloadQueueResumeAll), (dialog, which) -> {
                controller.resumeAllDownloads();
                item.subtext = formatDownloadQueueSubtitle();
                if (listView != null && listView.adapter != null) {
                    listView.adapter.notifyItemChanged(position);
                }
                BulletinFactory.of(this).createSimpleBulletin(
                        R.raw.info,
                        LocaleController.getString(R.string.NexusDownloadQueueResumedNotice)
                ).show();
            });
        }
        builder.setNegativeButton(LocaleController.getString(R.string.Close), null);
        showDialog(builder.create());
    }

    private CharSequence formatDownloadQueueSubtitle() {
        DownloadQueuePolicy.QueueSummary summary = getDownloadController().getDownloadQueueSummary();
        if (summary.isEmpty()) {
            return LocaleController.getString(R.string.NexusDownloadQueueEmpty);
        }
        if (summary.activeCount > 0 && summary.queuedCount > 0 && summary.pausedCount > 0) {
            return LocaleController.formatString(R.string.ProDownloadQueueHeaderAll, summary.activeCount, summary.queuedCount, summary.pausedCount);
        }
        if (summary.activeCount > 0 && summary.queuedCount > 0) {
            return LocaleController.formatString(R.string.ProDownloadQueueHeaderActiveQueued, summary.activeCount, summary.queuedCount);
        }
        if (summary.activeCount > 0 && summary.pausedCount > 0) {
            return LocaleController.formatString(R.string.ProDownloadQueueHeaderActivePaused, summary.activeCount, summary.pausedCount);
        }
        if (summary.queuedCount > 0 && summary.pausedCount > 0) {
            return LocaleController.formatString(R.string.ProDownloadQueueHeaderQueuedPaused, summary.queuedCount, summary.pausedCount);
        }
        if (summary.activeCount > 0) {
            return LocaleController.formatString(R.string.ProDownloadQueueHeaderActive, summary.activeCount);
        }
        if (summary.queuedCount > 0) {
            return LocaleController.formatString(R.string.ProDownloadQueueHeaderQueued, summary.queuedCount);
        }
        return LocaleController.formatString(R.string.ProDownloadQueueHeaderPaused, summary.pausedCount);
    }

    private static void setItemChecked(UItem item, View view, boolean checked) {
        item.setChecked(checked);
        if (view instanceof TextCheckCell) {
            ((TextCheckCell) view).setChecked(checked);
        }
    }

    @Override
    protected String getActionBarTitle() {
        return LocaleController.getString(R.string.NexusSettings);
    }

    @Override
    protected String getKey() {
        return "nexus";
    }
}
