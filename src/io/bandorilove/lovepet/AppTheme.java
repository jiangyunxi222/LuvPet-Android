package io.bandorilove.lovepet;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.function.IntConsumer;

final class AppTheme {
    private static JSONArray themes;
    final int accent;
    final int ink;
    final int muted;
    final int line;
    final int surface;
    final int wash;
    final int tint;
    private final float density;

    static synchronized JSONArray definitions(Context context) {
        if (themes != null) return themes;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                context.getResources().openRawResource(R.raw.app_themes), StandardCharsets.UTF_8))) {
            StringBuilder json = new StringBuilder();
            for (String line; (line = reader.readLine()) != null;) json.append(line);
            themes = new JSONArray(json.toString());
        } catch (IOException | JSONException error) {
            throw new IllegalStateException("Cannot read the bundled app themes", error);
        }
        return themes;
    }

    AppTheme(Context context) {
        density = context.getResources().getDisplayMetrics().density;
        JSONArray all = definitions(context);
        String current = DesktopState.read(context, "theme");
        JSONArray theme = all.optJSONArray(0);
        for (int i = 0; i < all.length(); i++) {
            JSONArray candidate = all.optJSONArray(i);
            if (candidate.optString(0).equals(current)) {
                theme = candidate;
                break;
            }
        }
        accent = Color.parseColor(theme.optString(2));
        tint = Color.parseColor(theme.optString(3));
        ink = mix(accent, .35, 0xff302936);
        muted = mix(accent, .45, 0xff69626d);
        line = mix(accent, .16, 0xfff6f4f7);
        surface = mix(tint, .22, Color.WHITE);
        wash = mix(tint, .44, Color.WHITE);
    }

    int dp(int size) { return Math.round(size * density); }

    GradientDrawable rounded(int fill, int border, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setStroke(Math.max(1, dp(1)), border);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    void button(Button button, boolean primary) {
        int fill = primary ? accent : surface;
        button.setTextColor(primary ? Color.WHITE : ink);
        button.setTextSize(14);
        button.setAllCaps(false);
        button.setMinHeight(dp(44));
        button.setStateListAnimator(null);
        button.setBackgroundTintList(null);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22000000),
                rounded(fill, primary ? accent : line, 24), null));
    }

    void showPrompt(Activity activity, CharSequence title, CharSequence message,
            CharSequence[] actions, int primary, IntConsumer selected) {
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setTitle(title);
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(16), dp(18), dp(18));
        card.setBackground(rounded(surface, line, 26));
        LinearLayout heading = new LinearLayout(activity);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(activity);
        icon.setImageResource(R.drawable.pet_icon);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(28), dp(28));
        iconSize.setMarginEnd(dp(8));
        heading.addView(icon, iconSize);
        TextView name = new TextView(activity);
        name.setText(title);
        name.setTextColor(ink);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setTextSize(22);
        name.setAccessibilityHeading(true);
        heading.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(heading);
        if (message != null) {
            TextView detail = new TextView(activity);
            detail.setText(message);
            detail.setTextColor(muted);
            detail.setTextSize(15);
            detail.setLineSpacing(0, 1.25f);
            LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(-1, -2);
            space.topMargin = dp(13);
            card.addView(detail, space);
        }
        for (int i = 0; i < actions.length; i++) {
            int choice = i;
            Button action = new Button(activity);
            action.setText(actions[i]);
            button(action, i == primary);
            LinearLayout.LayoutParams row = new LinearLayout.LayoutParams(-1, -2);
            row.topMargin = dp(i == 0 ? 16 : 8);
            card.addView(action, row);
            action.setOnClickListener(view -> {
                dialog.dismiss();
                selected.accept(choice);
            });
        }
        ScrollView content = new ScrollView(activity);
        content.addView(card);
        dialog.setContentView(content);
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(.33f);
        dialog.show();
        int width = activity.getWindowManager().getCurrentWindowMetrics().getBounds().width();
        window.setLayout(Math.min(width - dp(32), dp(436)), WindowManager.LayoutParams.WRAP_CONTENT);
    }

    private static int mix(int first, double weight, int second) {
        return Color.rgb(
                mixChannel(Color.red(first), weight, Color.red(second)),
                mixChannel(Color.green(first), weight, Color.green(second)),
                mixChannel(Color.blue(first), weight, Color.blue(second)));
    }

    private static int mixChannel(int first, double weight, int second) {
        return (int) Math.round(first * weight + second * (1 - weight));
    }
}
