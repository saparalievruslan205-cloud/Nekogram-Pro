package org.telegram.ui;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.utils.settings.SharedSettings;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.Cells.HeaderCell;
import org.telegram.ui.Cells.TextCheckCell;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import org.telegram.ui.Cells.TextSettingsCell;
import org.telegram.ui.Components.InstantCameraViewBase;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.utils.recorder.round.RoundVideoSession;

import android.media.MediaCodecInfo;
import android.os.Build;

import tw.nekomimi.nekogram.mediaquality.MediaQualityPolicy;
import tw.nekomimi.nekogram.roundvideo.RoundVideoEncoderTuning;
import tw.nekomimi.nekogram.roundvideo.RoundVideoQualityConfig;

/** Configures the Camera2 round-video implementation. */
public class RoundVideoSettingsActivity extends BaseFragment {
    private static final int TYPE_HEADER = 0;
    private static final int TYPE_CHECK = 1;
    private static final int TYPE_VALUE = 2;
    private static final int TYPE_INFO = 3;

    private static final int ROW_GENERAL_HEADER = 0;
    private static final int ROW_ENABLED = 1;
    private static final int ROW_OUTPUT_RESOLUTION = 2;
    private static final int ROW_CAMERA_RESOLUTION = 3;
    private static final int ROW_FRAME_RATE = 4;
    private static final int ROW_BITRATE = 5;
    private static final int ROW_GENERAL_INFO = 6;
    private static final int ROW_QUALITY_HEADER = 7;
    private static final int ROW_SHADER_ENHANCEMENT = 8;
    private static final int ROW_LOW_LIGHT_ADAPTIVE_FPS = 9;
    private static final int ROW_QUALITY_INFO = 10;
    private static final int ROW_COMPOSITION_HEADER = 11;
    private static final int ROW_COMPOSITION = 12;
    private static final int ROW_COMPOSITION_INFO = 13;
    private static final int ROW_COUNT = BuildConfig.DEBUG_PRIVATE_VERSION ? 14 : 11;

    private static final RoundVideoSession.OutputResolution[] OUTPUT_RESOLUTIONS = {
            RoundVideoSession.OutputResolution.P640,
            RoundVideoSession.OutputResolution.P512,
            RoundVideoSession.OutputResolution.P480,
            RoundVideoSession.OutputResolution.P360
    };

    private static final int[] BITRATES = {
            RoundVideoEncoderTuning.BITRATE_AUTO,
            1_500_000,
            2_000_000,
            2_500_000,
            3_000_000,
            4_000_000
    };

    private RecyclerListView listView;
    private ListAdapter adapter;

    @Override
    protected boolean useSimpleActionBar() {
        return true;
    }

