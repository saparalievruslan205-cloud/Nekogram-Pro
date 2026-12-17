package tw.nekomimi.nekogram.nexus.avatarframe;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageReceiver;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.TextCheckCell;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;

/**
 * Visual editor for Nexus Avatar Frame Studio.
 * Entry point: {@code new NexusAvatarFrameEditorActivity()}.
 */
public class NexusAvatarFrameEditorActivity extends BaseFragment {

    private static final int REQ_PICK_FRAME_IMAGE = 9401;
    private static final int REQ_EXPORT_FRAME = 9402;
    private static final int REQ_IMPORT_FRAME = 9403;

    private static final int[] PALETTE_COLORS = new int[]{
            0xFF00E5FF, 0xFF7C4DFF, 0xFFFF4081, 0xFFFF80AB, 0xFFFFA726,
            0xFFFFD54F, 0xFF00E676, 0xFF40C4FF, 0xFFFFFFFF, 0xFF263238
    };

    private NexusAvatarFrameStyle editingStyle;
    private boolean frameEnabled;

    private AvatarFramePreviewView largePreviewView;
    private AvatarFramePreviewView smallPreviewView;
    private TextCheckCell enableCheckCell;
    private LinearLayout presetCarouselContainer;
    private LinearLayout savedPresetsContainer;
    private View savedPresetsEmptyHint;
    private LinearLayout primaryColorRow;
    private LinearLayout secondaryColorRow;

    private SliderRow strokeSlider;
    private SliderRow glowSlider;
    private SliderRow angleSlider;
    private SliderRow alphaSlider;

    private View removeImageButton;
    private LinearLayout imageControlsContainer;
    private SliderRow imageScaleSlider;
    private SliderRow imageRotationSlider;
    private SliderRow imageAlphaSlider;

    private View clearDoodleButton;

    private boolean updatingControls;
    private int doodleLoadGeneration;

    @Override
    public void onFragmentDestroy() {
        doodleLoadGeneration++;
        super.onFragmentDestroy();
    }

