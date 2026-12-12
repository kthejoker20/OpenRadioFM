package com.example.openradiofm.ui.main;

import android.content.pm.PackageManager;
import android.util.Log;

import com.example.openradiofm.R;
import com.example.openradiofm.data.source.K706Engine;

/**
 * Rutas de entrada: {@code onNewIntent} (widget / hijacker K706) y resultados de permisos
 * (Fase 5 refactor 5.2.0.MCU).
 */
public final class IntentRouter {

    /** Import/export favoritos (almacenamiento). */
    public static final int REQ_STORAGE_IMPORT_EXPORT = 1001;
    /** Silenciar FM en llamadas (K706): {@link android.Manifest.permission#READ_PHONE_STATE} */
    public static final int REQ_READ_PHONE_STATE_K706 = 1003;

    private IntentRouter() {}

    static void dispatchNewIntent(MainActivity a, android.content.Intent intent) {
        if (intent == null) return;
        handleLauncherMainEntry(a, intent);
        handleK706McuReassertFromHijacker(a, intent);
    }

    /**
     * K706: el botón RADIO del launcher a menudo relanza MAIN/LAUNCHER sin extras.
     * Usamos esto como señal para “despertar” el widget OEM.
     */
    private static void handleLauncherMainEntry(MainActivity a, android.content.Intent intent) {
        try {
            if (intent == null) return;
            if (!android.content.Intent.ACTION_MAIN.equals(intent.getAction())) return;
            java.util.Set<String> cats = intent.getCategories();
            if (cats == null || !cats.contains(android.content.Intent.CATEGORY_LAUNCHER)) return;
            a.handleLauncherRadioEntry();
        } catch (Exception ignored) {}
    }

    /**
     * La radio OEM registra su propio {@code IMcuListener}; al volver con HiHack hay que volver a
     * pedir telemetría MCU (RDS 0xB6/B7/…) para OpenRadioFM.
     */
    private static void handleK706McuReassertFromHijacker(MainActivity a, android.content.Intent intent) {
        if (intent == null || a.mMode != MainActivity.FmMode.FM_K706) return;
        if (!intent.getBooleanExtra(
                com.example.openradiofm.services.FactoryRadioHijackerService.EXTRA_FROM_HIJACKER, false)) {
            return;
        }
        intent.removeExtra(com.example.openradiofm.services.FactoryRadioHijackerService.EXTRA_FROM_HIJACKER);
        scheduleK706McuListenerReassertAfterOem(a, "from_hijacker_warm", 400L);
    }

    static void scheduleK706McuListenerReassertAfterOem(MainActivity a, String reason, long delayMs) {
        a.mMainHandler.postDelayed(() -> {
            if (a.isFinishing() || a.isDestroyed()) return;
            if (a.mMode != MainActivity.FmMode.FM_K706 || !(a.mEngine instanceof K706Engine)) return;
            try {
                ((K706Engine) a.mEngine).reassertMcuTelemetryListener();
                Log.i(MainActivity.TAG, "K706: reassert MCU listener (" + reason + ")");
            } catch (Exception e) {
                Log.w(MainActivity.TAG, "K706: reassert MCU listener falló (" + reason + ")", e);
            }
        }, delayMs);
    }

    static void dispatchPermissionsResult(MainActivity a, int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_STORAGE_IMPORT_EXPORT) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                a.showToast(a.getString(R.string.toast_permissions_granted));
                if (a.mDialogManager != null) {
                    a.mDialogManager.showSaveLoadFavoritesDialog();
                }
            } else {
                a.showToast(a.getString(R.string.toast_storage_permission_needed));
            }
        } else if (requestCode == REQ_READ_PHONE_STATE_K706) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                if (a.mEngine instanceof K706Engine) {
                    ((K706Engine) a.mEngine).registerPhoneStateListenerIfPermitted();
                }
                a.showToast(a.getString(R.string.toast_phone_mute_on_call));
            } else {
                a.showToast(a.getString(R.string.toast_phone_no_permission_fm));
            }
        }
    }
}
