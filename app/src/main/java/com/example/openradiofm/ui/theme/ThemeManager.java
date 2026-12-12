package com.example.openradiofm.ui.theme;

import android.app.Activity;
import android.content.SharedPreferences;
import android.view.View;

import androidx.core.content.ContextCompat;

import com.example.openradiofm.R;

/**
 * V16.2: Sistema de Skins para OpenRadioFM.
 *
 * Gestiona la persistencia, el drawable actual y la aplicación visual
 * del skin a todas las vistas de la interfaz.
 */
public class ThemeManager {

    private static final String PREFS_NAME = "ThemePrefs";
    private static final String KEY_SKIN = "selected_skin";

    // Skins disponibles
    public enum Skin {
        NIGHT_MODE("Night Mode", "#2A2A2A"),
        DAY_MODE("Day Mode", "#FFFFFF"),
        CLASSIC("Classic", "#B0B0B0"),
        ORANGE("Orange", "#FF8C00"),
        BLUE("Blue", "#00A8FF"),
        GREEN("Green", "#00D68F"),
        PURPLE("Purple", "#A855F7"),
        RED("Red", "#FF4444"),
        YELLOW("Yellow", "#FFD700"),
        CYAN("Cyan", "#00CED1"),
        PINK("Pink", "#FF69B4"),
        CLEAR("Clear", "#FFFFFF"),
        WHITE("White", "#FFFFFF");

        public final String displayName;
        public final String colorHex;

        Skin(String displayName, String colorHex) {
            this.displayName = displayName;
            this.colorHex = colorHex;
        }
    }

    private final SharedPreferences prefs;
    private final Activity mActivity;
    private SharedPreferences mLayoutPrefs;
    private Skin mCurrentSkin = Skin.CLASSIC;

