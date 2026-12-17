package tw.nekomimi.nekogram.nexus.profile;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.AndroidUtilities.dpf2;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.ProfileBackdrop;
import org.telegram.ui.Components.Switch;

import java.util.ArrayList;
import java.util.List;

/**
 * Interactive editor for Nexus Profile Studio: live profile preview with Liquid Glass
 * buttons and bio card, gallery image picker, built-in glass presets, blur/dim/glass
 * sliders, adaptive palette toggle &amp; swatches, and one-tap reset.
 */
public class NexusProfileEditorActivity extends BaseFragment {

    private static final int REQUEST_PICK_BACKDROP = 4471;
    private static final int MENU_RESET_ID = 1;

    @Nullable
    private Bitmap cachedCustomBitmap;
    private boolean customBitmapLoading;
    private boolean destroyed;

    private ProfilePreviewCard previewCard;
    private Switch enabledSwitch;
    private Switch adaptiveSwitch;
    private SeekBar blurSeekBar;
    private TextView blurValueView;
    private SeekBar dimSeekBar;
    private TextView dimValueView;
    private SeekBar glassSeekBar;
    private TextView glassValueView;
    private View pickImageButton;
    private TextView pickImageText;
    private ImageView pickImageIcon;
    private final List<PresetCardView> presetCards = new ArrayList<>();
    private final View[] paletteDots = new View[3];

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle(LocaleController.getString(R.string.NexusProfileStudio));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_RESET_ID) {
                    performReset(context);
                }
            }
        });
        ActionBarMenu menu = actionBar.createMenu();
        menu.addItem(MENU_RESET_ID, R.drawable.msg_reset);

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));

        ScrollView scrollView = new ScrollView(context);
        scrollView.setFillViewport(true);
        scrollView.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        root.addView(scrollView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(14), dp(16), dp(28));
        scrollView.addView(content, LayoutHelper.createScroll(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP));

        // 1. Live Profile Preview Card
        previewCard = new ProfilePreviewCard(context);
        content.addView(previewCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 276, 0, 0, 0, 14));

        // 2. Master Toggle Card
        LinearLayout enableCard = createSectionCard(context);
        LinearLayout enableRow = new LinearLayout(context);
        enableRow.setOrientation(LinearLayout.HORIZONTAL);
        enableRow.setGravity(Gravity.CENTER_VERTICAL);
        enableRow.setPadding(dp(16), dp(14), dp(16), dp(14));

        LinearLayout enableLabels = new LinearLayout(context);
        enableLabels.setOrientation(LinearLayout.VERTICAL);
        TextView enableTitle = new TextView(context);
        enableTitle.setText(LocaleController.getString(R.string.NexusProfileCustomBackdrop));
        enableTitle.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        enableTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        enableTitle.setTypeface(AndroidUtilities.bold());
        enableLabels.addView(enableTitle, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        TextView enableSub = new TextView(context);
        enableSub.setText(LocaleController.getString(R.string.NexusProfileCustomBackdropInfo));
        enableSub.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
        enableSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        enableLabels.addView(enableSub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 3, 0, 0));

        enableRow.addView(enableLabels, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 12, 0));

        enabledSwitch = new Switch(context);
        enabledSwitch.setColors(Theme.key_switchTrack, Theme.key_switchTrackChecked,
                Theme.key_windowBackgroundWhite, Theme.key_windowBackgroundWhite);
        enableRow.addView(enabledSwitch, LayoutHelper.createLinear(37, 20));
        enableCard.addView(enableRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        enableRow.setOnClickListener(v -> {
            boolean next = !NexusProfileConfig.isCustomBackdropToggleOn();
            NexusProfileConfig.setCustomBackdropEnabled(next);
            syncControlsAndPreview(true);
        });
        content.addView(enableCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 12));

        // 3. Pick Image from Gallery Button
        LinearLayout pickRow = new LinearLayout(context);
        pickRow.setOrientation(LinearLayout.HORIZONTAL);
        pickRow.setGravity(Gravity.CENTER);
        pickRow.setPadding(dp(18), dp(14), dp(18), dp(14));
        pickImageButton = pickRow;

        pickImageIcon = new ImageView(context);
        pickImageIcon.setImageResource(R.drawable.msg_photos);
        pickRow.addView(pickImageIcon, LayoutHelper.createLinear(22, 22, 0, 0, 10, 0));

        pickImageText = new TextView(context);
        pickImageText.setText(LocaleController.getString(R.string.NexusProfilePickImage));
        pickImageText.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        pickImageText.setTypeface(AndroidUtilities.bold());
        pickRow.addView(pickImageText, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        pickRow.setOnClickListener(v -> launchGalleryPicker());
        content.addView(pickRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 14));

        // 4. Built-in Glass Presets Horizontal Carousel
        TextView presetsHeader = createHeaderLabel(context, LocaleController.getString(R.string.NexusProfilePresets));
        content.addView(presetsHeader, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 4, 0, 4, 8));

        HorizontalScrollView presetsScroll = new HorizontalScrollView(context);
        presetsScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout presetsContainer = new LinearLayout(context);
        presetsContainer.setOrientation(LinearLayout.HORIZONTAL);
        presetsContainer.setPadding(dp(2), dp(2), dp(2), dp(4));
        presetsScroll.addView(presetsContainer, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        presetCards.clear();
        for (NexusProfileConfig.BackdropMode preset : NexusProfileConfig.BackdropMode.presets()) {
            PresetCardView card = new PresetCardView(context, preset, getPresetTitle(preset));
            card.setOnClickListener(v -> {
                NexusProfileConfig.setBackdropMode(preset);
                syncControlsAndPreview(true);
            });
            presetCards.add(card);
            presetsContainer.addView(card, LayoutHelper.createLinear(100, 118, 0, 0, 10, 0));
        }
        content.addView(presetsScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 14));

        // 5. Sliders Card (Blur, Dim, Liquid Glass)
        LinearLayout slidersCard = createSectionCard(context);
        slidersCard.setPadding(dp(16), dp(14), dp(16), dp(14));

        blurValueView = new TextView(context);
        blurSeekBar = addSliderRow(
                context,
                slidersCard,
                LocaleController.getString(R.string.NexusProfileBlurRadius),
                blurValueView,
                NexusProfileConfig.MAX_BLUR_RADIUS,
                NexusProfileConfig.getBlurRadius(),
                progress -> {
                    NexusProfileConfig.setBlurRadius(progress);
                    blurValueView.setText(String.valueOf(progress));
                    updatePreviewOnly();
                });

        dimValueView = new TextView(context);
        dimSeekBar = addSliderRow(
                context,
                slidersCard,
                LocaleController.getString(R.string.NexusProfileDimAlpha),
                dimValueView,
                NexusProfileConfig.MAX_DIM_ALPHA,
                NexusProfileConfig.getDimAlpha(),
                progress -> {
                    NexusProfileConfig.setDimAlpha(progress);
                    dimValueView.setText(progress + "%");
                    updatePreviewOnly();
                });

        glassValueView = new TextView(context);
        glassSeekBar = addSliderRow(
                context,
                slidersCard,
                LocaleController.getString(R.string.NexusProfileLiquidGlass),
                glassValueView,
                NexusProfileConfig.MAX_LIQUID_GLASS_STRENGTH,
                NexusProfileConfig.getLiquidGlassStrength(),
                progress -> {
                    NexusProfileConfig.setLiquidGlassStrength(progress);
                    glassValueView.setText(progress + "%");
                    updatePreviewOnly();
                });

        content.addView(slidersCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 14));

        // 6. Adaptive Button Colors & Palette Swatches Card
        LinearLayout adaptiveCard = createSectionCard(context);
        LinearLayout adaptiveRow = new LinearLayout(context);
        adaptiveRow.setOrientation(LinearLayout.HORIZONTAL);
        adaptiveRow.setGravity(Gravity.CENTER_VERTICAL);
        adaptiveRow.setPadding(dp(16), dp(14), dp(16), dp(10));

        LinearLayout adaptiveLabels = new LinearLayout(context);
        adaptiveLabels.setOrientation(LinearLayout.VERTICAL);
        TextView adaptiveTitle = new TextView(context);
        adaptiveTitle.setText(LocaleController.getString(R.string.NexusProfileAdaptiveButtons));
        adaptiveTitle.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        adaptiveTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
        adaptiveTitle.setTypeface(AndroidUtilities.bold());
        adaptiveLabels.addView(adaptiveTitle, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        TextView adaptiveSub = new TextView(context);
        adaptiveSub.setText(LocaleController.getString(R.string.NexusProfileAdaptiveButtonsInfo));
        adaptiveSub.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
        adaptiveSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        adaptiveLabels.addView(adaptiveSub, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 3, 0, 0));

        adaptiveRow.addView(adaptiveLabels, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 12, 0));

        adaptiveSwitch = new Switch(context);
        adaptiveSwitch.setColors(Theme.key_switchTrack, Theme.key_switchTrackChecked,
                Theme.key_windowBackgroundWhite, Theme.key_windowBackgroundWhite);
        adaptiveRow.addView(adaptiveSwitch, LayoutHelper.createLinear(37, 20));
        adaptiveCard.addView(adaptiveRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        adaptiveRow.setOnClickListener(v -> {
            NexusProfileConfig.setAdaptiveButtonsEnabled(!NexusProfileConfig.isAdaptiveButtonsEnabled());
            syncControlsAndPreview(true);
        });

        // Palette swatches row
        LinearLayout paletteRow = new LinearLayout(context);
        paletteRow.setOrientation(LinearLayout.HORIZONTAL);
        paletteRow.setGravity(Gravity.CENTER_VERTICAL);
        paletteRow.setPadding(dp(16), dp(4), dp(16), dp(14));

        TextView paletteLabel = new TextView(context);
        paletteLabel.setText(LocaleController.getString(R.string.NexusProfileExtractedPalette));
        paletteLabel.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2));
        paletteLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        paletteRow.addView(paletteLabel, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        for (int i = 0; i < paletteDots.length; i++) {
            View dot = new View(context);
            paletteDots[i] = dot;
            paletteRow.addView(dot, LayoutHelper.createLinear(22, 22, i == 0 ? 0 : 8, 0, 0, 0));
        }
        adaptiveCard.addView(paletteRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        content.addView(adaptiveCard, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 14));

        // 7. Reset Button
        TextView resetButton = new TextView(context);
        resetButton.setText(LocaleController.getString(R.string.NexusProfileReset));
        resetButton.setTextColor(Theme.getColor(Theme.key_text_RedRegular));
        resetButton.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        resetButton.setTypeface(AndroidUtilities.bold());
        resetButton.setGravity(Gravity.CENTER);
        resetButton.setPadding(dp(16), dp(13), dp(16), dp(13));
        GradientDrawable resetBg = new GradientDrawable();
        resetBg.setCornerRadius(dp(14));
        resetBg.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        resetBg.setStroke(dp(1), ColorUtils.setAlphaComponent(Theme.getColor(Theme.key_text_RedRegular), 0x44));
        resetButton.setBackground(resetBg);
        resetButton.setOnClickListener(v -> performReset(context));
        content.addView(resetButton, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        loadCustomBitmapIfNeeded();
        syncControlsAndPreview(false);

        fragmentView = root;
        return fragmentView;
    }

    @Override
    public void onFragmentDestroy() {
        destroyed = true;
        if (previewCard != null) {
            previewCard.release();
        }
        if (cachedCustomBitmap != null && !cachedCustomBitmap.isRecycled()) {
            cachedCustomBitmap.recycle();
        }
        cachedCustomBitmap = null;
        super.onFragmentDestroy();
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQUEST_PICK_BACKDROP && resultCode == Activity.RESULT_OK && data != null) {
            Uri uri = data.getData();
            Context context = getParentActivity();
            if (uri != null && context != null) {
                Utilities.globalQueue.postRunnable(() -> {
                    Bitmap imported = NexusProfileConfig.importCustomBackdropImage(context, uri);
                    AndroidUtilities.runOnUIThread(() -> {
                        if (destroyed) {
                            if (imported != null && !imported.isRecycled()) {
                                imported.recycle();
                            }
                            return;
                        }
                        if (imported == null) {
                            Toast.makeText(context, LocaleController.getString(R.string.NexusProfileImageLoadError), Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (cachedCustomBitmap != null && cachedCustomBitmap != imported && !cachedCustomBitmap.isRecycled()) {
                            cachedCustomBitmap.recycle();
                        }
                        cachedCustomBitmap = imported;
                        syncControlsAndPreview(true);
                    });
                });
            }
        }
    }

    private void launchGalleryPicker() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("image/*");
            startActivityForResult(intent, REQUEST_PICK_BACKDROP);
        } catch (Throwable e) {
            Context context = getParentActivity();
            if (context != null) {
                Toast.makeText(context, LocaleController.getString(R.string.NexusProfileImageLoadError), Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void performReset(@NonNull Context context) {
        NexusProfileConfig.resetToDefaults();
        if (cachedCustomBitmap != null && !cachedCustomBitmap.isRecycled()) {
            cachedCustomBitmap.recycle();
        }
        cachedCustomBitmap = null;
        syncControlsAndPreview(true);
        try {
            BulletinFactory.of(this).createSimpleBulletin(
                    R.raw.ic_delete,
                    LocaleController.getString(R.string.NexusProfileResetDone)).show();
        } catch (Throwable ignored) {
            Toast.makeText(context, LocaleController.getString(R.string.NexusProfileResetDone), Toast.LENGTH_SHORT).show();
        }
    }

    private void loadCustomBitmapIfNeeded() {
        if (customBitmapLoading || !NexusProfileConfig.hasCustomBackdropFile()) {
            return;
        }
        customBitmapLoading = true;
        Utilities.globalQueue.postRunnable(() -> {
            Bitmap loaded = NexusProfileConfig.loadCustomBackdropBitmap();
            AndroidUtilities.runOnUIThread(() -> {
                customBitmapLoading = false;
                if (destroyed) {
                    if (loaded != null && !loaded.isRecycled()) {
                        loaded.recycle();
                    }
                    return;
                }
                cachedCustomBitmap = loaded;
                updatePreviewOnly();
            });
        });
    }

    private void syncControlsAndPreview(boolean animated) {
        boolean enabled = NexusProfileConfig.isCustomBackdropToggleOn();
        boolean adaptive = NexusProfileConfig.isAdaptiveButtonsEnabled();
        NexusProfileConfig.BackdropMode mode = NexusProfileConfig.getBackdropMode();

        if (enabledSwitch != null) {
            enabledSwitch.setChecked(enabled, animated);
        }
        if (adaptiveSwitch != null) {
            adaptiveSwitch.setChecked(adaptive, animated);
        }
        if (blurSeekBar != null) {
            int blur = NexusProfileConfig.getBlurRadius();
            blurSeekBar.setProgress(blur);
            blurValueView.setText(String.valueOf(blur));
        }
        if (dimSeekBar != null) {
            int dim = NexusProfileConfig.getDimAlpha();
            dimSeekBar.setProgress(dim);
            dimValueView.setText(dim + "%");
        }
        if (glassSeekBar != null) {
            int glass = NexusProfileConfig.getLiquidGlassStrength();
            glassSeekBar.setProgress(glass);
            glassValueView.setText(glass + "%");
        }
        for (PresetCardView card : presetCards) {
            card.setSelectedPreset(enabled && card.preset == mode);
        }

        updateAccentButtonAndSwatches();
        updatePreviewOnly();
    }

    private void updateAccentButtonAndSwatches() {
        int primary = NexusProfileConfig.getPrimaryColor();
        int secondary = NexusProfileConfig.getSecondaryColor();
        int accent = NexusProfileConfig.getAccentColor();
        int[] swatches = new int[]{primary, secondary, accent};

        for (int i = 0; i < paletteDots.length; i++) {
            if (paletteDots[i] != null) {
                GradientDrawable d = new GradientDrawable();
                d.setShape(GradientDrawable.OVAL);
                d.setColor(swatches[i]);
                d.setStroke(dp(1.5f), ColorUtils.setAlphaComponent(
                        Theme.getColor(Theme.key_windowBackgroundWhiteBlackText), 0x33));
                paletteDots[i].setBackground(d);
            }
        }

        if (pickImageButton != null) {
            int btnFill = NexusProfileConfig.isAdaptiveButtonsEnabled() && NexusProfileConfig.isCustomBackdropEnabled()
                    ? accent
                    : Theme.getColor(Theme.key_featuredStickers_addButton);
            int btnText = NexusPaletteExtractor.chooseReadableTextColor(btnFill, false);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(16));
            bg.setColor(btnFill);
            pickImageButton.setBackground(bg);
            if (pickImageText != null) {
                pickImageText.setTextColor(btnText);
            }
            if (pickImageIcon != null) {
                pickImageIcon.setColorFilter(new PorterDuffColorFilter(btnText, PorterDuff.Mode.SRC_IN));
            }
        }
    }

    private void updatePreviewOnly() {
        if (previewCard != null) {
            previewCard.refreshFromConfig(cachedCustomBitmap);
        }
    }

    private interface IntConsumer {
        void accept(int value);
    }

    private SeekBar addSliderRow(
            @NonNull Context context,
            @NonNull LinearLayout parent,
            @NonNull String title,
            @NonNull TextView valueView,
            int max,
            int initial,
            @NonNull IntConsumer onChange) {
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView label = new TextView(context);
        label.setText(title);
        label.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        header.addView(label, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        valueView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4));
        valueView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        valueView.setTypeface(AndroidUtilities.bold());
        header.addView(valueView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));

        parent.addView(header, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 6, 0, 2));

        SeekBar seekBar = new SeekBar(context);
        seekBar.setMax(max);
        seekBar.setProgress(initial);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) {
                    onChange.accept(progress);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
            }
        });
        parent.addView(seekBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 6));
        return seekBar;
    }

    private static LinearLayout createSectionCard(@NonNull Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        bg.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        card.setBackground(bg);
        return card;
    }

    private static TextView createHeaderLabel(@NonNull Context context, @NonNull String text) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueHeader));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        tv.setTypeface(AndroidUtilities.bold());
        return tv;
    }

    @NonNull
    private static String getPresetTitle(@NonNull NexusProfileConfig.BackdropMode preset) {
        switch (preset) {
            case PRESET_AURORA:
                return LocaleController.getString(R.string.NexusProfilePresetAurora);
            case PRESET_MIDNIGHT_GLASS:
                return LocaleController.getString(R.string.NexusProfilePresetMidnightGlass);
            case PRESET_SUNSET_SILK:
                return LocaleController.getString(R.string.NexusProfilePresetSunsetSilk);
            case PRESET_WINTER_FROST:
                return LocaleController.getString(R.string.NexusProfilePresetWinterFrost);
            case PRESET_CYBER_NEON:
                return LocaleController.getString(R.string.NexusProfilePresetCyberNeon);
            default:
                return "";
        }
    }

    /**
     * Horizontal carousel item rendering a miniature mesh-gradient preset with glass rim and title.
     */
    private static final class PresetCardView extends View {
        final NexusProfileConfig.BackdropMode preset;
        private final String label;
        private boolean selected;

        private final RectF bounds = new RectF();
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        PresetCardView(@NonNull Context context, @NonNull NexusProfileConfig.BackdropMode preset, @NonNull String label) {
            super(context);
            this.preset = preset;
            this.label = label;
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(dpf2(2.5f));
            textPaint.setTextSize(dp(11.5f));
            textPaint.setTypeface(AndroidUtilities.bold());
            textPaint.setTextAlign(Paint.Align.CENTER);
            setClipToOutline(true);
            setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(16));
                }
            });
        }

        void setSelectedPreset(boolean selected) {
            if (this.selected != selected) {
                this.selected = selected;
                invalidate();
            }
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            NexusProfileBackdropRenderer.drawPresetMesh(canvas, preset, w, h);

            bounds.set(dp(4), dp(4), w - dp(4), h - dp(4));
            NexusProfileBackdropRenderer.drawLiquidGlassSheen(
                    canvas, bounds, dp(13), dp(13), 0.7f,
                    75, preset.defaultAccent, true, preset.defaultLight);

            // Bottom subtle scrim for preset title readability
            scrimPaint.setColor(preset.defaultLight ? 0x55FFFFFF : 0x66000000);
            canvas.drawRect(0, h - dp(30), w, h, scrimPaint);

            textPaint.setColor(preset.defaultLight ? NexusPaletteExtractor.TEXT_DARK : NexusPaletteExtractor.TEXT_LIGHT);
            String ellipsized = TextUtils.ellipsize(label, new android.text.TextPaint(textPaint), w - dp(12), TextUtils.TruncateAt.END).toString();
            canvas.drawText(ellipsized, w * 0.5f, h - dp(11), textPaint);

            if (selected) {
                borderPaint.setColor(preset.defaultAccent);
                float half = borderPaint.getStrokeWidth() * 0.5f;
                bounds.set(half, half, w - half, h - half);
                canvas.drawRoundRect(bounds, dp(16), dp(16), borderPaint);
            }
        }
    }

    /**
     * Live Profile Preview: displays the user's avatar, name, 4 Liquid Glass action buttons,
     * and a mini "Bio" glass card directly over the live {@link ProfileBackdrop}.
     */
    private final class ProfilePreviewCard extends FrameLayout {

        private final ProfileBackdrop previewBackdrop = new ProfileBackdrop();
        private final BackupImageView avatarView;
        private final TextView nameView;
        private final TextView statusView;

        private final RectF[] buttonRects = new RectF[]{new RectF(), new RectF(), new RectF(), new RectF()};
        private final RectF bioRect = new RectF();
        private final Drawable[] actionIcons = new Drawable[4];
        private final String[] actionLabels = new String[4];

        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint subTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fallbackBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fallbackCardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        @Nullable
        private Bitmap lastCustomSource;
        private NexusPaletteExtractor.PaletteResult palette = NexusPaletteExtractor.defaultResult();
        private boolean customEnabled;

        ProfilePreviewCard(@NonNull Context context) {
            super(context);
            setWillNotDraw(false);
            setClipToOutline(true);
            setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(24));
                }
            });

            avatarView = new BackupImageView(context);
            avatarView.setRoundRadius(dp(30));
            TLRPC.User user = getUserConfig().getCurrentUser();
            AvatarDrawable avatarDrawable = new AvatarDrawable();
            if (user != null) {
                avatarDrawable.setInfo(user);
                avatarView.setForUserOrChat(user, avatarDrawable);
            } else {
                avatarDrawable.setInfo(0, "N", "");
                avatarView.setImageDrawable(avatarDrawable);
            }
            addView(avatarView, LayoutHelper.createFrame(60, 60, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, 16, 0, 0));

            nameView = new TextView(context);
            nameView.setText(user != null ? UserObject.getUserName(user) : LocaleController.getString(R.string.NexusProfilePreviewDefaultName));
            nameView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
            nameView.setTypeface(AndroidUtilities.bold());
            nameView.setSingleLine(true);
            nameView.setEllipsize(TextUtils.TruncateAt.END);
            nameView.setGravity(Gravity.CENTER_HORIZONTAL);
            addView(nameView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP, 20, 82, 20, 0));

            statusView = new TextView(context);
            String username = user != null ? UserObject.getPublicUsername(user) : null;
            statusView.setText(!TextUtils.isEmpty(username) ? "@" + username : LocaleController.getString(R.string.NexusProfilePreviewOnline));
            statusView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            statusView.setSingleLine(true);
            statusView.setGravity(Gravity.CENTER_HORIZONTAL);
            addView(statusView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP, 20, 105, 20, 0));

            int[] iconRes = new int[]{
                    R.drawable.msg_addphoto,
                    R.drawable.msg_edit,
                    R.drawable.msg_share,
                    R.drawable.msg_settings
            };
            actionLabels[0] = LocaleController.getString(R.string.NexusProfilePreviewActionPhoto);
            actionLabels[1] = LocaleController.getString(R.string.NexusProfilePreviewActionBio);
            actionLabels[2] = LocaleController.getString(R.string.NexusProfilePreviewActionShare);
            actionLabels[3] = LocaleController.getString(R.string.NexusProfilePreviewActionSettings);
            for (int i = 0; i < 4; i++) {
                Drawable d = ContextCompat.getDrawable(context, iconRes[i]);
                actionIcons[i] = d != null ? d.mutate() : null;
            }

            textPaint.setTextSize(dp(11.5f));
            textPaint.setTypeface(AndroidUtilities.bold());
            textPaint.setTextAlign(Paint.Align.CENTER);

            subTextPaint.setTextSize(dp(12f));
        }

        void release() {
            previewBackdrop.release();
        }

        void refreshFromConfig(@Nullable Bitmap customSource) {
            this.lastCustomSource = customSource;
            this.customEnabled = NexusProfileConfig.isCustomBackdropEnabled();
            this.palette = NexusProfileConfig.getCachedPalette();

            int titleColor = customEnabled ? palette.onGlassTextColor : Theme.getColor(Theme.key_windowBackgroundWhiteBlackText);
            int subColor = customEnabled ? palette.onGlassSubtextColor : Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2);
            nameView.setTextColor(titleColor);
            statusView.setTextColor(subColor);

            updateBackdropBitmap();
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            updateBackdropBitmap();
        }

        private void updateBackdropBitmap() {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            if (!customEnabled) {
                previewBackdrop.clearNexusCustom();
                return;
            }
            NexusProfileConfig.BackdropMode mode = NexusProfileConfig.getBackdropMode();
            int blur = NexusProfileConfig.getBlurRadius();
            int dim = NexusProfileConfig.getDimAlpha();
            int glass = NexusProfileConfig.getLiquidGlassStrength();
            int accent = NexusProfileConfig.getAccentColor();
            boolean adaptive = NexusProfileConfig.isAdaptiveButtonsEnabled();
            boolean effectiveLight = NexusProfileConfig.isEffectiveLightBackdrop();
            long version = NexusProfileConfig.getConfigVersion();

            if (mode == NexusProfileConfig.BackdropMode.CUSTOM_IMAGE && lastCustomSource != null && !lastCustomSource.isRecycled()) {
                previewBackdrop.setCustomImage(
                        lastCustomSource, w, h, blur, dim, glass, accent, adaptive, effectiveLight, version, this::invalidate);
            } else {
                NexusProfileConfig.BackdropMode effectiveMode = mode.isPreset()
                        ? mode
                        : NexusProfileConfig.BackdropMode.PRESET_AURORA;
                previewBackdrop.setNexusPreset(
                        effectiveMode, w, h, blur, dim, glass, accent, adaptive, effectiveLight, version, this::invalidate);
            }
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }

            if (customEnabled && previewBackdrop.isReady()) {
                previewBackdrop.draw(canvas, 1f);
            } else {
                fallbackBgPaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
                canvas.drawRect(0, 0, w, h, fallbackBgPaint);
            }

            // 4 Liquid Glass action buttons
            float sidePad = dp(14);
            float gap = dp(8);
            float btnTop = dp(132);
            float btnHeight = dp(54);
            float btnWidth = (w - sidePad * 2f - gap * 3f) / 4f;
            float btnRadius = dp(14);

            int iconAndTextColor = customEnabled
                    ? palette.onGlassTextColor
                    : Theme.getColor(Theme.key_windowBackgroundWhiteBlackText);
            textPaint.setColor(iconAndTextColor);

            for (int i = 0; i < 4; i++) {
                float left = sidePad + i * (btnWidth + gap);
                buttonRects[i].set(left, btnTop, left + btnWidth, btnTop + btnHeight);
                if (customEnabled && previewBackdrop.isReady()) {
                    previewBackdrop.drawSection(canvas, buttonRects[i], btnRadius, btnRadius, 1f, 0f, 0f);
                } else {
                    fallbackCardPaint.setColor(Theme.getColor(Theme.key_windowBackgroundGray));
                    canvas.drawRoundRect(buttonRects[i], btnRadius, btnRadius, fallbackCardPaint);
                }

                Drawable icon = actionIcons[i];
                if (icon != null) {
                    int iconSize = dp(20);
                    int cx = Math.round(buttonRects[i].centerX());
                    int top = Math.round(buttonRects[i].top + dp(9));
                    icon.setColorFilter(new PorterDuffColorFilter(iconAndTextColor, PorterDuff.Mode.SRC_IN));
                    icon.setBounds(cx - iconSize / 2, top, cx + iconSize / 2, top + iconSize);
                    icon.draw(canvas);
                }
                canvas.drawText(actionLabels[i], buttonRects[i].centerX(), buttonRects[i].bottom - dp(9), textPaint);
            }

            // Mini "Bio / About" Liquid Glass card
            float bioTop = btnTop + btnHeight + dp(12);
            bioRect.set(sidePad, bioTop, w - sidePad, h - dp(14));
            float bioRadius = dp(16);
            if (customEnabled && previewBackdrop.isReady()) {
                previewBackdrop.drawSection(canvas, bioRect, bioRadius, bioRadius, 1f, 0f, 0f);
            } else {
                fallbackCardPaint.setColor(Theme.getColor(Theme.key_windowBackgroundGray));
                canvas.drawRoundRect(bioRect, bioRadius, bioRadius, fallbackCardPaint);
            }

            subTextPaint.setTextAlign(Paint.Align.LEFT);
            subTextPaint.setTypeface(AndroidUtilities.bold());
            subTextPaint.setTextSize(dp(12));
            subTextPaint.setColor(customEnabled ? palette.onGlassSubtextColor : Theme.getColor(Theme.key_windowBackgroundWhiteBlueHeader));
            canvas.drawText(LocaleController.getString(R.string.NexusProfilePreviewAboutTitle),
                    bioRect.left + dp(14), bioRect.top + dp(20), subTextPaint);

            subTextPaint.setTypeface(null);
            subTextPaint.setTextSize(dp(12.5f));
            subTextPaint.setColor(iconAndTextColor);
            String bioText = TextUtils.ellipsize(
                    LocaleController.getString(R.string.NexusProfilePreviewAboutText),
                    new android.text.TextPaint(subTextPaint),
                    bioRect.width() - dp(28),
                    TextUtils.TruncateAt.END).toString();
            canvas.drawText(bioText, bioRect.left + dp(14), bioRect.top + dp(40), subTextPaint);
        }
    }
}
