package com.example.openradiofm.utils;

import android.content.Context;
import com.example.openradiofm.R;

public class PtyManager {

    /**
     * Returns localized PTY label for display.
     * @param context Android context for string resources
     * @param pty PTY code (0-31)
     */
    public static String getPtyLabel(Context context, int pty) {
        // US stations send the North American (RBDS) program types: 5 is Rock there,
        // not Education as in the European RDS list, so this build always reads them as RBDS.
        if (pty >= 0 && pty < RBDS_NAMES.length && RBDS_NAMES[pty] != null) return RBDS_NAMES[pty];
        return "";
    }

    /** North American RBDS program types (NRSC-4-B), indexed by code 0-31. */
    static final String[] RBDS_NAMES = {
            "No PTY", "News", "Information", "Sports", "Talk", "Rock", "Classic Rock", "Adult Hits",
            "Soft Rock", "Top 40", "Country", "Oldies", "Soft", "Nostalgia", "Jazz", "Classical",
            "R&B", "Soft R&B", "Language", "Religious Music", "Religious Talk", "Personality", "Public", "College",
            "Spanish Talk", "Spanish Music", "Hip Hop", null, null, "Weather", "Emergency Test", "Emergency"
    };

    /**
     * V18.6.4: Helper robusto para procesar saltos de PTY que vienen como "PTY 10", "10" o texto puro.
     */
    public static String getPtyDisplayLabel(Context context, String pty) {
        if (pty == null || pty.isEmpty()) {
            return context.getString(R.string.pty_none);
        }

        // 1. Intentar extraer números (ej: "PTY 10" -> "10")
        String ptyDigits = pty.replaceAll("[^0-9]", "").trim();
        if (!ptyDigits.isEmpty()) {
            try {
                int code = Integer.parseInt(ptyDigits);
                if (code >= 0 && code <= 31) {
                    return getPtyLabel(context, code);
                }
            } catch (NumberFormatException e) {
                // Ignorar y tratar como texto normal
            }
        }

        // 2. Si no hay números o falló el parseo, devolver el texto original (ej: "Pop Music")
        return pty;
    }

}

