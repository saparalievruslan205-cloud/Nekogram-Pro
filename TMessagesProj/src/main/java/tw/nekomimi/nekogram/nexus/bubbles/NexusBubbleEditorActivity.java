package tw.nekomimi.nekogram.nexus.bubbles;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;
import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Visual editor for Nexus Bubble Studio.
 * Entry point: {@code presentFragment(new NexusBubbleEditorActivity())}.
 */
public class NexusBubbleEditorActivity extends BaseFragment {

    private static final int MENU_RESET = 1;

    private static final int REQ_PICK_STICKER = 7401;
    private static final int REQ_PICK_FRAME = 7402;
    private static final int REQ_IMPORT_FILE = 7403;

    private static final int[] COLOR_PALETTE = new int[]{
            0xFF3B82F6, 0xFF6366F1, 0xFF8B5CF6, 0xFFEC4899,
            0xFFF43F5E, 0xFFF97316, 0xFFF59E0B, 0xFF10B981,
            0xFF06B6D4, 0xFF00F5D4, 0xFF1E293B, 0xFF0F172A,
            0xFFF5D7B2, 0xFFFFB7C5, 0xFFE2E8F0, 0xFFFFFFFF
    };

    private static final int[] DOODLE_PALETTE = new int[]{
            0xFFFFFFFF, 0xFF111827, 0xFFFF4D6D, 0xFFFF9800,
            0xFFFFEB3B, 0xFF4ADE80, 0xFF00F5D4, 0xFF38BDF8,
            0xFFA78BFA, 0xFFF472B6
    };

    private boolean editingOutgoing = true;
    private NexusBubbleStyle currentStyle;
    private BubblePreviewView previewView;
    private LinearLayout controlsContainer;

