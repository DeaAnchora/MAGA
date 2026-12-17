package io.maga.hyperos.toolbox;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.util.*;

/** Owned by a single attached liquid-glass card, independent of system night mode. */
final class ToolboxContrast {
    private final List<Runnable> undo = new ArrayList<>();
    private final Set<View> visited = Collections.newSetFromMap(new IdentityHashMap<>());

    private static boolean lightNeutral(int c) {
        int r = Color.red(c), g = Color.green(c), b = Color.blue(c);
        return Math.min(r, Math.min(g, b)) >= 140 && Math.abs(r - g) <= 8 && Math.abs(r - b) <= 8;
    }

    void adapt(ViewGroup root) {
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (visited.add(child)) {
                if (child.getBackground() != null) soften(child, child.getBackground());
                if (child instanceof TextView text) polish(text);
            }
            if (child instanceof ViewGroup group) adapt(group);
        }
    }

    private void soften(View v, Drawable bg) {
        String id = ToolboxThemeHooks.entry(v);
        if (id.equals("performance_panel_view") || id.equals("iv_game_toolbox_title_dual_bg")
                || id.equals("iv_game_toolbox_title_single_bg")) {
            int alpha = bg.getAlpha();
            Drawable own = bg.mutate();
            own.setAlpha(48);
            undo.add(() -> own.setAlpha(alpha));
        } else if (id.equals("game_toolbox_function_dual_bg") && v.getBackgroundTintList() == null
                && bg instanceof GradientDrawable tile) {
            ColorStateList fill = tile.getColor();
            if (fill == null || fill.isStateful() || fill.getDefaultColor() != 0x14FFFFFF) return;
            ColorStateList next = ColorStateList.valueOf(0x1EFFFFFF);
            tile.mutate();
            tile.setColor(next);
            undo.add(() -> { if (tile.getColor() == next) tile.setColor(fill); });
        }
    }

    private void polish(TextView t) {
        float radius = t.getShadowRadius();
        if (radius == 0f && lightNeutral(t.getCurrentTextColor())) {
            float dx = t.getShadowDx(), dy = t.getShadowDy();
            int color = t.getShadowColor();
            t.setShadowLayer(4.5f, 0f, 1.2f, 0x66000000);
            undo.add(() -> t.setShadowLayer(radius, dx, dy, color));
        }

        ColorStateList old = t.getTextColors();
        int c = old.getDefaultColor(), alpha = Color.alpha(c);
        if (!old.isStateful() && lightNeutral(c) && alpha >= 96 && alpha < 204) {
            ColorStateList next = ColorStateList.valueOf(alpha < 160 ? 0xCCFFFFFF : 0xE6FFFFFF);
            t.setTextColor(next);
            undo.add(() -> { if (t.getTextColors() == next) t.setTextColor(old); });
        }
    }

    void restore() {
        for (Runnable action : undo) {
            try { action.run(); }
            catch (RuntimeException e) { android.util.Log.w("MAGA/toolbox", "restore", e); }
        }
        undo.clear();
        visited.clear();
    }
}
