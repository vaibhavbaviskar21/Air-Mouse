package org.jadoo.airmouse;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Mono {
    static final int INSET = 24;
    static final int GAP = 12;
    static final int TARGET = 48;
    static final int RADIUS = 12;
    private static final Typeface REGULAR = Typeface.create("sans-serif", Typeface.NORMAL);
    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    final Context context;
    final boolean dark;
    final int background;
    final int surface;
    final int elevated;
    final int text;
    final int muted;
    final int line;

    Mono(Context context, String appearance) {
        this.context = context;
        int night = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        dark = appearance.equals("Dark") || (appearance.equals("System") && night == Configuration.UI_MODE_NIGHT_YES);
        background = dark ? 0xff121212 : 0xfff7f7f5;
        surface = dark ? 0xff1a1a1a : 0xffefefec;
        elevated = dark ? 0xff252525 : 0xffe8e8e4;
        text = dark ? 0xffffffff : 0xff181818;
        muted = dark ? 0xff9b9b9b : 0xff595956;
        line = dark ? 0xff373737 : 0xffdededa;
    }

    int dp(float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    LinearLayout column() {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    LinearLayout row() {
        LinearLayout view = new LinearLayout(context);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    TextView label(String label, float size, boolean emphasis) {
        TextView view = new TextView(context);
        view.setText(label);
        view.setTextColor(emphasis ? text : muted);
        view.setTextSize(size);
        view.setTypeface(emphasis ? MEDIUM : REGULAR);
        view.setIncludeFontPadding(false);
        return view;
    }

    Button button(String label, boolean prominent, Runnable action) {
        Button button = new Button(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(14);
        button.setTypeface(MEDIUM);
        button.setLetterSpacing(0);
        button.setTextColor(prominent ? background : text);
        button.setMinHeight(dp(TARGET));
        button.setMinimumWidth(0);
        button.setMinWidth(0);
        button.setPadding(dp(GAP), dp(8), dp(GAP), dp(8));
        button.setStateListAnimator(null);
        button.setBackground(actionBackground(prominent));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    RippleDrawable actionBackground(boolean prominent) {
        return new RippleDrawable(ColorStateList.valueOf(dark ? 0x22ffffff : 0x22000000),
                shape(prominent ? text : surface, prominent ? text : line, RADIUS), null);
    }

    RippleDrawable flatAction() {
        return new RippleDrawable(ColorStateList.valueOf(dark ? 0x22ffffff : 0x22000000), null,
                shape(0xffffffff, 0xffffffff, 24));
    }

    ImageButton iconButton(int drawable, String label, Runnable action) {
        ImageButton view = new ImageButton(context);
        view.setImageResource(drawable);
        view.setColorFilter(text);
        view.setScaleType(ImageView.ScaleType.CENTER);
        view.setBackground(flatAction());
        view.setContentDescription(label);
        view.setTooltipText(label);
        view.setOnClickListener(button -> action.run());
        return view;
    }

    ImageView image(int drawable) {
        ImageView view = new ImageView(context);
        view.setImageResource(drawable);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    GradientDrawable shape(int fill, int stroke, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(radius));
        drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    void space(LinearLayout target, int height) {
        target.addView(new View(context), new LinearLayout.LayoutParams(1, dp(height)));
    }

    void divider(LinearLayout target) {
        View lineView = new View(context);
        lineView.setBackgroundColor(line);
        target.addView(lineView, new LinearLayout.LayoutParams(-1, dp(1)));
    }

    FrameLayout reticle() {
        FrameLayout view = new FrameLayout(context);
        reticleLayer(view, R.drawable.mono_reticle_outer, 116, surface);
        reticleLayer(view, R.drawable.mono_reticle_middle, 80, elevated);
        reticleLayer(view, R.drawable.mono_reticle_inner, 38, line);
        reticleLayer(view, R.drawable.mono_reticle_dot, 10, text);
        return view;
    }

    private void reticleLayer(FrameLayout view, int drawable, int dpSize, int lightColor) {
        ImageView layer = image(drawable);
        if (!dark) layer.setColorFilter(lightColor);
        int size = dp(dpSize);
        view.addView(layer, new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
    }
}