    public ThemeManager(android.content.Context context) {
        this.prefs = context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE);
        this.mActivity = (context instanceof Activity) ? (Activity) context : null;
        this.mLayoutPrefs = null; // Se establece con setLayoutPrefs()
    }

    /** V16.2: Establece las SharedPreferences del layout (las mismas que usa MainActivity). */
    public void setLayoutPrefs(SharedPreferences layoutPrefs) {
        this.mLayoutPrefs = layoutPrefs;
    }

    // ==================== Persistencia ====================

    public Skin getCurrentSkin() {
        String skinName = prefs.getString(KEY_SKIN, Skin.CLASSIC.name());
        try {
            Skin parsed = Skin.valueOf(skinName);
            // CLEAR desactivado por ahora: evitar activación accidental
            if (parsed == Skin.CLEAR) return Skin.CLASSIC;
            // Dev kill-switch: permitir desactivar Day Mode por si no queda bien.
            if (parsed == Skin.DAY_MODE) {
                try {
                    if (mLayoutPrefs != null && !mLayoutPrefs.getBoolean("pref_dev_day_mode_enabled", true)) {
                        return Skin.CLASSIC;
                    }
                } catch (Exception ignored) {}
            }
            return parsed;
        } catch (IllegalArgumentException e) {
            return Skin.CLASSIC;
        }
    }

    public void setSkin(Skin skin) {
        prefs.edit().putString(KEY_SKIN, skin.name()).apply();
    }

    public Skin cycleSkin() {
        Skin current = getCurrentSkin();
        Skin[] all = Skin.values();
        int nextIndex = (current.ordinal() + 1) % all.length;
        Skin next = all[nextIndex];
        // CLEAR desactivado por ahora: saltarlo en el ciclo
        int guard = 0;
        while (next == Skin.CLEAR && guard++ < all.length) {
            nextIndex = (nextIndex + 1) % all.length;
            next = all[nextIndex];
        }
        // Dev kill-switch: si Day Mode desactivado, saltarlo también.
        guard = 0;
        while (next == Skin.DAY_MODE && mLayoutPrefs != null
                && !mLayoutPrefs.getBoolean("pref_dev_day_mode_enabled", true)
                && guard++ < all.length) {
            nextIndex = (nextIndex + 1) % all.length;
            next = all[nextIndex];
        }
        setSkin(next);
        return next;
    }

    public int getAccentColor() {
        return android.graphics.Color.parseColor(getCurrentSkin().colorHex);
    }

    // ==================== Skin activo en memoria ====================

    /** Devuelve el skin actualmente aplicado (en memoria). */
    public Skin getActiveSkin() {
        return mCurrentSkin;
    }

    // ==================== Drawable del Skin ====================

    /**
     * Devuelve el drawable resource ID correspondiente al skin activo.
     */
    public int getSkinDrawableId() {
        if (mCurrentSkin == null)
            return R.drawable.bg_glass_card_premium;
        switch (mCurrentSkin) {
            case NIGHT_MODE:
                return R.drawable.bg_glass_card_night;
            case DAY_MODE:
                return R.drawable.bg_glass_card_day;
            case ORANGE:
                return R.drawable.bg_glass_card_orange;
            case BLUE:
                return R.drawable.bg_glass_card_blue;
            case GREEN:
                return R.drawable.bg_glass_card_green;
            case PURPLE:
                return R.drawable.bg_glass_card_purple;
            case RED:
                return R.drawable.bg_glass_card_red;
            case YELLOW:
                return R.drawable.bg_glass_card_yellow;
            case CYAN:
                return R.drawable.bg_glass_card_cyan;
            case PINK:
                return R.drawable.bg_glass_card_pink;
            case CLEAR:
                return R.drawable.bg_glass_card_clear;
            case WHITE:
                return R.drawable.bg_glass_card_white;
            case CLASSIC:
            default:
                return R.drawable.bg_glass_card_classic;
        }
    }

    // ==================== Aplicación Visual del Skin ====================

    /**
     * V16.2: Aplica el skin seleccionado a todos los elementos de la interfaz.
     * Migrado desde MainActivity.applySkin().
     */
    public void applySkin(Skin skin) {
        if (mActivity == null) return;
        // CLEAR desactivado por ahora: tratar como CLASSIC
        if (skin == Skin.CLEAR) skin = Skin.CLASSIC;
        if (this.mCurrentSkin == skin) {
            // V2.5: Ahora que NightModeManager usa guardu de estado en sus tintes, 
            // ya no es necesario forzar el refresco del skin completo cada polling.
            return;
        }

        this.mCurrentSkin = skin;
        int drawableId = getSkinDrawableId();
        
        // Modo claro (skin CLEAR): además del glass-card, forzamos el fondo real de la ventana
        // para que la UI no quede sobre negro por el theme base.
        try {
            int bgColor;
            if (skin == Skin.CLEAR) {
                bgColor = android.graphics.Color.WHITE;
            } else if (skin == Skin.DAY_MODE) {
                // Modo Día: beige suave (@color/day_mode_background)
                bgColor = ContextCompat.getColor(mActivity, R.color.day_mode_background);
            } else {
                bgColor = mActivity.getResources().getColor(R.color.black_background, null);
            }
            mActivity.getWindow().getDecorView().setBackgroundColor(bgColor);
        } catch (Exception ignored) {}

        // V20.4: Unified skin application for all layouts (V2, V3, Simple)
        // This ensures all boxes (Frequency, RDS, etc.) match the favorite boxes' transparency.
        int[] viewIds = {
                R.id.boxFrequency, R.id.boxIconsTopLayout2, 
                R.id.btnSeekUp, R.id.btnSeekDown,
                R.id.btnFavPrev, R.id.btnFavNext,
                R.id.tvRdsName, R.id.tvRdsInfo,
                R.id.btnBand, R.id.btnAutoScan, R.id.boxAutoScan,
                R.id.boxLogo,
                R.id.btnLocDx, R.id.btnRecent, R.id.btnMute, R.id.btnSettings, R.id.btnGps,
                R.id.btnExtra1, R.id.btnExtra2, R.id.btnPowerOff, R.id.tuneDial
        };

        // Comportamiento V2 normal: aplica el skin entero a todos los views.
        // Layout 2: el cristal del autoscan va en boxAutoScan; el icono (btnAutoScan) no debe llevar el drawable
        // para que la animación de giro no rote el recuadro.
        for (int id : viewIds) {
            if (id == R.id.boxAutoScan) {
                View box = mActivity.findViewById(R.id.boxAutoScan);
                if (box != null) continue;
            }
            if (id == R.id.btnLocDx) {
                // Personal build: inside the scan card it has no glass of its own.
                View loc = mActivity.findViewById(R.id.btnLocDx);
                View box = mActivity.findViewById(R.id.boxAutoScan);
                if (loc != null && box instanceof android.view.ViewGroup && isInside(loc, box)) continue;
            }
            View v;
            if (id == R.id.btnAutoScan) {
                View box = mActivity.findViewById(R.id.boxAutoScan);
                v = box != null ? box : mActivity.findViewById(R.id.btnAutoScan);
            } else {
                v = mActivity.findViewById(id);
            }
            if (v != null) {
                int pL = v.getPaddingLeft();
                int pT = v.getPaddingTop();
                int pR = v.getPaddingRight();
                int pB = v.getPaddingBottom();
                v.setBackgroundResource(drawableId);
                v.setPadding(pL, pT, pR, pB);
            }
        }

        // Aplicar a Presets P1-P18 (el layout activo define cuántos existen realmente)
        for (int i = 1; i <= 18; i++) {
            int id = mActivity.getResources().getIdentifier("cardP" + i, "id", mActivity.getPackageName());
            View v = mActivity.findViewById(id);
            if (v != null) {
                v.setBackgroundResource(drawableId);
            }
        }

    }

    /** Personal build: [child] sits somewhere inside [parent]. */
    private static boolean isInside(View child, View parent) {
        for (android.view.ViewParent p = child.getParent(); p != null; p = p.getParent()) {
            if (p == parent) return true;
        }
        return false;
    }
}