    @Override
    public View createView(Context context) {
        setHasOwnBackground(true);
        simpleActionBar.setBackButtonImage(R.drawable.ic_ab_back);
        simpleActionBar.setTitle(LocaleController.getString(R.string.RoundVideoSettings));
        simpleActionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        FrameLayout frameLayout = new FrameLayout(context);
        fragmentView = frameLayout;

        listView = new RecyclerListView(context);
        listView.setSections();
        listView.setSectionsDrawBackground(true);
        listView.setLayoutManager(new LinearLayoutManager(context));
        listView.setVerticalScrollBarEnabled(false);
        listView.setAdapter(adapter = new ListAdapter(context));
        listView.setOnItemClickListener((view, position) -> onRowClicked(position));
        frameLayout.addView(listView, LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT,
                LayoutHelper.MATCH_PARENT
        ));
        return fragmentView;
    }

    @Override
    public boolean isSupportEdgeToEdge() {
        return true;
    }

    @Nullable
    @Override
    protected RecyclerListView getListViewForSimpleGlass() {
        return listView;
    }

    private void onRowClicked(int position) {
        if (position == ROW_ENABLED) {
            SharedSettings.roundVideoCamera2Enabled.set(!InstantCameraViewBase.isCamera2Enabled(currentAccount));
            adapter.notifyDataSetChanged();
            return;
        }
        if (position == ROW_SHADER_ENHANCEMENT) {
            if (!RoundVideoQualityConfig.isEnabled()) {
                return;
            }
            RoundVideoQualityConfig.setShaderEnhancementEnabled(!RoundVideoQualityConfig.isShaderEnhancementEnabled());
            adapter.notifyDataSetChanged();
            return;
        }
        if (position == ROW_LOW_LIGHT_ADAPTIVE_FPS) {
            if (!RoundVideoQualityConfig.isEnabled()) {
                return;
            }
            RoundVideoQualityConfig.setLowLightAdaptiveFpsEnabled(!RoundVideoQualityConfig.isLowLightAdaptiveFpsEnabled());
            adapter.notifyDataSetChanged();
            return;
        }
        if (!InstantCameraViewBase.isCamera2Enabled(currentAccount)) {
            return;
        }
        if (position == ROW_OUTPUT_RESOLUTION) {
            CharSequence[] labels = new CharSequence[OUTPUT_RESOLUTIONS.length];
            for (int i = 0; i < OUTPUT_RESOLUTIONS.length; i++) {
                int size = OUTPUT_RESOLUTIONS[i].getSize();
                labels[i] = size > 480 ? (size + "p (Pro)") : (size + "p");
            }
            showChoice(
                    R.string.RoundVideoOutputResolution,
                    labels,
                    index -> SharedSettings.roundVideoOutputResolution.set(OUTPUT_RESOLUTIONS[index])
            );
        } else if (position == ROW_CAMERA_RESOLUTION) {
            showChoice(
                    R.string.RoundVideoCameraResolution,
                    new CharSequence[]{
                            LocaleController.getString(R.string.RoundVideoCameraResolutionHigh),
                            LocaleController.getString(R.string.RoundVideoCameraResolutionMedium),
                            LocaleController.getString(R.string.RoundVideoCameraResolutionLow)
                    },
                    index -> SharedSettings.roundVideoCameraResolution.set(
                            RoundVideoSession.CameraResolution.values()[index]
                    )
            );
        } else if (position == ROW_FRAME_RATE) {
            showChoice(
                    R.string.RoundVideoFrameRate,
                    new CharSequence[]{"30 FPS", "60 FPS"},
                    index -> SharedSettings.roundVideoFrameRate.set(index == 0
                            ? RoundVideoSession.FrameRate.FPS_30
                            : RoundVideoSession.FrameRate.FPS_60)
            );
        } else if (position == ROW_BITRATE) {
            CharSequence[] labels = new CharSequence[BITRATES.length];
            for (int i = 0; i < BITRATES.length; i++) {
                labels[i] = formatBitrateOption(BITRATES[i]);
            }
            showChoice(
                    R.string.RoundVideoBitrate,
                    labels,
                    index -> SharedSettings.roundVideoVideoBitrate.set(BITRATES[index])
            );
        } else if (position == ROW_COMPOSITION) {
            SharedSettings.roundVideoComposition.set(!SharedSettings.roundVideoComposition.get());
            adapter.notifyItemChanged(position);
        }
    }

    private void showChoice(int titleResId, CharSequence[] choices, ChoiceHandler handler) {
        AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity());
        builder.setTitle(LocaleController.getString(titleResId));
        builder.setItems(choices, (dialog, index) -> {
            handler.onChoice(index);
            adapter.notifyDataSetChanged();
        });
        showDialog(builder.create());
    }

    private static String formatBitrateOption(int storedBitrate) {
        int normalized = RoundVideoEncoderTuning.normalizeV2ConfiguredBitrate(storedBitrate);
        if (normalized == RoundVideoEncoderTuning.BITRATE_AUTO) {
            return LocaleController.getString(R.string.ProRoundVideoBitrateAuto);
        }
        return formatBitrate(normalized);
    }

    private static String formatBitrate(int bitrate) {
        String number;
        if (bitrate % 1_000_000 == 0) {
            number = String.valueOf(bitrate / 1_000_000);
        } else if (bitrate % 100_000 == 0) {
            number = String.format(java.util.Locale.US, "%.1f", bitrate / 1_000_000f);
        } else {
            number = String.format(java.util.Locale.US, "%.2f", bitrate / 1_000_000f);
        }
        return LocaleController.formatString(R.string.ProRoundVideoMbpsFormat, number);
    }

    private static String buildEffectiveSummary() {
        int outputSize = SharedSettings.roundVideoOutputResolution.get().getSize();
        int fps = SharedSettings.roundVideoFrameRate.get().getValue();
        boolean maxQualitySending = MediaQualityPolicy.isMaxQualitySendingActive();
        if (maxQualitySending) {
            boolean supports640 = RoundVideoEncoderTuning.isSquareSizeAndRateSupported(640, fps);
            boolean supports512 = !supports640 && RoundVideoEncoderTuning.isSquareSizeAndRateSupported(512, fps);
            outputSize = MediaQualityPolicy.selectRoundVideoSize(true, outputSize, supports640, supports512);
        }
        int effectiveBitrate = RoundVideoEncoderTuning.resolveV2Bitrate(
                SharedSettings.roundVideoVideoBitrate.get(),
                outputSize,
                fps
        );
        effectiveBitrate = MediaQualityPolicy.resolveRoundVideoBitrate(
                maxQualitySending,
                effectiveBitrate,
                fps
        );
        String profileLabel;
        if (!RoundVideoQualityConfig.isEnabled() && !maxQualitySending) {
            profileLabel = "Baseline";
        } else {
            int requiredLevel = RoundVideoEncoderTuning.requiredAvcLevel(outputSize, fps);
            int preferredProfile = (RoundVideoQualityConfig.isHighProfileAvoidedPreQ()
                    && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
                    ? MediaCodecInfo.CodecProfileLevel.AVCProfileMain
                    : MediaCodecInfo.CodecProfileLevel.AVCProfileHigh;
            profileLabel = RoundVideoEncoderTuning.formatProfileLevel(preferredProfile, requiredLevel);
        }
        return LocaleController.formatString(
                R.string.ProRoundVideoEffectiveInfo,
                outputSize,
                fps,
                formatBitrate(effectiveBitrate),
                profileLabel
        );
    }

    private interface ChoiceHandler {
        void onChoice(int index);
    }

    private static String cameraResolutionLabel(RoundVideoSession.CameraResolution resolution) {
        if (resolution == RoundVideoSession.CameraResolution.HIGH) {
            return LocaleController.getString(R.string.RoundVideoCameraResolutionHigh);
        } else if (resolution == RoundVideoSession.CameraResolution.MEDIUM) {
            return LocaleController.getString(R.string.RoundVideoCameraResolutionMedium);
        }
        return LocaleController.getString(R.string.RoundVideoCameraResolutionLow);
    }

    private class ListAdapter extends RecyclerListView.SelectionAdapter {
        private final Context context;

        private ListAdapter(Context context) {
            this.context = context;
        }

        @Override
        public int getItemCount() {
            return ROW_COUNT;
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            int position = holder.getAdapterPosition();
            if (position == ROW_ENABLED) {
                return true;
            }
            if (position == ROW_SHADER_ENHANCEMENT || position == ROW_LOW_LIGHT_ADAPTIVE_FPS) {
                return RoundVideoQualityConfig.isEnabled();
            }
            if (!InstantCameraViewBase.isCamera2Enabled(currentAccount)) {
                return false;
            }
            return position == ROW_OUTPUT_RESOLUTION
                    || position == ROW_CAMERA_RESOLUTION
                    || position == ROW_FRAME_RATE
                    || position == ROW_BITRATE
                    || position == ROW_COMPOSITION;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view;
            if (viewType == TYPE_HEADER) {
                view = new HeaderCell(context);
            } else if (viewType == TYPE_CHECK) {
                view = new TextCheckCell(context);
            } else if (viewType == TYPE_VALUE) {
                TextSettingsCell cell = new TextSettingsCell(context);
                cell.setCanDisable(true);
                view = cell;
            } else {
                view = new TextInfoPrivacyCell(context);
            }
            view.setLayoutParams(new RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT
            ));
            return new RecyclerListView.Holder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            boolean enabled = InstantCameraViewBase.isCamera2Enabled(currentAccount);
            boolean qualityEnabled = RoundVideoQualityConfig.isEnabled();
            if (holder.getItemViewType() == TYPE_HEADER) {
                HeaderCell cell = (HeaderCell) holder.itemView;
                if (position == ROW_GENERAL_HEADER) {
                    cell.setText(LocaleController.getString(R.string.RoundVideoGeneral));
                } else if (position == ROW_QUALITY_HEADER) {
                    cell.setText(LocaleController.getString(R.string.ProRoundVideoQualityHeader));
                } else {
                    cell.setText(LocaleController.getString(R.string.RoundVideoComposition));
                }
            } else if (holder.getItemViewType() == TYPE_CHECK) {
                TextCheckCell cell = (TextCheckCell) holder.itemView;
                if (position == ROW_ENABLED) {
                    cell.setEnabled(true);
                    cell.setTextAndCheck(
                            LocaleController.getString(R.string.RoundVideoUseNewRecorder),
                            enabled,
                            false
                    );
                } else if (position == ROW_SHADER_ENHANCEMENT) {
                    cell.setEnabled(qualityEnabled);
                    cell.setTextAndCheck(
                            LocaleController.getString(R.string.ProRoundVideoShaderEnhancement),
                            RoundVideoQualityConfig.isShaderEnhancementEnabled(),
                            true
                    );
                } else if (position == ROW_LOW_LIGHT_ADAPTIVE_FPS) {
                    cell.setEnabled(qualityEnabled);
                    cell.setTextAndCheck(
                            LocaleController.getString(R.string.ProRoundVideoLowLightAdaptiveFps),
                            RoundVideoQualityConfig.isLowLightAdaptiveFpsEnabled(),
                            false
                    );
                } else {
                    cell.setEnabled(enabled);
                    cell.setTextAndCheck(
                            LocaleController.getString(R.string.RoundVideoCompositionEnabled),
                            SharedSettings.roundVideoComposition.get(),
                            false
                    );
                }
            } else if (holder.getItemViewType() == TYPE_VALUE) {
                TextSettingsCell cell = (TextSettingsCell) holder.itemView;
                cell.setEnabled(enabled);
                if (position == ROW_OUTPUT_RESOLUTION) {
                    cell.setTextAndValue(
                            LocaleController.getString(R.string.RoundVideoOutputResolution),
                            SharedSettings.roundVideoOutputResolution.get().getSize() + "p",
                            true
                    );
                } else if (position == ROW_CAMERA_RESOLUTION) {
                    cell.setTextAndValue(
                            LocaleController.getString(R.string.RoundVideoCameraResolution),
                            cameraResolutionLabel(SharedSettings.roundVideoCameraResolution.get()),
                            true
                    );
                } else if (position == ROW_FRAME_RATE) {
                    cell.setTextAndValue(
                            LocaleController.getString(R.string.RoundVideoFrameRate),
                            SharedSettings.roundVideoFrameRate.get().getValue() + " FPS",
                            true
                    );
                } else {
                    cell.setTextAndValue(
                            LocaleController.getString(R.string.RoundVideoBitrate),
                            formatBitrateOption(SharedSettings.roundVideoVideoBitrate.get()),
                            false
                    );
                }
            } else {
                TextInfoPrivacyCell cell = (TextInfoPrivacyCell) holder.itemView;
                if (position == ROW_GENERAL_INFO) {
                    cell.setText(LocaleController.getString(R.string.RoundVideoGeneralInfo));
                } else if (position == ROW_QUALITY_INFO) {
                    cell.setText(buildEffectiveSummary());
                } else {
                    cell.setText(LocaleController.getString(R.string.RoundVideoCompositionInfo));
                }
            }
        }

        @Override
        public int getItemViewType(int position) {
            if (position == ROW_GENERAL_HEADER
                    || position == ROW_QUALITY_HEADER
                    || position == ROW_COMPOSITION_HEADER) {
                return TYPE_HEADER;
            }
            if (position == ROW_ENABLED
                    || position == ROW_SHADER_ENHANCEMENT
                    || position == ROW_LOW_LIGHT_ADAPTIVE_FPS
                    || position == ROW_COMPOSITION) {
                return TYPE_CHECK;
            }
            if (position == ROW_GENERAL_INFO
                    || position == ROW_QUALITY_INFO
                    || position == ROW_COMPOSITION_INFO) {
                return TYPE_INFO;
            }
            return TYPE_VALUE;
        }
    }
}