    @Override
    public View createView(Context context) {
        editingStyle = NexusAvatarFrameConfig.getActiveStyle();
        frameEnabled = NexusAvatarFrameConfig.isEnabled();

        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle(LocaleController.getString(R.string.NexusAvatarFrameTitle));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));

        // Pinned live preview stage (large profile preview + 42dp chat list preview)
        root.addView(buildPreviewStage(context), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // Scrollable controls
        ScrollView scrollView = new ScrollView(context);
        scrollView.setFillViewport(true);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(24));

        // 1. Enable toggle card
        LinearLayout enableCard = createCard(context);
        enableCheckCell = new TextCheckCell(context);
        enableCheckCell.setBackground(Theme.getSelectorDrawable(false));
        enableCheckCell.setTextAndValueAndCheck(
                LocaleController.getString(R.string.NexusAvatarFrameEnable),
                LocaleController.getString(R.string.NexusAvatarFrameEnableDesc),
                frameEnabled,
                true,
                false
        );
        enableCheckCell.setOnClickListener(v -> {
            frameEnabled = !frameEnabled;
            enableCheckCell.setChecked(frameEnabled);
            if (frameEnabled && NexusAvatarFrameStyle.PRESET_NONE.equals(editingStyle.presetId)
                    && !editingStyle.hasCustomImage() && !editingStyle.hasCustomDoodle()) {
                editingStyle = NexusAvatarFrameStyle.forPreset(NexusAvatarFrameStyle.PRESET_NEON_RING);
                syncControlsFromStyle();
            }
            persistAndBroadcast();
        });
        enableCard.addView(enableCheckCell, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        content.addView(enableCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));

        // 2. Artistic presets carousel card
        LinearLayout presetsCard = createCard(context);
        presetsCard.setPadding(0, AndroidUtilities.dp(10), 0, AndroidUtilities.dp(12));
        presetsCard.addView(createSectionHeader(context, LocaleController.getString(R.string.NexusAvatarFrameSectionPresets)),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 14, 0, 14, 8));
        HorizontalScrollView presetScroll = new HorizontalScrollView(context);
        presetScroll.setHorizontalScrollBarEnabled(false);
        presetCarouselContainer = new LinearLayout(context);
        presetCarouselContainer.setOrientation(LinearLayout.HORIZONTAL);
        presetCarouselContainer.setPadding(AndroidUtilities.dp(10), 0, AndroidUtilities.dp(10), 0);
        presetScroll.addView(presetCarouselContainer);
        presetsCard.addView(presetScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        content.addView(presetsCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));

        // 3. Saved presets card
        LinearLayout savedCard = createCard(context);
        savedCard.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(12));
        LinearLayout savedHeaderRow = new LinearLayout(context);
        savedHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        savedHeaderRow.setGravity(Gravity.CENTER_VERTICAL);
        savedHeaderRow.addView(createSectionHeader(context, LocaleController.getString(R.string.NexusAvatarFrameSectionSaved)),
                LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        TextView savePresetBtn = createPillButton(context, LocaleController.getString(R.string.NexusAvatarFrameSavePreset), true);
        savePresetBtn.setOnClickListener(v -> showSavePresetDialog());
        savedHeaderRow.addView(savePresetBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        savedCard.addView(savedHeaderRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        HorizontalScrollView savedScroll = new HorizontalScrollView(context);
        savedScroll.setHorizontalScrollBarEnabled(false);
        savedPresetsContainer = new LinearLayout(context);
        savedPresetsContainer.setOrientation(LinearLayout.HORIZONTAL);
        savedScroll.addView(savedPresetsContainer);
        savedCard.addView(savedScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        TextView emptyHint = new TextView(context);
        emptyHint.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        emptyHint.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        emptyHint.setText(LocaleController.getString(R.string.NexusAvatarFrameSubtitle));
        savedPresetsEmptyHint = emptyHint;
        savedCard.addView(emptyHint, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
        content.addView(savedCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));

        // 4. Colors & Ring tuning card
        LinearLayout colorsCard = createCard(context);
        colorsCard.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(12));
        colorsCard.addView(createSectionHeader(context, LocaleController.getString(R.string.NexusAvatarFrameSectionColors)),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        colorsCard.addView(createLabel(context, LocaleController.getString(R.string.NexusAvatarFramePrimaryColor)),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 6));
        primaryColorRow = new LinearLayout(context);
        primaryColorRow.setOrientation(LinearLayout.HORIZONTAL);
        HorizontalScrollView primaryScroll = new HorizontalScrollView(context);
        primaryScroll.setHorizontalScrollBarEnabled(false);
        primaryScroll.addView(primaryColorRow);
        colorsCard.addView(primaryScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));

        colorsCard.addView(createLabel(context, LocaleController.getString(R.string.NexusAvatarFrameSecondaryColor)),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 6));
        secondaryColorRow = new LinearLayout(context);
        secondaryColorRow.setOrientation(LinearLayout.HORIZONTAL);
        HorizontalScrollView secondaryScroll = new HorizontalScrollView(context);
        secondaryScroll.setHorizontalScrollBarEnabled(false);
        secondaryScroll.addView(secondaryColorRow);
        colorsCard.addView(secondaryScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));

        strokeSlider = new SliderRow(context, LocaleController.getString(R.string.NexusAvatarFrameStrokeWidth),
                0, 40, progress -> {
            float dp = NexusAvatarFrameStyle.MIN_STROKE_DP + progress * 0.1f;
            if (!updatingControls) {
                editingStyle = editingStyle.toBuilder().setStrokeWidthDp(dp).build();
                refreshPreviews();
            }
            return String.format(Locale.US, "%.1fdp", dp);
        }, this::persistAndBroadcast);
        colorsCard.addView(strokeSlider, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        glowSlider = new SliderRow(context, LocaleController.getString(R.string.NexusAvatarFrameGlowIntensity),
                0, 100, progress -> {
            float val = progress / 100f;
            if (!updatingControls) {
                editingStyle = editingStyle.toBuilder().setGlowIntensity(val).build();
                refreshPreviews();
            }
            return progress + "%";
        }, this::persistAndBroadcast);
        colorsCard.addView(glowSlider, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        angleSlider = new SliderRow(context, LocaleController.getString(R.string.NexusAvatarFrameGradientAngle),
                0, 360, progress -> {
            if (!updatingControls) {
                editingStyle = editingStyle.toBuilder().setGradientAngle(progress).build();
                refreshPreviews();
            }
            return progress + "°";
        }, this::persistAndBroadcast);
        colorsCard.addView(angleSlider, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        alphaSlider = new SliderRow(context, LocaleController.getString(R.string.NexusAvatarFrameOpacity),
                10, 100, progress -> {
            float val = progress / 100f;
            if (!updatingControls) {
                editingStyle = editingStyle.toBuilder().setAlpha(val).build();
                refreshPreviews();
            }
            return progress + "%";
        }, this::persistAndBroadcast);
        colorsCard.addView(alphaSlider, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        content.addView(colorsCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));

        // 5. Custom PNG / WebP overlay card
        LinearLayout imageCard = createCard(context);
        imageCard.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(12));
        imageCard.addView(createSectionHeader(context, LocaleController.getString(R.string.NexusAvatarFrameSectionImage)),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        LinearLayout imageBtnRow = new LinearLayout(context);
        imageBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView pickImgBtn = createPillButton(context, LocaleController.getString(R.string.NexusAvatarFrameUploadImage), true);
        pickImgBtn.setOnClickListener(v -> launchPickFrameImage());
        imageBtnRow.addView(pickImgBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));

        TextView rmImgBtn = createPillButton(context, LocaleController.getString(R.string.NexusAvatarFrameRemoveImage), false);
        rmImgBtn.setOnClickListener(v -> {
            editingStyle = editingStyle.toBuilder().setCustomFrameImagePath(null).build();
            syncControlsFromStyle();
            persistAndBroadcast();
        });
        removeImageButton = rmImgBtn;
        imageBtnRow.addView(rmImgBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        imageCard.addView(imageBtnRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 6));

        imageControlsContainer = new LinearLayout(context);
        imageControlsContainer.setOrientation(LinearLayout.VERTICAL);

        imageScaleSlider = new SliderRow(context, LocaleController.getString(R.string.NexusAvatarFrameImageScale),
                0, 50, progress -> {
            float scale = NexusAvatarFrameStyle.MIN_IMAGE_SCALE + progress * 0.01f;
            if (!updatingControls) {
                editingStyle = editingStyle.toBuilder().setImageScale(scale).build();
                refreshPreviews();
            }
            return String.format(Locale.US, "%.2fx", scale);
        }, this::persistAndBroadcast);
        imageControlsContainer.addView(imageScaleSlider, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        imageRotationSlider = new SliderRow(context, LocaleController.getString(R.string.NexusAvatarFrameImageRotation),
                0, 360, progress -> {
            float deg = progress - 180f;
            if (!updatingControls) {
                editingStyle = editingStyle.toBuilder().setImageRotation(deg).build();
                refreshPreviews();
            }
            return Math.round(deg) + "°";
        }, this::persistAndBroadcast);
        imageControlsContainer.addView(imageRotationSlider, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        imageAlphaSlider = new SliderRow(context, LocaleController.getString(R.string.NexusAvatarFrameImageAlpha),
                0, 100, progress -> {
            float val = progress / 100f;
            if (!updatingControls) {
                editingStyle = editingStyle.toBuilder().setImageAlpha(val).build();
                refreshPreviews();
            }
            return progress + "%";
        }, this::persistAndBroadcast);
        imageControlsContainer.addView(imageAlphaSlider, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        imageCard.addView(imageControlsContainer, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        content.addView(imageCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));

        // 6. Finger doodle card
        LinearLayout doodleCard = createCard(context);
        doodleCard.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(12));
        doodleCard.addView(createSectionHeader(context, LocaleController.getString(R.string.NexusAvatarFrameSectionDoodle)),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        LinearLayout doodleBtnRow = new LinearLayout(context);
        doodleBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView drawBtn = createPillButton(context, LocaleController.getString(R.string.NexusAvatarFrameDrawDoodle), true);
        drawBtn.setOnClickListener(v -> showDoodleStudioDialog());
        doodleBtnRow.addView(drawBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));

        TextView clearBtn = createPillButton(context, LocaleController.getString(R.string.NexusAvatarFrameClearDoodle), false);
        clearBtn.setOnClickListener(v -> {
            doodleLoadGeneration++;
            editingStyle = editingStyle.toBuilder().setCustomDoodlePath(null).build();
            syncControlsFromStyle();
            persistAndBroadcast();
        });
        clearDoodleButton = clearBtn;
        doodleBtnRow.addView(clearBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        doodleCard.addView(doodleBtnRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        content.addView(doodleCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));

        // 7. Import / Export card
        LinearLayout shareCard = createCard(context);
        shareCard.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(12));
        shareCard.addView(createSectionHeader(context, LocaleController.getString(R.string.NexusAvatarFrameSectionShare)),
                LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));
        LinearLayout shareBtnRow = new LinearLayout(context);
        shareBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView exportBtn = createPillButton(context, LocaleController.getString(R.string.NexusAvatarFrameExport), true);
        exportBtn.setOnClickListener(v -> launchExportFrame());
        shareBtnRow.addView(exportBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));

        TextView importBtn = createPillButton(context, LocaleController.getString(R.string.NexusAvatarFrameImport), false);
        importBtn.setOnClickListener(v -> launchImportFrame());
        shareBtnRow.addView(importBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        shareCard.addView(shareBtnRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        content.addView(shareCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        scrollView.addView(content);
        root.addView(scrollView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 0, 1f));

        rebuildPresetCarousel(context);
        rebuildSavedPresets(context);
        syncControlsFromStyle();

        fragmentView = root;
        return fragmentView;
    }

    private View buildPreviewStage(Context context) {
        LinearLayout stage = new LinearLayout(context);
        stage.setOrientation(LinearLayout.HORIZONTAL);
        stage.setGravity(Gravity.CENTER);
        stage.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(14), AndroidUtilities.dp(16), AndroidUtilities.dp(14));
        stage.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));

        TLRPC.User self = UserConfig.getInstance(currentAccount).getCurrentUser();

        // Large profile preview (96dp avatar inside 134dp stage)
        LinearLayout largeCol = new LinearLayout(context);
        largeCol.setOrientation(LinearLayout.VERTICAL);
        largeCol.setGravity(Gravity.CENTER_HORIZONTAL);
        largePreviewView = new AvatarFramePreviewView(context, 96, self);
        largeCol.addView(largePreviewView, LayoutHelper.createLinear(134, 134));
        TextView largeLabel = new TextView(context);
        largeLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        largeLabel.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        largeLabel.setText(LocaleController.getString(R.string.NexusAvatarFramePreviewLarge));
        largeCol.addView(largeLabel, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
        stage.addView(largeCol, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 26, 0));

        // Small 42dp chat list preview
        LinearLayout smallCol = new LinearLayout(context);
        smallCol.setOrientation(LinearLayout.VERTICAL);
        smallCol.setGravity(Gravity.CENTER_HORIZONTAL);
        smallPreviewView = new AvatarFramePreviewView(context, 42, self);
        smallCol.addView(smallPreviewView, LayoutHelper.createLinear(66, 66));
        TextView smallLabel = new TextView(context);
        smallLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        smallLabel.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        smallLabel.setText(LocaleController.getString(R.string.NexusAvatarFramePreviewSmall));
        smallCol.addView(smallLabel, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 0));
        stage.addView(smallCol, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        return stage;
    }

    private void rebuildPresetCarousel(Context context) {
        presetCarouselContainer.removeAllViews();
        for (int i = 0; i < NexusAvatarFrameStyle.ALL_PRESETS.size(); i++) {
            final String presetId = NexusAvatarFrameStyle.ALL_PRESETS.get(i);
            final boolean selected = presetId.equals(editingStyle.presetId);

            LinearLayout item = new LinearLayout(context);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setPadding(AndroidUtilities.dp(6), AndroidUtilities.dp(8), AndroidUtilities.dp(6), AndroidUtilities.dp(8));

            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(AndroidUtilities.dp(12));
            bg.setColor(selected
                    ? Theme.multAlpha(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4), 0.14f)
                    : Theme.getColor(Theme.key_windowBackgroundGray));
            if (selected) {
                bg.setStroke(AndroidUtilities.dp(1.5f), Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4));
            }
            item.setBackground(bg);

            PresetThumbnailView thumb = new PresetThumbnailView(context, NexusAvatarFrameStyle.forPreset(presetId));
            item.addView(thumb, LayoutHelper.createLinear(54, 54));

            TextView title = new TextView(context);
            title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
            title.setMaxLines(1);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setGravity(Gravity.CENTER);
            title.setTextColor(selected
                    ? Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4)
                    : Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            title.setText(getPresetDisplayName(presetId));
            item.addView(title, LayoutHelper.createLinear(64, LayoutHelper.WRAP_CONTENT, 0, 4, 0, 0));

            item.setOnClickListener(v -> {
                NexusAvatarFrameStyle presetDefaults = NexusAvatarFrameStyle.forPreset(presetId);
                editingStyle = presetDefaults.toBuilder()
                        .setCustomFrameImagePath(editingStyle.customFrameImagePath)
                        .setImageScale(editingStyle.imageScale)
                        .setImageRotation(editingStyle.imageRotation)
                        .setImageAlpha(editingStyle.imageAlpha)
                        .setCustomDoodlePath(editingStyle.customDoodlePath)
                        .build();
                if (!NexusAvatarFrameStyle.PRESET_NONE.equals(presetId) && !frameEnabled) {
                    frameEnabled = true;
                    enableCheckCell.setChecked(true);
                }
                syncControlsFromStyle();
                persistAndBroadcast();
            });

            presetCarouselContainer.addView(item, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 4, 0, 4, 0));
        }
    }

    private void rebuildSavedPresets(Context context) {
        savedPresetsContainer.removeAllViews();
        List<NexusAvatarFrameStyle> saved = NexusAvatarFrameConfig.getSavedPresets();
        savedPresetsEmptyHint.setVisibility(saved.isEmpty() ? View.VISIBLE : View.GONE);
        for (int i = 0; i < saved.size(); i++) {
            final NexusAvatarFrameStyle itemStyle = saved.get(i);
            LinearLayout chip = new LinearLayout(context);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(6), AndroidUtilities.dp(12), AndroidUtilities.dp(6));

            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(AndroidUtilities.dp(18));
            bg.setColor(Theme.getColor(Theme.key_windowBackgroundGray));
            chip.setBackground(bg);

            PresetThumbnailView thumb = new PresetThumbnailView(context, itemStyle);
            chip.addView(thumb, LayoutHelper.createLinear(30, 30, 0, 0, 6, 0));

            TextView name = new TextView(context);
            name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            name.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            name.setText(itemStyle.name.isEmpty() ? getPresetDisplayName(itemStyle.presetId) : itemStyle.name);
            chip.addView(name);

            chip.setOnClickListener(v -> {
                editingStyle = itemStyle;
                if (!frameEnabled) {
                    frameEnabled = true;
                    enableCheckCell.setChecked(true);
                }
                syncControlsFromStyle();
                persistAndBroadcast();
            });
            chip.setOnLongClickListener(v -> {
                showDeletePresetDialog(itemStyle);
                return true;
            });

            savedPresetsContainer.addView(chip, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));
        }
    }

    private void rebuildColorSwatches(Context context, LinearLayout row, int selectedColor, boolean isPrimary) {
        row.removeAllViews();
        for (int color : PALETTE_COLORS) {
            row.addView(createColorDot(context, color, color == selectedColor, () -> {
                editingStyle = isPrimary
                        ? editingStyle.toBuilder().setPrimaryColor(color).build()
                        : editingStyle.toBuilder().setSecondaryColor(color).build();
                syncControlsFromStyle();
                persistAndBroadcast();
            }), LayoutHelper.createLinear(32, 32, 0, 0, 8, 0));
        }
        TextView hexBtn = createPillButton(context, "#", false);
        hexBtn.setOnClickListener(v -> showHexColorDialog(isPrimary));
        row.addView(hexBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 32));
    }

    private View createColorDot(Context context, int color, boolean selected, Runnable onClick) {
        View dot = new View(context);
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(color);
        if (selected) {
            gd.setStroke(AndroidUtilities.dp(2.5f), Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4));
        } else {
            gd.setStroke(AndroidUtilities.dp(1), 0x33000000);
        }
        dot.setBackground(gd);
        dot.setOnClickListener(v -> onClick.run());
        return dot;
    }

    private void syncControlsFromStyle() {
        Context context = getParentActivity();
        updatingControls = true;
        try {
            if (context != null) {
                rebuildPresetCarousel(context);
                rebuildColorSwatches(context, primaryColorRow, editingStyle.primaryColor, true);
                rebuildColorSwatches(context, secondaryColorRow, editingStyle.secondaryColor, false);
            }
            strokeSlider.setProgress(Math.round((editingStyle.strokeWidthDp - NexusAvatarFrameStyle.MIN_STROKE_DP) * 10f));
            glowSlider.setProgress(Math.round(editingStyle.glowIntensity * 100f));
            angleSlider.setProgress(Math.round(editingStyle.gradientAngle));
            alphaSlider.setProgress(Math.round(editingStyle.alpha * 100f));

            boolean hasImg = editingStyle.hasCustomImage();
            removeImageButton.setVisibility(hasImg ? View.VISIBLE : View.GONE);
            imageControlsContainer.setVisibility(hasImg ? View.VISIBLE : View.GONE);
            if (hasImg) {
                imageScaleSlider.setProgress(Math.round((editingStyle.imageScale - NexusAvatarFrameStyle.MIN_IMAGE_SCALE) * 100f));
                imageRotationSlider.setProgress(Math.round(editingStyle.imageRotation + 180f));
                imageAlphaSlider.setProgress(Math.round(editingStyle.imageAlpha * 100f));
            }

            clearDoodleButton.setVisibility(editingStyle.hasCustomDoodle() ? View.VISIBLE : View.GONE);
        } finally {
            updatingControls = false;
        }
        refreshPreviews();
    }

    private void refreshPreviews() {
        if (largePreviewView != null) {
            largePreviewView.setStyle(editingStyle);
        }
        if (smallPreviewView != null) {
            smallPreviewView.setStyle(editingStyle);
        }
    }

    private void persistAndBroadcast() {
        NexusAvatarFrameConfig.setEnabled(frameEnabled);
        NexusAvatarFrameConfig.setActiveStyle(editingStyle);
        NotificationCenter.getInstance(currentAccount).postNotificationName(
                NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_AVATAR);
    }

    private void showSavePresetDialog() {
        Activity activity = getParentActivity();
        if (activity == null) {
            return;
        }
        EditTextBoldCursor input = new EditTextBoldCursor(activity);
        input.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        input.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint));
        input.setHint(LocaleController.getString(R.string.NexusAvatarFrameSavePresetHint));
        input.setSingleLine(true);
        input.setText(getPresetDisplayName(editingStyle.presetId));
        input.setSelection(input.length());

        FrameLayout container = new FrameLayout(activity);
        container.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(8), AndroidUtilities.dp(20), 0);
        container.addView(input, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setTitle(LocaleController.getString(R.string.NexusAvatarFrameSavePreset));
        builder.setView(container);
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        builder.setPositiveButton(LocaleController.getString(R.string.Save), (dialog, which) -> {
            String presetName = input.getText() != null ? input.getText().toString().trim() : "";
            if (presetName.isEmpty()) {
                presetName = getPresetDisplayName(editingStyle.presetId);
            }
            NexusAvatarFrameConfig.savePreset(editingStyle.toBuilder().setId("").setName(presetName).build());
            rebuildSavedPresets(activity);
            BulletinFactory.of(this).createSimpleBulletin(R.raw.contact_check,
                    LocaleController.getString(R.string.NexusAvatarFramePresetSaved)).show();
        });
        showDialog(builder.create());
    }

    private void showDeletePresetDialog(@NonNull NexusAvatarFrameStyle preset) {
        Activity activity = getParentActivity();
        if (activity == null) {
            return;
        }
        String displayName = preset.name.isEmpty() ? getPresetDisplayName(preset.presetId) : preset.name;
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setTitle(LocaleController.getString(R.string.NexusAvatarFrameDeletePresetTitle));
        builder.setMessage(String.format(LocaleController.getString(R.string.NexusAvatarFrameDeletePresetMsg), displayName));
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        builder.setPositiveButton(LocaleController.getString(R.string.Delete), (dialog, which) -> {
            NexusAvatarFrameConfig.deletePreset(preset.id);
            rebuildSavedPresets(activity);
            BulletinFactory.of(this).createSimpleBulletin(R.raw.ic_delete,
                    LocaleController.getString(R.string.NexusAvatarFramePresetDeleted)).show();
        });
        showDialog(builder.create());
    }

    private void showHexColorDialog(boolean isPrimary) {
        Activity activity = getParentActivity();
        if (activity == null) {
            return;
        }
        int current = isPrimary ? editingStyle.primaryColor : editingStyle.secondaryColor;
        EditTextBoldCursor input = new EditTextBoldCursor(activity);
        input.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        input.setHint(LocaleController.getString(R.string.NexusAvatarFrameHexColorHint));
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setSingleLine(true);
        input.setText(String.format(Locale.US, "#%06X", (0xFFFFFF & current)));
        input.setSelection(input.length());

        FrameLayout container = new FrameLayout(activity);
        container.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(8), AndroidUtilities.dp(20), 0);
        container.addView(input, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setTitle(LocaleController.getString(R.string.NexusAvatarFrameHexColorTitle));
        builder.setView(container);
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        builder.setPositiveButton(LocaleController.getString(R.string.OK), (dialog, which) -> {
            String raw = input.getText() != null ? input.getText().toString().trim() : "";
            if (!raw.startsWith("#")) {
                raw = "#" + raw;
            }
            try {
                int parsed = Color.parseColor(raw);
                editingStyle = isPrimary
                        ? editingStyle.toBuilder().setPrimaryColor(parsed).build()
                        : editingStyle.toBuilder().setSecondaryColor(parsed).build();
                syncControlsFromStyle();
                persistAndBroadcast();
            } catch (IllegalArgumentException ignored) {
            }
        });
        showDialog(builder.create());
    }

    private void showDoodleStudioDialog() {
        Activity activity = getParentActivity();
        if (activity == null) {
            return;
        }

        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setGravity(Gravity.CENTER_HORIZONTAL);
        container.setPadding(AndroidUtilities.dp(16), AndroidUtilities.dp(10), AndroidUtilities.dp(16), AndroidUtilities.dp(8));

        TextView hint = new TextView(activity);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        hint.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        hint.setText(LocaleController.getString(R.string.NexusAvatarFrameDoodleHint));
        container.addView(hint, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        // Layered preview: real avatar + current non-doodle frame underneath, interactive doodle canvas on top
        FrameLayout canvasStage = new FrameLayout(activity);
        GradientDrawable stageBg = new GradientDrawable();
        stageBg.setCornerRadius(AndroidUtilities.dp(16));
        stageBg.setColor(Theme.getColor(Theme.key_windowBackgroundGray));
        canvasStage.setBackground(stageBg);

        int stageDp = 236;
        int avatarDp = Math.round(stageDp / NexusAvatarFrameRenderer.DOODLE_CANVAS_RATIO);
        TLRPC.User self = UserConfig.getInstance(currentAccount).getCurrentUser();
        AvatarFramePreviewView bgPreview = new AvatarFramePreviewView(activity, avatarDp, self);
        bgPreview.setStyle(editingStyle.toBuilder().setCustomDoodlePath(null).build());
        canvasStage.addView(bgPreview, LayoutHelper.createFrame(stageDp, stageDp, Gravity.CENTER));

        NexusAvatarDoodleView doodleView = new NexusAvatarDoodleView(activity);
        final int loadGen = ++doodleLoadGeneration;
        final boolean[] basePending = {editingStyle.hasCustomDoodle()};
        final View[] saveButton = new View[1];
        Runnable baseReady = () -> {
            basePending[0] = false;
            if (saveButton[0] != null) {
                saveButton[0].setEnabled(true);
                saveButton[0].setAlpha(1f);
            }
        };
        canvasStage.addView(doodleView, LayoutHelper.createFrame(stageDp, stageDp, Gravity.CENTER));
        container.addView(canvasStage, LayoutHelper.createLinear(stageDp, stageDp, 0, 0, 0, 10));

        // Brush color palette
        LinearLayout paletteRow = new LinearLayout(activity);
        paletteRow.setOrientation(LinearLayout.HORIZONTAL);
        HorizontalScrollView paletteScroll = new HorizontalScrollView(activity);
        paletteScroll.setHorizontalScrollBarEnabled(false);
        paletteScroll.addView(paletteRow);
        container.addView(paletteScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        Runnable[] refreshPaletteRef = new Runnable[1];
        refreshPaletteRef[0] = () -> {
            paletteRow.removeAllViews();
            for (int c : PALETTE_COLORS) {
                boolean sel = !doodleView.isEraserMode() && doodleView.getBrushColor() == c;
                paletteRow.addView(createColorDot(activity, c, sel, () -> {
                    doodleView.setEraserMode(false);
                    doodleView.setBrushColor(c);
                    refreshPaletteRef[0].run();
                }), LayoutHelper.createLinear(28, 28, 0, 0, 6, 0));
            }
        };
        refreshPaletteRef[0].run();

        // Brush size slider
        SliderRow sizeRow = new SliderRow(activity, LocaleController.getString(R.string.NexusAvatarFrameDoodleSize),
                2, 18, progress -> {
            doodleView.setBrushSizeDp(progress);
            return progress + "dp";
        }, null);
        sizeRow.setProgress(6);
        container.addView(sizeRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 6));

        // Tools row: Eraser, Undo, Clear
        LinearLayout toolsRow = new LinearLayout(activity);
        toolsRow.setOrientation(LinearLayout.HORIZONTAL);
        toolsRow.setGravity(Gravity.CENTER);

        TextView eraserBtn = createPillButton(activity, LocaleController.getString(R.string.NexusAvatarFrameDoodleEraser), false);
        eraserBtn.setOnClickListener(v -> {
            boolean next = !doodleView.isEraserMode();
            doodleView.setEraserMode(next);
            eraserBtn.setText(LocaleController.getString(
                    next ? R.string.NexusAvatarFrameDoodleBrush : R.string.NexusAvatarFrameDoodleEraser));
            refreshPaletteRef[0].run();
        });
        toolsRow.addView(eraserBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));

        TextView undoBtn = createPillButton(activity, LocaleController.getString(R.string.NexusAvatarFrameDoodleUndo), false);
        undoBtn.setOnClickListener(v -> {
            doodleView.undo();
        });
        toolsRow.addView(undoBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 0, 8, 0));

        TextView clearBtn = createPillButton(activity, LocaleController.getString(R.string.NexusAvatarFrameDoodleClear), false);
        clearBtn.setOnClickListener(v -> {
            doodleLoadGeneration++;
            doodleView.clear();
            baseReady.run();
        });
        toolsRow.addView(clearBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        container.addView(toolsRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setTitle(LocaleController.getString(R.string.NexusAvatarFrameDoodleTitle));
        builder.setView(container);
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        builder.setPositiveButton(LocaleController.getString(R.string.NexusAvatarFrameDoodleSave), (dialog, which) -> {
            // An empty canvas before the previous doodle loads is not a deletion.
            if (basePending[0]) return;
            Bitmap exported = doodleView.exportBitmap();
            if (exported == null) {
                editingStyle = editingStyle.toBuilder().setCustomDoodlePath(null).build();
                syncControlsFromStyle();
                persistAndBroadcast();
                return;
            }
            Utilities.globalQueue.postRunnable(() -> {
                String path = NexusAvatarFrameConfig.saveBitmapToFramesDir(exported, "doodle");
                if (!exported.isRecycled()) {
                    exported.recycle();
                }
                AndroidUtilities.runOnUIThread(() -> {
                    if (path != null) {
                        editingStyle = editingStyle.toBuilder().setCustomDoodlePath(path).build();
                        if (!frameEnabled) {
                            frameEnabled = true;
                            enableCheckCell.setChecked(true);
                        }
                        syncControlsFromStyle();
                        persistAndBroadcast();
                        BulletinFactory.of(this).createSimpleBulletin(R.raw.contact_check,
                                LocaleController.getString(R.string.NexusAvatarFrameDoodleSaved)).show();
                    }
                });
            });
        });
        AlertDialog doodleDialog = builder.create();
        if (showDialog(doodleDialog, d -> doodleLoadGeneration++) == null || !basePending[0]) return;
        saveButton[0] = doodleDialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (saveButton[0] != null) {
            saveButton[0].setEnabled(false);
            saveButton[0].setAlpha(0.5f);
        }
        NexusAvatarFrameRenderer.loadBitmapAsync(editingStyle.customDoodlePath, existing -> {
            Activity parent = getParentActivity();
            if (loadGen != doodleLoadGeneration || !doodleDialog.isShowing()
                    || parent == null || parent.isFinishing() || parent.isDestroyed() || isFinished) {
                return;
            }
            if (existing != null && !existing.isRecycled()) {
                // The base is a separate layer. Strokes drawn during the read stay on top.
                doodleView.setBaseBitmap(existing);
            }
            baseReady.run();
        });
    }

    private void launchPickFrameImage() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("image/*");
            startActivityForResult(intent, REQ_PICK_FRAME_IMAGE);
        } catch (Throwable e) {
            FileLog.e("NexusAvatarFrameEditorActivity pick image failed", e);
        }
    }

    private void launchExportFrame() {
        try {
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("application/octet-stream");
            String fileName = "nexus_frame_" + editingStyle.presetId.toLowerCase(Locale.US) + NexusAvatarFrameCodec.FILE_EXTENSION;
            intent.putExtra(Intent.EXTRA_TITLE, fileName);
            startActivityForResult(intent, REQ_EXPORT_FRAME);
        } catch (Throwable e) {
            FileLog.e("NexusAvatarFrameEditorActivity export intent failed", e);
        }
    }

    private void launchImportFrame() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            startActivityForResult(intent, REQ_IMPORT_FRAME);
        } catch (Throwable e) {
            FileLog.e("NexusAvatarFrameEditorActivity import intent failed", e);
        }
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Activity activity = getParentActivity();
        if (activity == null) {
            return;
        }
        Uri uri = data.getData();

        if (requestCode == REQ_PICK_FRAME_IMAGE) {
            Utilities.globalQueue.postRunnable(() -> {
                String savedPath = null;
                try (InputStream in = activity.getContentResolver().openInputStream(uri)) {
                    if (in != null) {
                        Bitmap bmp = NexusAvatarFrameConfig.decodeAndNormalizeImage(in);
                        if (bmp != null) {
                            try {
                                savedPath = NexusAvatarFrameConfig.saveBitmapToFramesDir(bmp, "img");
                            } finally {
                                if (!bmp.isRecycled()) {
                                    bmp.recycle();
                                }
                            }
                        }
                    }
                } catch (Throwable e) {
                    FileLog.e("NexusAvatarFrameEditorActivity image decode failed", e);
                }
                final String finalPath = savedPath;
                AndroidUtilities.runOnUIThread(() -> {
                    if (finalPath != null) {
                        editingStyle = editingStyle.toBuilder().setCustomFrameImagePath(finalPath).build();
                        if (!frameEnabled) {
                            frameEnabled = true;
                            enableCheckCell.setChecked(true);
                        }
                        syncControlsFromStyle();
                        persistAndBroadcast();
                        BulletinFactory.of(this).createSimpleBulletin(R.raw.contact_check,
                                LocaleController.getString(R.string.NexusAvatarFrameImageLoaded)).show();
                    } else {
                        BulletinFactory.of(this).createErrorBulletin(
                                LocaleController.getString(R.string.NexusAvatarFrameImageLoadFailed)).show();
                    }
                });
            });
        } else if (requestCode == REQ_EXPORT_FRAME) {
            final NexusAvatarFrameStyle snapshot = editingStyle;
            Utilities.globalQueue.postRunnable(() -> {
                boolean ok = false;
                try {
                    byte[] payload = NexusAvatarFrameCodec.exportToBytes(snapshot);
                    try (OutputStream out = activity.getContentResolver().openOutputStream(uri)) {
                        if (out != null) {
                            out.write(payload);
                            out.flush();
                            ok = true;
                        }
                    }
                } catch (Throwable e) {
                    FileLog.e("NexusAvatarFrameEditorActivity export failed", e);
                }
                final boolean success = ok;
                AndroidUtilities.runOnUIThread(() -> {
                    if (success) {
                        BulletinFactory.of(this).createSimpleBulletin(R.raw.contact_check,
                                LocaleController.getString(R.string.NexusAvatarFrameExported)).show();
                    } else {
                        BulletinFactory.of(this).createErrorBulletin(
                                LocaleController.getString(R.string.NexusAvatarFrameExportFailed)).show();
                    }
                });
            });
        } else if (requestCode == REQ_IMPORT_FRAME) {
            Utilities.globalQueue.postRunnable(() -> {
                NexusAvatarFrameStyle imported = null;
                try (InputStream in = activity.getContentResolver().openInputStream(uri)) {
                    if (in != null) {
                        byte[] raw = NexusAvatarFrameConfig.readStreamBounded(in, NexusAvatarFrameCodec.MAX_FILE_BYTES);
                        if (raw != null) {
                            imported = NexusAvatarFrameCodec.importFromBytes(raw, NexusAvatarFrameConfig.getFramesDir());
                        }
                    }
                } catch (Throwable e) {
                    FileLog.e("NexusAvatarFrameEditorActivity import failed", e);
                }
                final NexusAvatarFrameStyle result = imported;
                AndroidUtilities.runOnUIThread(() -> {
                    if (result != null) {
                        editingStyle = result;
                        frameEnabled = true;
                        enableCheckCell.setChecked(true);
                        syncControlsFromStyle();
                        persistAndBroadcast();
                        BulletinFactory.of(this).createSimpleBulletin(R.raw.contact_check,
                                LocaleController.getString(R.string.NexusAvatarFrameImported)).show();
                    } else {
                        BulletinFactory.of(this).createErrorBulletin(
                                LocaleController.getString(R.string.NexusAvatarFrameImportFailed)).show();
                    }
                });
            });
        }
    }

    private static String getPresetDisplayName(String presetId) {
        switch (presetId) {
            case NexusAvatarFrameStyle.PRESET_NEON_RING:
                return LocaleController.getString(R.string.NexusAvatarFramePresetNeon);
            case NexusAvatarFrameStyle.PRESET_WINTER_FROST:
                return LocaleController.getString(R.string.NexusAvatarFramePresetFrost);
            case NexusAvatarFrameStyle.PRESET_CAT_EARS:
                return LocaleController.getString(R.string.NexusAvatarFramePresetCat);
            case NexusAvatarFrameStyle.PRESET_CAPYBARA_CROWN:
                return LocaleController.getString(R.string.NexusAvatarFramePresetCapybara);
            case NexusAvatarFrameStyle.PRESET_SAKURA_WREATH:
                return LocaleController.getString(R.string.NexusAvatarFramePresetSakura);
            case NexusAvatarFrameStyle.PRESET_CYBER_ORBIT:
                return LocaleController.getString(R.string.NexusAvatarFramePresetCyber);
            case NexusAvatarFrameStyle.PRESET_LIQUID_GLASS:
                return LocaleController.getString(R.string.NexusAvatarFramePresetGlass);
            case NexusAvatarFrameStyle.PRESET_CUSTOM:
                return LocaleController.getString(R.string.NexusAvatarFramePresetCustom);
            case NexusAvatarFrameStyle.PRESET_NONE:
            default:
                return LocaleController.getString(R.string.NexusAvatarFramePresetNone);
        }
    }

    private static LinearLayout createCard(Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(AndroidUtilities.dp(14));
        bg.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        card.setBackground(bg);
        return card;
    }

    private static TextView createSectionHeader(Context context, String text) {
        TextView tv = new TextView(context);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueHeader));
        tv.setText(text);
        return tv;
    }

    private static TextView createLabel(Context context, String text) {
        TextView tv = new TextView(context);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        tv.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        tv.setText(text);
        return tv;
    }

    private static TextView createPillButton(Context context, String text, boolean accent) {
        TextView btn = new TextView(context);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        btn.setTypeface(AndroidUtilities.bold());
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(7), AndroidUtilities.dp(14), AndroidUtilities.dp(7));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(AndroidUtilities.dp(18));
        if (accent) {
            bg.setColor(Theme.getColor(Theme.key_featuredStickers_addButton));
            btn.setTextColor(Theme.getColor(Theme.key_featuredStickers_buttonText));
        } else {
            bg.setColor(Theme.getColor(Theme.key_windowBackgroundGray));
            btn.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        }
        btn.setBackground(bg);
        btn.setText(text);
        return btn;
    }

    private interface SliderFormatter {
        String onProgress(int progress);
    }

    private static final class SliderRow extends LinearLayout {
        private final SeekBar seekBar;
        private final TextView valueView;
        private final int min;

        SliderRow(Context context, String label, int min, int max,
                  SliderFormatter formatter, @Nullable Runnable onRelease) {
            super(context);
            this.min = min;
            setOrientation(VERTICAL);
            setPadding(0, AndroidUtilities.dp(4), 0, AndroidUtilities.dp(4));

            LinearLayout header = new LinearLayout(context);
            header.setOrientation(HORIZONTAL);
            TextView title = createLabel(context, label);
            header.addView(title, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

            valueView = new TextView(context);
            valueView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            valueView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            header.addView(valueView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
            addView(header, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            seekBar = new SeekBar(context);
            seekBar.setMax(Math.max(1, max - min));
            seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                    valueView.setText(formatter.onProgress(min + progress));
                }

                @Override
                public void onStartTrackingTouch(SeekBar sb) {
                }

                @Override
                public void onStopTrackingTouch(SeekBar sb) {
                    if (onRelease != null) {
                        onRelease.run();
                    }
                }
            });
            addView(seekBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

        void setProgress(int value) {
            int clamped = Math.max(0, Math.min(seekBar.getMax(), value - min));
            seekBar.setProgress(clamped);
        }
    }

    /**
     * Renders the user's real Telegram avatar with a live {@link NexusAvatarFrameStyle} overlay.
     */
    private static final class AvatarFramePreviewView extends View {
        private final ImageReceiver imageReceiver;
        private final float avatarSizePx;
        private NexusAvatarFrameStyle style = NexusAvatarFrameStyle.createDefault();

        AvatarFramePreviewView(Context context, int avatarSizeDp, @Nullable TLRPC.User user) {
            super(context);
            this.avatarSizePx = AndroidUtilities.dp(avatarSizeDp);
            this.imageReceiver = new ImageReceiver(this);
            this.imageReceiver.setSuppressAvatarFrame(true);
            this.imageReceiver.setRoundRadius(Math.round(avatarSizePx * 0.5f));
            AvatarDrawable avatarDrawable = new AvatarDrawable();
            if (user != null) {
                avatarDrawable.setInfo(user);
                imageReceiver.setForUserOrChat(user, avatarDrawable);
            } else {
                avatarDrawable.setInfo(0, "N", "P");
                imageReceiver.setImageBitmap(avatarDrawable);
            }
        }

        void setStyle(@NonNull NexusAvatarFrameStyle style) {
            this.style = style;
            invalidate();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            imageReceiver.onAttachedToWindow();
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            imageReceiver.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            super.onDraw(canvas);
            float size = Math.min(avatarSizePx, Math.min(getWidth(), getHeight()) * 0.85f);
            float x = (getWidth() - size) * 0.5f;
            float y = (getHeight() - size) * 0.5f;
            imageReceiver.setImageCoords(x, y, size, size);
            imageReceiver.draw(canvas);
            NexusAvatarFrameRenderer.draw(canvas, x, y, size, size, 1f, style);
        }
    }

    /**
     * Compact thumbnail preview for preset carousel items and saved preset chips.
     */
    private static final class PresetThumbnailView extends View {
        private final NexusAvatarFrameStyle style;
        private final Paint circlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        PresetThumbnailView(Context context, @NonNull NexusAvatarFrameStyle style) {
            super(context);
            this.style = style;
            circlePaint.setColor(Theme.multAlpha(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText), 0.25f));
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            super.onDraw(canvas);
            float side = Math.min(getWidth(), getHeight());
            float avatarSize = side * 0.7f;
            float x = (getWidth() - avatarSize) * 0.5f;
            float y = (getHeight() - avatarSize) * 0.5f;
            canvas.drawCircle(getWidth() * 0.5f, getHeight() * 0.5f, avatarSize * 0.5f, circlePaint);
            NexusAvatarFrameRenderer.draw(canvas, x, y, avatarSize, avatarSize, 1f, style);
        }
    }
}