    @Override
    public View createView(Context context) {
        currentStyle = NexusBubbleConfig.getStyleCopy(editingOutgoing);

        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle(LocaleController.getString(R.string.NexusBubbleStudioTitle));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_RESET) {
                    applyStyle(NexusBubbleStyle.createPreset(NexusBubbleStyle.PRESET_DEFAULT, editingOutgoing));
                    rebuildControls(context);
                }
            }
        });
        ActionBarMenu menu = actionBar.createMenu();
        menu.addItem(0, R.drawable.ic_ab_other)
                .addSubItem(MENU_RESET, 0, LocaleController.getString(R.string.NexusBubbleResetStyle));

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));

        previewView = new BubblePreviewView(context);
        root.addView(previewView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 196));

        ScrollView scrollView = new ScrollView(context);
        scrollView.setFillViewport(true);
        controlsContainer = new LinearLayout(context);
        controlsContainer.setOrientation(LinearLayout.VERTICAL);
        controlsContainer.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(10), AndroidUtilities.dp(12), AndroidUtilities.dp(24));
        scrollView.addView(controlsContainer, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        root.addView(scrollView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 0, 1f));

        rebuildControls(context);
        previewView.invalidate();

        fragmentView = root;
        return fragmentView;
    }

    private void applyStyle(@NonNull NexusBubbleStyle updated) {
        currentStyle = updated.copy().clamp();
        NexusBubbleConfig.setStyle(editingOutgoing, currentStyle);
        if (previewView != null) {
            previewView.invalidate();
        }
        notifyThemeUpdated();
    }

    private void notifyThemeUpdated() {
        try {
            NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.didSetNewTheme, false);
        } catch (Throwable ignored) {
        }
    }

    private void rebuildControls(@NonNull Context context) {
        controlsContainer.removeAllViews();

        // 1. Master toggles & target tabs
        LinearLayout topCard = createCard(context);
        topCard.addView(createSwitchRow(context, LocaleController.getString(R.string.NexusBubbleEnable),
                NexusBubbleConfig.isEnabled(), checked -> {
                    NexusBubbleConfig.setEnabled(checked);
                    if (previewView != null) {
                        previewView.invalidate();
                    }
                    notifyThemeUpdated();
                }));
        topCard.addView(createSwitchRow(context, LocaleController.getString(R.string.NexusBubbleSameForBoth),
                NexusBubbleConfig.isSameForBoth(), checked -> {
                    NexusBubbleConfig.setSameForBoth(checked);
                    if (checked) {
                        editingOutgoing = true;
                    }
                    currentStyle = NexusBubbleConfig.getStyleCopy(editingOutgoing);
                    rebuildControls(context);
                    if (previewView != null) {
                        previewView.invalidate();
                    }
                    notifyThemeUpdated();
                }));

        if (!NexusBubbleConfig.isSameForBoth()) {
            LinearLayout tabRow = new LinearLayout(context);
            tabRow.setOrientation(LinearLayout.HORIZONTAL);
            tabRow.setPadding(0, AndroidUtilities.dp(6), 0, AndroidUtilities.dp(2));
            tabRow.addView(createTabButton(context, LocaleController.getString(R.string.NexusBubbleTabOutgoing), editingOutgoing, () -> {
                if (!editingOutgoing) {
                    editingOutgoing = true;
                    currentStyle = NexusBubbleConfig.getStyleCopy(true);
                    rebuildControls(context);
                    if (previewView != null) {
                        previewView.invalidate();
                    }
                }
            }), LayoutHelper.createLinear(0, 38, 1f, 0, 0, 6, 0));
            tabRow.addView(createTabButton(context, LocaleController.getString(R.string.NexusBubbleTabIncoming), !editingOutgoing, () -> {
                if (editingOutgoing) {
                    editingOutgoing = false;
                    currentStyle = NexusBubbleConfig.getStyleCopy(false);
                    rebuildControls(context);
                    if (previewView != null) {
                        previewView.invalidate();
                    }
                }
            }), LayoutHelper.createLinear(0, 38, 1f, 6, 0, 0, 0));
            topCard.addView(tabRow);
        }
        controlsContainer.addView(topCard);

        // 2. Built-in Presets Carousel
        LinearLayout presetsCard = createCard(context);
        presetsCard.addView(createSectionHeader(context, LocaleController.getString(R.string.NexusBubbleSectionPresets)));
        HorizontalScrollView hsv = new HorizontalScrollView(context);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout presetRow = new LinearLayout(context);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        for (String presetId : NexusBubbleStyle.BUILT_IN_PRESETS) {
            presetRow.addView(createPresetChipCard(context, presetId));
        }
        hsv.addView(presetRow);
        presetsCard.addView(hsv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 4, 0, 4));
        controlsContainer.addView(presetsCard);

        // 3. Shape
        LinearLayout shapeCard = createCard(context);
        shapeCard.addView(createSectionHeader(context, LocaleController.getString(R.string.NexusBubbleSectionShape)));
        shapeCard.addView(createSliderRow(context, LocaleController.getString(R.string.NexusBubbleCornerRadius),
                NexusBubbleStyle.MIN_CORNER_RADIUS_DP, NexusBubbleStyle.MAX_CORNER_RADIUS_DP, currentStyle.cornerRadiusDp, "dp",
                val -> {
                    currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                    currentStyle.cornerRadiusDp = val;
                    applyStyle(currentStyle);
                }));
        shapeCard.addView(createChipGroup(context, LocaleController.getString(R.string.NexusBubbleTailMode),
                new String[]{
                        LocaleController.getString(R.string.NexusBubbleTailClassic),
                        LocaleController.getString(R.string.NexusBubbleTailNone),
                        LocaleController.getString(R.string.NexusBubbleTailCapsule),
                        LocaleController.getString(R.string.NexusBubbleTailCutCorners)
                }, currentStyle.tailMode, idx -> {
                    currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                    currentStyle.tailMode = idx;
                    applyStyle(currentStyle);
                    rebuildControls(context);
                }));
        controlsContainer.addView(shapeCard);

        // 4. Fill & Opacity
        LinearLayout fillCard = createCard(context);
        fillCard.addView(createSectionHeader(context, LocaleController.getString(R.string.NexusBubbleSectionFill)));
        fillCard.addView(createChipGroup(context, LocaleController.getString(R.string.NexusBubbleFillType),
                new String[]{
                        LocaleController.getString(R.string.NexusBubbleFillTheme),
                        LocaleController.getString(R.string.NexusBubbleFillSolid),
                        LocaleController.getString(R.string.NexusBubbleFillGradient),
                        LocaleController.getString(R.string.NexusBubbleFillGlass)
                }, currentStyle.fillType, idx -> {
                    currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                    currentStyle.fillType = idx;
                    applyStyle(currentStyle);
                    rebuildControls(context);
                }));
        if (currentStyle.fillType != NexusBubbleStyle.FILL_THEME_DEFAULT) {
            fillCard.addView(createColorRow(context, LocaleController.getString(R.string.NexusBubbleColorPrimary),
                    currentStyle.fillColor1, c -> {
                        currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                        currentStyle.fillColor1 = c;
                        applyStyle(currentStyle);
                    }));
        }
        if (currentStyle.fillType == NexusBubbleStyle.FILL_GRADIENT || currentStyle.fillType == NexusBubbleStyle.FILL_TRANSPARENT_GLASS) {
            fillCard.addView(createColorRow(context, LocaleController.getString(R.string.NexusBubbleColorSecondary),
                    currentStyle.fillColor2, c -> {
                        currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                        currentStyle.fillColor2 = c;
                        applyStyle(currentStyle);
                    }));
        }
        if (currentStyle.fillType == NexusBubbleStyle.FILL_GRADIENT) {
            fillCard.addView(createSliderRow(context, LocaleController.getString(R.string.NexusBubbleGradientAngle),
                    0, 360, currentStyle.gradientAngle, "°", val -> {
                        currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                        currentStyle.gradientAngle = val;
                        applyStyle(currentStyle);
                    }));
        }
        fillCard.addView(createSliderRow(context, LocaleController.getString(R.string.NexusBubbleOpacity),
                NexusBubbleStyle.MIN_OPACITY_PERCENT, NexusBubbleStyle.MAX_OPACITY_PERCENT, currentStyle.opacityPercent, "%",
                val -> {
                    currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                    currentStyle.opacityPercent = val;
                    applyStyle(currentStyle);
                }));
        controlsContainer.addView(fillCard);

        // 5. Border & Effects
        LinearLayout effectsCard = createCard(context);
        effectsCard.addView(createSectionHeader(context, LocaleController.getString(R.string.NexusBubbleSectionEffects)));
        effectsCard.addView(createSliderRow(context, LocaleController.getString(R.string.NexusBubbleStrokeWidth),
                0, 30, Math.round(currentStyle.strokeWidthDp * 10f), "x0.1dp", val -> {
                    currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                    currentStyle.strokeWidthDp = val / 10f;
                    applyStyle(currentStyle);
                }));
        if (currentStyle.strokeWidthDp > 0.01f) {
            effectsCard.addView(createColorRow(context, LocaleController.getString(R.string.NexusBubbleStrokeColor),
                    currentStyle.strokeColor, c -> {
                        currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                        currentStyle.strokeColor = c;
                        applyStyle(currentStyle);
                    }));
        }
        effectsCard.addView(createSwitchRow(context, LocaleController.getString(R.string.NexusBubbleGlow),
                currentStyle.glowEnabled, checked -> {
                    currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                    currentStyle.glowEnabled = checked;
                    applyStyle(currentStyle);
                    rebuildControls(context);
                }));
        if (currentStyle.glowEnabled) {
            effectsCard.addView(createColorRow(context, LocaleController.getString(R.string.NexusBubbleGlowColor),
                    currentStyle.glowColor, c -> {
                        currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                        currentStyle.glowColor = c;
                        applyStyle(currentStyle);
                    }));
        }
        effectsCard.addView(createSwitchRow(context, LocaleController.getString(R.string.NexusBubbleAccentStripe),
                currentStyle.accentStripeEnabled, checked -> {
                    currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                    currentStyle.accentStripeEnabled = checked;
                    applyStyle(currentStyle);
                    rebuildControls(context);
                }));
        if (currentStyle.accentStripeEnabled) {
            effectsCard.addView(createColorRow(context, LocaleController.getString(R.string.NexusBubbleAccentStripeColor),
                    currentStyle.accentStripeColor, c -> {
                        currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                        currentStyle.accentStripeColor = c;
                        applyStyle(currentStyle);
                    }));
        }
        effectsCard.addView(createSwitchRow(context, LocaleController.getString(R.string.NexusBubbleShadow),
                currentStyle.shadowEnabled, checked -> {
                    currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                    currentStyle.shadowEnabled = checked;
                    applyStyle(currentStyle);
                }));
        controlsContainer.addView(effectsCard);

        // 6. Ornaments
        LinearLayout decorCard = createCard(context);
        decorCard.addView(createSectionHeader(context, LocaleController.getString(R.string.NexusBubbleSectionDecor)));
        decorCard.addView(createChipGroup(context, null,
                new String[]{
                        LocaleController.getString(R.string.NexusBubbleOrnamentNone),
                        LocaleController.getString(R.string.NexusBubblePresetCapybara),
                        LocaleController.getString(R.string.NexusBubblePresetCatEars),
                        LocaleController.getString(R.string.NexusBubblePresetWinter),
                        LocaleController.getString(R.string.NexusBubblePresetSakura),
                        LocaleController.getString(R.string.NexusBubblePresetPixelRpg),
                        LocaleController.getString(R.string.NexusBubblePresetCyberHud)
                }, currentStyle.ornamentType, idx -> {
                    currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                    currentStyle.ornamentType = idx;
                    applyStyle(currentStyle);
                    rebuildControls(context);
                }));
        controlsContainer.addView(decorCard);

        // 7. Custom Sticker, 9-Slice Frame & Doodle
        LinearLayout mediaCard = createCard(context);
        mediaCard.addView(createSectionHeader(context, LocaleController.getString(R.string.NexusBubbleSectionCustomMedia)));

        LinearLayout stickerBtnRow = new LinearLayout(context);
        stickerBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        stickerBtnRow.addView(createActionButton(context, LocaleController.getString(R.string.NexusBubblePickSticker), true,
                () -> launchImagePicker(REQ_PICK_STICKER)), LayoutHelper.createLinear(0, 40, 1f, 0, 4, 4, 4));
        if (currentStyle.customStickerPath != null) {
            stickerBtnRow.addView(createActionButton(context, LocaleController.getString(R.string.NexusBubbleClearSticker), false, () -> {
                currentStyle.customStickerPath = null;
                applyStyle(currentStyle);
                rebuildControls(context);
            }), LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 40, 4, 4, 0, 4));
        }
        mediaCard.addView(stickerBtnRow);

        if (currentStyle.customStickerPath != null) {
            mediaCard.addView(createChipGroup(context, LocaleController.getString(R.string.NexusBubbleStickerAnchor),
                    new String[]{
                            LocaleController.getString(R.string.NexusBubbleAnchorTopLeft),
                            LocaleController.getString(R.string.NexusBubbleAnchorTopRight),
                            LocaleController.getString(R.string.NexusBubbleAnchorTopCenter),
                            LocaleController.getString(R.string.NexusBubbleAnchorBottomLeft),
                            LocaleController.getString(R.string.NexusBubbleAnchorBottomRight)
                    }, currentStyle.stickerAnchor, idx -> {
                        currentStyle.stickerAnchor = idx;
                        applyStyle(currentStyle);
                        rebuildControls(context);
                    }));
            mediaCard.addView(createSliderRow(context, LocaleController.getString(R.string.NexusBubbleStickerSize),
                    NexusBubbleStyle.MIN_STICKER_SIZE_DP, NexusBubbleStyle.MAX_STICKER_SIZE_DP, currentStyle.stickerSizeDp, "dp",
                    val -> {
                        currentStyle.stickerSizeDp = val;
                        applyStyle(currentStyle);
                    }));
            mediaCard.addView(createSliderRow(context, LocaleController.getString(R.string.NexusBubbleStickerOffsetX),
                    NexusBubbleStyle.MIN_STICKER_OFFSET_DP, NexusBubbleStyle.MAX_STICKER_OFFSET_DP, currentStyle.stickerOffsetXDp, "dp",
                    val -> {
                        currentStyle.stickerOffsetXDp = val;
                        applyStyle(currentStyle);
                    }));
            mediaCard.addView(createSliderRow(context, LocaleController.getString(R.string.NexusBubbleStickerOffsetY),
                    NexusBubbleStyle.MIN_STICKER_OFFSET_DP, NexusBubbleStyle.MAX_STICKER_OFFSET_DP, currentStyle.stickerOffsetYDp, "dp",
                    val -> {
                        currentStyle.stickerOffsetYDp = val;
                        applyStyle(currentStyle);
                    }));
        }

        LinearLayout frameBtnRow = new LinearLayout(context);
        frameBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        frameBtnRow.addView(createActionButton(context, LocaleController.getString(R.string.NexusBubblePickFrame), true,
                () -> launchImagePicker(REQ_PICK_FRAME)), LayoutHelper.createLinear(0, 40, 1f, 0, 4, 4, 4));
        if (currentStyle.customFramePath != null) {
            frameBtnRow.addView(createActionButton(context, LocaleController.getString(R.string.NexusBubbleClearFrame), false, () -> {
                currentStyle.customFramePath = null;
                applyStyle(currentStyle);
                rebuildControls(context);
            }), LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 40, 4, 4, 0, 4));
        }
        mediaCard.addView(frameBtnRow);

        if (currentStyle.customFramePath != null) {
            mediaCard.addView(createSliderRow(context, LocaleController.getString(R.string.NexusBubbleFrameInset),
                    NexusBubbleStyle.MIN_FRAME_INSET_PERCENT, NexusBubbleStyle.MAX_FRAME_INSET_PERCENT, currentStyle.frameInsetPercent, "%",
                    val -> {
                        currentStyle.frameInsetPercent = val;
                        applyStyle(currentStyle);
                    }));
        }

        LinearLayout doodleBtnRow = new LinearLayout(context);
        doodleBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        doodleBtnRow.addView(createActionButton(context, LocaleController.getString(R.string.NexusBubbleDrawDoodle), true,
                () -> showDoodleDialog(context)), LayoutHelper.createLinear(0, 40, 1f, 0, 4, 4, 4));
        if (currentStyle.customDoodlePath != null) {
            doodleBtnRow.addView(createActionButton(context, LocaleController.getString(R.string.NexusBubbleClearDoodle), false, () -> {
                currentStyle.customDoodlePath = null;
                applyStyle(currentStyle);
                rebuildControls(context);
            }), LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 40, 4, 4, 0, 4));
        }
        mediaCard.addView(doodleBtnRow);
        controlsContainer.addView(mediaCard);

        // 8. My Presets & Import/Export
        LinearLayout shareCard = createCard(context);
        shareCard.addView(createSectionHeader(context, LocaleController.getString(R.string.NexusBubbleSectionMyPresets)));

        shareCard.addView(createActionButton(context, LocaleController.getString(R.string.NexusBubbleSavePreset), true,
                () -> showSavePresetDialog(context)), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 40, 0, 4, 0, 6));

        LinearLayout exportRow = new LinearLayout(context);
        exportRow.setOrientation(LinearLayout.HORIZONTAL);
        exportRow.addView(createActionButton(context, LocaleController.getString(R.string.NexusBubbleExportCode), false,
                () -> exportToClipboard(context)), LayoutHelper.createLinear(0, LayoutHelper.MATCH_PARENT, 1f, 0, 2, 4, 2));
        exportRow.addView(createActionButton(context, LocaleController.getString(R.string.NexusBubbleExportFile), false,
                () -> exportToShareFile(context)), LayoutHelper.createLinear(0, LayoutHelper.MATCH_PARENT, 1f, 4, 2, 0, 2));
        shareCard.addView(exportRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        LinearLayout importRow = new LinearLayout(context);
        importRow.setOrientation(LinearLayout.HORIZONTAL);
        importRow.addView(createActionButton(context, LocaleController.getString(R.string.NexusBubbleImportCode), false,
                () -> showImportCodeDialog(context)), LayoutHelper.createLinear(0, LayoutHelper.MATCH_PARENT, 1f, 0, 4, 4, 4));
        importRow.addView(createActionButton(context, LocaleController.getString(R.string.NexusBubbleImportFile), false,
                this::launchImportFilePicker), LayoutHelper.createLinear(0, LayoutHelper.MATCH_PARENT, 1f, 4, 4, 0, 4));
        shareCard.addView(importRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        List<NexusBubbleConfig.SavedPreset> saved = NexusBubbleConfig.getSavedPresets();
        if (saved.isEmpty()) {
            TextView empty = new TextView(context);
            empty.setText(LocaleController.getString(R.string.NexusBubbleNoSavedPresets));
            empty.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            empty.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            empty.setPadding(AndroidUtilities.dp(4), AndroidUtilities.dp(8), AndroidUtilities.dp(4), AndroidUtilities.dp(2));
            shareCard.addView(empty);
        } else {
            for (NexusBubbleConfig.SavedPreset preset : saved) {
                LinearLayout row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(AndroidUtilities.dp(4), AndroidUtilities.dp(6), AndroidUtilities.dp(4), AndroidUtilities.dp(6));

                TextView nameView = new TextView(context);
                nameView.setText(preset.name);
                nameView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
                nameView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
                nameView.setSingleLine(true);
                nameView.setEllipsize(TextUtils.TruncateAt.END);
                nameView.setOnClickListener(v -> {
                    applyStyle(preset.style);
                    rebuildControls(context);
                    Toast.makeText(context, LocaleController.getString(R.string.NexusBubblePresetApplied), Toast.LENGTH_SHORT).show();
                });
                row.addView(nameView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

                TextView delBtn = new TextView(context);
                delBtn.setText("✕");
                delBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
                delBtn.setTextColor(Theme.getColor(Theme.key_text_RedRegular));
                delBtn.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(4), AndroidUtilities.dp(6), AndroidUtilities.dp(4));
                delBtn.setOnClickListener(v -> {
                    NexusBubbleConfig.deleteUserPreset(preset.id);
                    rebuildControls(context);
                    Toast.makeText(context, LocaleController.getString(R.string.NexusBubblePresetDeleted), Toast.LENGTH_SHORT).show();
                });
                row.addView(delBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
                shareCard.addView(row);
            }
        }
        controlsContainer.addView(shareCard);
    }

    private void launchImagePicker(int requestCode) {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("image/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(Intent.createChooser(intent, ""), requestCode);
        } catch (Throwable e) {
            FileLog.e("NexusBubbleEditorActivity launchImagePicker failed", e);
        }
    }

    private void launchImportFilePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.setType("*/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(intent, REQ_IMPORT_FILE);
        } catch (Throwable e) {
            FileLog.e("NexusBubbleEditorActivity launchImportFilePicker failed", e);
        }
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        super.onActivityResultFragment(requestCode, resultCode, data);
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Context context = getParentActivity();
        if (context == null) {
            return;
        }
        Uri uri = data.getData();
        if (requestCode == REQ_PICK_STICKER) {
            String fileName = NexusBubbleConfig.importImageFromUri(context, uri, "sticker");
            if (fileName != null) {
                currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                currentStyle.customStickerPath = fileName;
                NexusBubbleRenderer.clearBitmapCache();
                applyStyle(currentStyle);
                rebuildControls(context);
            } else {
                Toast.makeText(context, LocaleController.getString(R.string.NexusBubbleImageLoadFailed), Toast.LENGTH_SHORT).show();
            }
        } else if (requestCode == REQ_PICK_FRAME) {
            String fileName = NexusBubbleConfig.importImageFromUri(context, uri, "frame");
            if (fileName != null) {
                currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                currentStyle.customFramePath = fileName;
                NexusBubbleRenderer.clearBitmapCache();
                applyStyle(currentStyle);
                rebuildControls(context);
            } else {
                Toast.makeText(context, LocaleController.getString(R.string.NexusBubbleImageLoadFailed), Toast.LENGTH_SHORT).show();
            }
        } else if (requestCode == REQ_IMPORT_FILE) {
            importFromUri(context, uri);
        }
    }

    private void showDoodleDialog(@NonNull Context context) {
        LinearLayout container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(10), AndroidUtilities.dp(14), AndroidUtilities.dp(10));

        NexusDoodleCanvasView canvasView = new NexusDoodleCanvasView(context);
        canvasView.setPreviewStyle(currentStyle, editingOutgoing,
                Theme.getColor(editingOutgoing ? Theme.key_chat_outBubble : Theme.key_chat_inBubble));
        GradientDrawable canvasBg = new GradientDrawable();
        canvasBg.setColor(0xFF1A2232);
        canvasBg.setCornerRadius(AndroidUtilities.dp(14));
        canvasView.setBackground(canvasBg);
        container.addView(canvasView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 190, 0, 4, 0, 10));

        // Color swatches for brush
        HorizontalScrollView colorScroll = new HorizontalScrollView(context);
        colorScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout colorRow = new LinearLayout(context);
        colorRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int c : DOODLE_PALETTE) {
            View swatch = createColorSwatch(context, c, c == canvasView.getBrushColor());
            swatch.setOnClickListener(v -> canvasView.setBrushColor(c));
            colorRow.addView(swatch);
        }
        colorScroll.addView(colorRow);
        container.addView(colorScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        // Brush size slider
        container.addView(createSliderRow(context, LocaleController.getString(R.string.NexusBubbleDoodleBrushSize),
                2, 16, Math.round(canvasView.getBrushWidthDp()), "dp", canvasView::setBrushWidthDp));

        // Tool buttons: Eraser, Undo, Clear
        LinearLayout toolsRow = new LinearLayout(context);
        toolsRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView eraserBtn = createActionButton(context, LocaleController.getString(R.string.NexusBubbleDoodleEraser), false, null);
        eraserBtn.setOnClickListener(v -> {
            boolean next = !canvasView.isEraserMode();
            canvasView.setEraserMode(next);
            styleButton(eraserBtn, next);
        });
        toolsRow.addView(eraserBtn, LayoutHelper.createLinear(0, 36, 1f, 0, 4, 4, 4));
        toolsRow.addView(createActionButton(context, LocaleController.getString(R.string.NexusBubbleDoodleUndo), false,
                canvasView::undo), LayoutHelper.createLinear(0, 36, 1f, 4, 4, 4, 4));
        toolsRow.addView(createActionButton(context, LocaleController.getString(R.string.NexusBubbleDoodleClear), false,
                canvasView::clearAll), LayoutHelper.createLinear(0, 36, 1f, 4, 4, 0, 4));
        container.addView(toolsRow);

        AlertDialog.Builder builder = new AlertDialog.Builder(context);
        builder.setTitle(LocaleController.getString(R.string.NexusBubbleDoodleTitle));
        builder.setView(container);
        builder.setPositiveButton(LocaleController.getString(R.string.NexusBubbleDoodleSave), (d, w) -> {
            Bitmap bmp = canvasView.exportDoodleBitmap();
            if (bmp != null) {
                String savedName = NexusBubbleConfig.saveBitmapAsset("doodle", bmp);
                if (!bmp.isRecycled()) {
                    bmp.recycle();
                }
                if (savedName != null) {
                    currentStyle.presetId = NexusBubbleStyle.PRESET_CUSTOM;
                    currentStyle.customDoodlePath = savedName;
                    NexusBubbleRenderer.clearBitmapCache();
                    applyStyle(currentStyle);
                    rebuildControls(context);
                }
            }
        });
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        showDialog(builder.create());
    }

    private void showSavePresetDialog(@NonNull Context context) {
        EditText input = new EditText(context);
        input.setHint(LocaleController.getString(R.string.NexusBubblePresetNameHint));
        input.setSingleLine(true);
        input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        input.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint));
        FrameLayout wrap = new FrameLayout(context);
        wrap.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(8), AndroidUtilities.dp(20), AndroidUtilities.dp(4));
        wrap.addView(input, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        AlertDialog.Builder builder = new AlertDialog.Builder(context);
        builder.setTitle(LocaleController.getString(R.string.NexusBubbleSavePreset));
        builder.setView(wrap);
        builder.setPositiveButton(LocaleController.getString(R.string.Save), (d, w) -> {
            String name = input.getText() == null ? "" : input.getText().toString().trim();
            NexusBubbleConfig.saveUserPreset(name.isEmpty() ? "My Bubble" : name, currentStyle);
            rebuildControls(context);
            Toast.makeText(context, LocaleController.getString(R.string.NexusBubblePresetSaved), Toast.LENGTH_SHORT).show();
        });
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        showDialog(builder.create());
    }

    private void exportToClipboard(@NonNull Context context) {
        try {
            String encoded = NexusBubbleCodec.exportPreset(
                    currentStyle.presetId, currentStyle, NexusBubbleConfig.getBubblesDir(), true);
            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("nexusbubble", encoded));
                Toast.makeText(context, LocaleController.getString(R.string.NexusBubbleCopiedToClipboard), Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable e) {
            FileLog.e("NexusBubbleEditorActivity exportToClipboard failed", e);
            Toast.makeText(context, e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void exportToShareFile(@NonNull Context context) {
        try {
            String encoded = NexusBubbleCodec.exportPreset(
                    currentStyle.presetId, currentStyle, NexusBubbleConfig.getBubblesDir(), false);
            File cacheDir = new File(context.getCacheDir(), "nexus_bubbles_share");
            if (!cacheDir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                cacheDir.mkdirs();
            }
            File outFile = new File(cacheDir, "preset_" + System.currentTimeMillis() + NexusBubbleCodec.FILE_EXTENSION);
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(encoded.getBytes(StandardCharsets.UTF_8));
                fos.flush();
            }
            Uri uri = FileProvider.getUriForFile(context, ApplicationLoader.getApplicationId() + ".provider", outFile);
            Intent share = new Intent(Intent.ACTION_SEND);
            share.setType("application/octet-stream");
            share.putExtra(Intent.EXTRA_STREAM, uri);
            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            context.startActivity(Intent.createChooser(share, LocaleController.getString(R.string.NexusBubbleExportFile)));
        } catch (Throwable e) {
            FileLog.e("NexusBubbleEditorActivity exportToShareFile failed", e);
            Toast.makeText(context, e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void showImportCodeDialog(@NonNull Context context) {
        EditText input = new EditText(context);
        input.setHint(LocaleController.getString(R.string.NexusBubbleImportHint));
        input.setMinLines(3);
        input.setMaxLines(6);
        input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        input.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint));
        FrameLayout wrap = new FrameLayout(context);
        wrap.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(8), AndroidUtilities.dp(20), AndroidUtilities.dp(4));
        wrap.addView(input, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        AlertDialog.Builder builder = new AlertDialog.Builder(context);
        builder.setTitle(LocaleController.getString(R.string.NexusBubbleImportCode));
        builder.setView(wrap);
        builder.setPositiveButton(LocaleController.getString(R.string.OK), (d, w) -> {
            String raw = input.getText() == null ? "" : input.getText().toString();
            try {
                NexusBubbleCodec.ImportedPreset imported = NexusBubbleCodec.importPreset(raw, NexusBubbleConfig.getBubblesDir());
                NexusBubbleRenderer.clearBitmapCache();
                NexusBubbleConfig.saveUserPreset(imported.name, imported.style);
                applyStyle(imported.style);
                rebuildControls(context);
                Toast.makeText(context, LocaleController.getString(R.string.NexusBubbleImportSuccess), Toast.LENGTH_SHORT).show();
            } catch (Throwable e) {
                Toast.makeText(context, LocaleController.getString(R.string.NexusBubbleImportFailed), Toast.LENGTH_SHORT).show();
            }
        });
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null);
        showDialog(builder.create());
    }

    private void importFromUri(@NonNull Context context, @NonNull Uri uri) {
        try (InputStream is = context.getContentResolver().openInputStream(uri);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            if (is == null) {
                Toast.makeText(context, LocaleController.getString(R.string.NexusBubbleImportFailed), Toast.LENGTH_SHORT).show();
                return;
            }
            byte[] buf = new byte[8192];
            int total = 0;
            int read;
            while ((read = is.read(buf)) != -1) {
                total += read;
                if (total > NexusBubbleCodec.MAX_PAYLOAD_BYTES) {
                    Toast.makeText(context, LocaleController.getString(R.string.NexusBubbleImportFailed), Toast.LENGTH_SHORT).show();
                    return;
                }
                bos.write(buf, 0, read);
            }
            NexusBubbleCodec.ImportedPreset imported = NexusBubbleCodec.importPreset(bos.toByteArray(), NexusBubbleConfig.getBubblesDir());
            NexusBubbleRenderer.clearBitmapCache();
            NexusBubbleConfig.saveUserPreset(imported.name, imported.style);
            applyStyle(imported.style);
            rebuildControls(context);
            Toast.makeText(context, LocaleController.getString(R.string.NexusBubbleImportSuccess), Toast.LENGTH_SHORT).show();
        } catch (Throwable e) {
            FileLog.e("NexusBubbleEditorActivity importFromUri failed", e);
            Toast.makeText(context, LocaleController.getString(R.string.NexusBubbleImportFailed), Toast.LENGTH_SHORT).show();
        }
    }

    // ---- UI Builders ----

    private LinearLayout createCard(@NonNull Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(12), AndroidUtilities.dp(14), AndroidUtilities.dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        bg.setCornerRadius(AndroidUtilities.dp(14));
        card.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = AndroidUtilities.dp(10);
        card.setLayoutParams(lp);
        return card;
    }

    private TextView createSectionHeader(@NonNull Context context, @NonNull String title) {
        TextView tv = new TextView(context);
        tv.setText(title);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        tv.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueHeader));
        tv.setPadding(0, 0, 0, AndroidUtilities.dp(6));
        return tv;
    }

    private View createSwitchRow(@NonNull Context context, @NonNull String title, boolean checked, @NonNull BooleanConsumer listener) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, AndroidUtilities.dp(6), 0, AndroidUtilities.dp(6));

        TextView label = new TextView(context);
        label.setText(title);
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        label.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        row.addView(label, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        Switch sw = new Switch(context);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> listener.accept(isChecked));
        row.addView(sw, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        row.setOnClickListener(v -> sw.toggle());
        return row;
    }

    private TextView createTabButton(@NonNull Context context, @NonNull String title, boolean selected, @NonNull Runnable onClick) {
        TextView tv = new TextView(context);
        tv.setText(title);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        tv.setTypeface(selected ? AndroidUtilities.bold() : Typeface.DEFAULT);
        styleButton(tv, selected);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private TextView createActionButton(@NonNull Context context, @NonNull String title, boolean primary, @Nullable Runnable onClick) {
        TextView tv = new TextView(context);
        tv.setText(title);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        tv.setTypeface(AndroidUtilities.bold());
        tv.setMinHeight(AndroidUtilities.dp(42));
        tv.setMaxLines(2);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(8), AndroidUtilities.dp(10), AndroidUtilities.dp(8));
        styleButton(tv, primary);
        if (onClick != null) {
            tv.setOnClickListener(v -> onClick.run());
        }
        return tv;
    }

    private void styleButton(@NonNull TextView tv, boolean active) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(AndroidUtilities.dp(10));
        int accent = Theme.getColor(Theme.key_windowBackgroundWhiteBlueButton);
        if (active) {
            bg.setColor(accent);
            tv.setTextColor(0xFFFFFFFF);
        } else {
            bg.setColor(ColorUtils.setAlphaComponent(accent, 28));
            tv.setTextColor(accent);
        }
        tv.setBackground(bg);
    }

    private View createPresetChipCard(@NonNull Context context, @NonNull String presetId) {
        boolean selected = presetId.equals(currentStyle.presetId);
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(AndroidUtilities.dp(8), AndroidUtilities.dp(8), AndroidUtilities.dp(8), AndroidUtilities.dp(8));

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(AndroidUtilities.dp(12));
        int accent = Theme.getColor(Theme.key_windowBackgroundWhiteBlueButton);
        bg.setColor(selected ? ColorUtils.setAlphaComponent(accent, 34) : ColorUtils.setAlphaComponent(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText), 12));
        bg.setStroke(AndroidUtilities.dp(selected ? 2 : 1), selected ? accent : 0x22888888);
        box.setBackground(bg);

        NexusBubbleStyle sample = NexusBubbleStyle.createPreset(presetId, editingOutgoing);
        MiniBubblePreviewView mini = new MiniBubblePreviewView(context, sample, editingOutgoing);
        box.addView(mini, LayoutHelper.createLinear(76, 44));

        TextView name = new TextView(context);
        name.setText(getPresetTitle(presetId));
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        name.setSingleLine(true);
        name.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        name.setPadding(0, AndroidUtilities.dp(4), 0, 0);
        box.addView(name, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(AndroidUtilities.dp(96), ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = AndroidUtilities.dp(8);
        box.setLayoutParams(lp);
        box.setOnClickListener(v -> {
            if (!NexusBubbleConfig.isEnabled() && !NexusBubbleStyle.PRESET_DEFAULT.equals(presetId)) {
                NexusBubbleConfig.setEnabled(true);
            }
            applyStyle(NexusBubbleStyle.createPreset(presetId, editingOutgoing));
            rebuildControls(context);
        });
        return box;
    }

    private View createSliderRow(
            @NonNull Context context,
            @NonNull String title,
            int min,
            int max,
            int current,
            @NonNull String unit,
            @NonNull IntConsumer onChange
    ) {
        LinearLayout wrap = new LinearLayout(context);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, AndroidUtilities.dp(4), 0, AndroidUtilities.dp(4));

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        TextView label = new TextView(context);
        label.setText(title);
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        label.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        header.addView(label, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        TextView valueText = new TextView(context);
        valueText.setText(formatSliderValue(current, unit));
        valueText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        valueText.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText));
        header.addView(valueText, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        wrap.addView(header);

        SeekBar bar = new SeekBar(context);
        bar.setMax(Math.max(1, max - min));
        bar.setProgress(Math.max(0, Math.min(max - min, current - min)));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int val = min + progress;
                valueText.setText(formatSliderValue(val, unit));
                if (fromUser) {
                    onChange.accept(val);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        wrap.addView(bar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        return wrap;
    }

    private String formatSliderValue(int value, @NonNull String unit) {
        if ("x0.1dp".equals(unit)) {
            return String.format(java.util.Locale.US, "%.1f dp", value / 10f);
        }
        return value + " " + unit;
    }

    private View createChipGroup(
            @NonNull Context context,
            @Nullable String label,
            @NonNull String[] items,
            int selectedIndex,
            @NonNull IntConsumer onSelect
    ) {
        LinearLayout wrap = new LinearLayout(context);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, AndroidUtilities.dp(4), 0, AndroidUtilities.dp(4));

        if (label != null) {
            TextView tv = new TextView(context);
            tv.setText(label);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            tv.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
            tv.setPadding(0, 0, 0, AndroidUtilities.dp(4));
            wrap.addView(tv);
        }

        HorizontalScrollView hsv = new HorizontalScrollView(context);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            TextView chip = new TextView(context);
            chip.setText(items[i]);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            chip.setPadding(AndroidUtilities.dp(12), AndroidUtilities.dp(6), AndroidUtilities.dp(12), AndroidUtilities.dp(6));
            styleButton(chip, i == selectedIndex);
            chip.setOnClickListener(v -> onSelect.accept(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = AndroidUtilities.dp(6);
            row.addView(chip, lp);
        }
        hsv.addView(row);
        wrap.addView(hsv);
        return wrap;
    }

    private View createColorRow(@NonNull Context context, @NonNull String label, int selectedColor, @NonNull IntConsumer onPick) {
        LinearLayout wrap = new LinearLayout(context);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, AndroidUtilities.dp(4), 0, AndroidUtilities.dp(4));

        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        tv.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        tv.setPadding(0, 0, 0, AndroidUtilities.dp(4));
        wrap.addView(tv);

        HorizontalScrollView hsv = new HorizontalScrollView(context);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int c : COLOR_PALETTE) {
            boolean isSel = (c & 0x00FFFFFF) == (selectedColor & 0x00FFFFFF);
            View swatch = createColorSwatch(context, c, isSel);
            swatch.setOnClickListener(v -> {
                onPick.accept(c);
                rebuildControls(context);
            });
            row.addView(swatch);
        }
        hsv.addView(row);
        wrap.addView(hsv);
        return wrap;
    }

    private View createColorSwatch(@NonNull Context context, int color, boolean selected) {
        View v = new View(context);
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(color);
        gd.setStroke(AndroidUtilities.dp(selected ? 3 : 1), selected ? Theme.getColor(Theme.key_windowBackgroundWhiteBlueButton) : 0x55888888);
        v.setBackground(gd);
        int size = AndroidUtilities.dp(30);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.rightMargin = AndroidUtilities.dp(8);
        v.setLayoutParams(lp);
        return v;
    }

    @NonNull
    private static String getPresetTitle(@NonNull String presetId) {
        switch (presetId) {
            case NexusBubbleStyle.PRESET_CAPYBARA:
                return LocaleController.getString(R.string.NexusBubblePresetCapybara);
            case NexusBubbleStyle.PRESET_CAT_EARS:
                return LocaleController.getString(R.string.NexusBubblePresetCatEars);
            case NexusBubbleStyle.PRESET_WINTER:
                return LocaleController.getString(R.string.NexusBubblePresetWinter);
            case NexusBubbleStyle.PRESET_SAKURA:
                return LocaleController.getString(R.string.NexusBubblePresetSakura);
            case NexusBubbleStyle.PRESET_PIXEL_RPG:
                return LocaleController.getString(R.string.NexusBubblePresetPixelRpg);
            case NexusBubbleStyle.PRESET_CYBER_HUD:
                return LocaleController.getString(R.string.NexusBubblePresetCyberHud);
            case NexusBubbleStyle.PRESET_GLASS:
                return LocaleController.getString(R.string.NexusBubblePresetGlass);
            case NexusBubbleStyle.PRESET_DEFAULT:
            default:
                return LocaleController.getString(R.string.NexusBubblePresetDefault);
        }
    }

    private interface BooleanConsumer {
        void accept(boolean value);
    }

    private interface IntConsumer {
        void accept(int value);
    }

    // ---- Live Preview Views ----

    private final class BubblePreviewView extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint timePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Rect inBounds = new Rect();
        private final Rect outBounds = new Rect();
        private int lastW;
        private int lastH;

        BubblePreviewView(@NonNull Context context) {
            super(context);
            textPaint.setTextSize(AndroidUtilities.dp(14));
            timePaint.setTextSize(AndroidUtilities.dp(11));
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            if (w != lastW || h != lastH) {
                lastW = w;
                lastH = h;
                bgPaint.setShader(new LinearGradient(
                        0f, 0f, w, h,
                        new int[]{0xFF1A2538, 0xFF283C5A, 0xFF1E334D},
                        null, Shader.TileMode.CLAMP
                ));
            }
            canvas.drawRect(0, 0, w, h, bgPaint);

            int padX = AndroidUtilities.dp(14);
            int bubbleW = Math.min(w - padX * 3, AndroidUtilities.dp(250));
            int bubbleH = AndroidUtilities.dp(62);

            // Incoming bubble (top-left)
            inBounds.set(padX, AndroidUtilities.dp(22), padX + bubbleW, AndroidUtilities.dp(22) + bubbleH);
            NexusBubbleStyle inStyle = NexusBubbleConfig.isEnabled()
                    ? NexusBubbleConfig.getStyleCopy(false)
                    : NexusBubbleStyle.createPreset(NexusBubbleStyle.PRESET_DEFAULT, false);
            int inFallback = Theme.getColor(Theme.key_chat_inBubble);
            NexusBubbleRenderer.drawBubble(canvas, inBounds, false, false, false, false, false, false, 255, inFallback, null, null, null, 0, inStyle);
            drawSampleText(canvas, inBounds, false, inStyle, inFallback,
                    LocaleController.getString(R.string.NexusBubblePreviewIncoming), "12:40");

            // Outgoing bubble (bottom-right)
            outBounds.set(w - padX - bubbleW, AndroidUtilities.dp(106), w - padX, AndroidUtilities.dp(106) + bubbleH);
            NexusBubbleStyle outStyle = NexusBubbleConfig.isEnabled()
                    ? NexusBubbleConfig.getStyleCopy(true)
                    : NexusBubbleStyle.createPreset(NexusBubbleStyle.PRESET_DEFAULT, true);
            int outFallback = Theme.getColor(Theme.key_chat_outBubble);
            NexusBubbleRenderer.drawBubble(canvas, outBounds, true, false, false, false, false, false, 255, outFallback, null, null, null, 0, outStyle);
            drawSampleText(canvas, outBounds, true, outStyle, outFallback,
                    LocaleController.getString(R.string.NexusBubblePreviewOutgoing), "12:41 ✓✓");
        }

        private void drawSampleText(
                @NonNull Canvas canvas,
                @NonNull Rect bounds,
                boolean isOut,
                @NonNull NexusBubbleStyle style,
                int fallbackBg,
                @NonNull String message,
                @NonNull String time
        ) {
            int sampleBg = style.fillType == NexusBubbleStyle.FILL_THEME_DEFAULT ? fallbackBg : style.fillColor1;
            boolean darkBg = ColorUtils.calculateLuminance(sampleBg) < 0.45 && style.fillType != NexusBubbleStyle.FILL_TRANSPARENT_GLASS;
            int textColor = darkBg ? 0xFFF8FAFC : (style.fillType == NexusBubbleStyle.FILL_TRANSPARENT_GLASS ? 0xFFFFFFFF : 0xFF111827);
            textPaint.setColor(textColor);
            timePaint.setColor(ColorUtils.setAlphaComponent(textColor, 175));

            float startX = bounds.left + AndroidUtilities.dp(isOut ? 14 : 20);
            float maxTextW = bounds.width() - AndroidUtilities.dp(34);
            String clipped = TextUtils.ellipsize(message, new android.text.TextPaint(textPaint), maxTextW, TextUtils.TruncateAt.END).toString();
            canvas.drawText(clipped, startX, bounds.top + AndroidUtilities.dp(28), textPaint);

            float timeW = timePaint.measureText(time);
            canvas.drawText(time, bounds.right - AndroidUtilities.dp(isOut ? 18 : 12) - timeW, bounds.bottom - AndroidUtilities.dp(11), timePaint);
        }
    }

    private static final class MiniBubblePreviewView extends View {
        private final NexusBubbleStyle style;
        private final boolean isOut;
        private final Rect rect = new Rect();

        MiniBubblePreviewView(@NonNull Context context, @NonNull NexusBubbleStyle style, boolean isOut) {
            super(context);
            this.style = style;
            this.isOut = isOut;
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            super.onDraw(canvas);
            int padX = AndroidUtilities.dp(4);
            int padY = AndroidUtilities.dp(10);
            rect.set(padX, padY, Math.max(padX + 8, getWidth() - padX), Math.max(padY + 8, getHeight() - AndroidUtilities.dp(4)));
            int fallback = Theme.getColor(isOut ? Theme.key_chat_outBubble : Theme.key_chat_inBubble);
            NexusBubbleRenderer.drawBubble(canvas, rect, isOut, false, false, false, false, false, 255, fallback, null, null, null, 0, style);
        }
    }
}
