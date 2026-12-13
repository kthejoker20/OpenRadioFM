package com.example.openradiofm.ui.main;

import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.widget.ImageButton;

import com.example.openradiofm.R;

/**
 * Gestor del panel de control.
 * Encapsula la lógica de interacción de los botones físicos (Seek, Control y Utilidades).
 */
public class ControlPanelManager {

    private static final String TAG = "ControlPanelManager";
    private final MainActivity mActivity;

    public ControlPanelManager(MainActivity activity) {
        this.mActivity = activity;
    }

    public void initViews() {
        setupControlButtons();
        setupSeekButtons();
    }

    private void setupControlButtons() {
        // EQ Logic
        ImageButton btnEq = mActivity.findViewById(R.id.btnSettings);
        if (btnEq != null) {
            btnEq.setOnClickListener(v -> {
                if (mActivity.mEngine != null) {
                    mActivity.mEngine.openEq(mActivity);
                } else {
                    mActivity.showToast(mActivity.getString(R.string.toast_eq_unavailable));
                }
            });
            btnEq.setOnLongClickListener(v -> {
                if (mActivity.mEngine instanceof com.example.openradiofm.data.source.QS6Engine) {
                    com.example.openradiofm.data.source.QS6Engine.openAndroidAudioEffectPanel(mActivity);
                    return true;
                }
                return false;
            });
        }

        // Mute Logic delegada a PlaybackManager
        ImageButton btnMute = mActivity.findViewById(R.id.btnMute);
        if (btnMute != null) {
            btnMute.setOnClickListener(v -> {
                if (mActivity.mPlaybackManager != null) {
                    mActivity.mPlaybackManager.setMute(!mActivity.mPlaybackManager.isMuted(), true);
                }
            });
        }

        // GPS: toque = mapas; mantener 6s = menú ingeniería (K706 / MT8163 / MTK8259 / QS6)
        View btnGps = mActivity.findViewById(R.id.btnGps);
        if (btnGps != null) {
            btnGps.setOnClickListener(v -> openGpsMapsIntent());
            final long HOLD_MS = 6000L;
            final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            final Runnable[] r = new Runnable[1];
            final boolean[] fired = new boolean[] { false };
            final float[] downX = new float[] { 0f };
            final float[] downY = new float[] { 0f };
            final int slop = android.view.ViewConfiguration.get(mActivity).getScaledTouchSlop();
            btnGps.setOnTouchListener((v, event) -> {
                int action = event.getActionMasked();
                if (action == android.view.MotionEvent.ACTION_DOWN) {
                    fired[0] = false;
                    downX[0] = event.getX();
                    downY[0] = event.getY();
                    r[0] = () -> {
                        try {
                            fired[0] = true;
                            openEngineeringMenuFromGpsLongPress();
                        } catch (Exception ignored) {}
                    };
                    h.postDelayed(r[0], HOLD_MS);
                } else if (action == android.view.MotionEvent.ACTION_MOVE) {
                    float dx = Math.abs(event.getX() - downX[0]);
                    float dy = Math.abs(event.getY() - downY[0]);
                    if (dx > slop || dy > slop) {
                        if (r[0] != null) {
                            h.removeCallbacks(r[0]);
                            r[0] = null;
                        }
                    }
                } else if (action == android.view.MotionEvent.ACTION_UP
                        || action == android.view.MotionEvent.ACTION_CANCEL) {
                    if (r[0] != null) {
                        h.removeCallbacks(r[0]);
                        r[0] = null;
                    }
                }
                // Si ya disparó el modo ingeniería, consumir el UP para que no abra mapas.
                if (fired[0] && (action == android.view.MotionEvent.ACTION_UP || action == android.view.MotionEvent.ACTION_CANCEL)) {
                    return true;
                }
                return false; // permitir click normal
            });
        }

        // AutoScan Button (activo solo si modo desarrollo en menú ingeniería)
        ImageButton btnAutoScan = mActivity.findViewById(R.id.btnAutoScan);
        if (btnAutoScan != null) {
            btnAutoScan.setImageResource(R.drawable.radio_scan_icon_f);
            btnAutoScan.setOnClickListener(v -> {
                if (!mActivity.getSharedPreferences("RadioPresets", android.content.Context.MODE_PRIVATE)
                        .getBoolean(DevAutoscanToggleHelper.PREF_DEV_AUTOSCAN_ENABLED,
                                DevAutoscanToggleHelper.DEFAULT_DEV_AUTOSCAN_ENABLED)) {
                    mActivity.showToast(mActivity.getString(R.string.under_study));
                    return;
                }
                if (mActivity.mScanManager == null) {
                    mActivity.mScanManager = new ScanManager(mActivity);
                }
                mActivity.mScanManager.toggleAutoScan(btnAutoScan);
            });
            mActivity.applyDevAutoScanButtonState();
        }

        // Si hay un pack de iconos seleccionado, aplicarlo tras setear los defaults.
        try { mActivity.applyIconPack(); } catch (Exception ignored) {}

        // Power Off: por motor (8667 = HW quit; K706 = minimizar / modo B).
        ImageButton btnPowerOff = mActivity.findViewById(R.id.btnPowerOff);
        if (btnPowerOff != null) {
            // Personal build: a tap switches the debug log (RDS text + cover log) on (green) or off;
            // a long press still turns the radio off.
            Forensics.load(mActivity);
            final android.graphics.ColorFilter green = new android.graphics.PorterDuffColorFilter(
                    0xFF2ECC40, android.graphics.PorterDuff.Mode.SRC_IN);
            final android.graphics.ColorFilter[] normal = {btnPowerOff.getColorFilter()};
            // The day/night themes repaint the button; this keeps it green while the log is on.
            btnPowerOff.getViewTreeObserver().addOnPreDrawListener(() -> {
                android.graphics.ColorFilter now = btnPowerOff.getColorFilter();
                if (now != green) normal[0] = now;
                if (Forensics.on() && now != green) {
                    btnPowerOff.setColorFilter(green);
                    return false;
                }
                return true;
            });
            btnPowerOff.setOnClickListener(v -> {
                mActivity.animateButton(btnPowerOff);
                if (!Forensics.on()) {
                    Forensics.setOn(mActivity, true);
                    btnPowerOff.setColorFilter(green);
                    mActivity.showToast("Debug log ON");
                    return;
                }
                // Personal build: while the log is on, the tap asks: send it to GitHub, or switch it off.
                new android.app.AlertDialog.Builder(mActivity)
                        .setTitle("Debug log is ON")
                        .setItems(new CharSequence[]{"Send log", "Turn debug log off"}, (d, which) -> {
                            if (which == 0) {
                                sendLog();
                            } else {
                                Forensics.setOn(mActivity, false);
                                btnPowerOff.setColorFilter(normal[0]);
                                mActivity.showToast("Debug log OFF");
                            }
                        })
                        .setNegativeButton("Cancel", null)
                        .show();
            });
            btnPowerOff.setOnLongClickListener(v -> {
                mActivity.animateButton(btnPowerOff);
                mActivity.handlePowerOffButton();
                return true;
            });
        }

        // BAND Switch
        ImageButton btnBand = mActivity.findViewById(R.id.btnBand);
        if (btnBand != null) {
            btnBand.setOnClickListener(v -> {
                if (mActivity.mEngine != null) {
                    mActivity.mEngine.bandCycle();
                } else {
                    mActivity.showToast(mActivity.getString(R.string.toast_radio_engine_not_started));
                }
            });

            btnBand.setOnLongClickListener(v -> {
                // Personal build: on the MT8163 a long press picks the band from a list.
                if (mActivity.mEngine != null && mActivity.mEngine.getEngineName().equals("MT8163")) {
                    android.widget.PopupMenu menu = new android.widget.PopupMenu(mActivity, v);
                    String[] names = {"FM1", "FM2", "FM3", "AM"};
                    int cur = mActivity.mEngine.getCurrentBand();
                    for (int i = 0; i < names.length; i++) {
                        menu.getMenu().add(0, i, i, (i == Math.min(cur, 3) ? "\u2713 " : "") + names[i]);
                    }
                    menu.setOnMenuItemClickListener(item -> {
                        Forensics.log("BAND", "picked " + names[item.getItemId()] + " from the band list");
                        mActivity.mEngine.setBand(item.getItemId());
                        return true;
                    });
                    menu.show();
                    return true;
                }
                if (mActivity.mEngine != null && mActivity.mEngine.getEngineName().equals("MTK8259_8667")) {
                    boolean amEnabled = mActivity.mPrefs.getBoolean("pref_enable_am", true);
                    if (!amEnabled) {
                        return true;
                    }
                    mActivity.animateButton(v);
                    mActivity.mEngine.toggleRdsFeature(99);
                    return true;
                }
                return false;
            });
        }

        // LOC/DX Switch
        ImageButton btnLocDx = mActivity.findViewById(R.id.btnLocDx);
        if (btnLocDx != null) {
            btnLocDx.setOnClickListener(v -> {
                if (mActivity.mEngine != null) {
                    mActivity.mEngine.toggleDxLocal();
                    // MT8163/HCN: el callback AIDL 106 a veces no llega; tras un tick
                    // alineamos el icono (incl. pack Google/SVG) con isDxLocal().
                    v.postDelayed(() -> {
                        if (mActivity.isFinishing() || mActivity.mEngine == null) return;
                        boolean isLocal = mActivity.mEngine.isDxLocal();
                        mActivity.syncLocDxButtonVisual(isLocal);
                    }, 50);
                }
            });
        }

        // Extra Button 1 - Premium Settings / Android Settings
        ImageButton btnExtra1 = mActivity.findViewById(R.id.btnExtra1);
        if (btnExtra1 != null) {
            btnExtra1.setOnClickListener(v -> {
                if (mActivity.mDialogManager != null) mActivity.mDialogManager.showPremiumSettingsDialog();
            });

            btnExtra1.setOnLongClickListener(v -> {
                try {
                    Intent settingsIntent = new Intent(Settings.ACTION_SETTINGS);
                    settingsIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    mActivity.startActivity(settingsIntent);
                } catch (Exception e) {
                    mActivity.showStyledToast(mActivity.getString(R.string.error_opening_settings));
                }
                return true;
            });
        }

        // Extra Button 2 - Save/Load Favorites
        ImageButton btnExtra2 = mActivity.findViewById(R.id.btnExtra2);
        if (btnExtra2 != null) {
            btnExtra2.setOnClickListener(v -> {
                if (mActivity.mDialogManager != null) mActivity.mDialogManager.showSaveLoadFavoritesDialog();
            });
            // Long press: Backups (opciones / copia completa)
            btnExtra2.setOnLongClickListener(v -> {
                if (mActivity.mDialogManager != null) mActivity.mDialogManager.showBackupStateDialog();
                return true;
            });
        }
    }

    /**
     * Personal build: sends the debug log and keeps a window up that says "Sending" until it changes
     * to "Log sent" or to the reason it was not; a toast says the same if the window was closed first.
     */
    private void sendLog() {
        final android.app.AlertDialog progress = new android.app.AlertDialog.Builder(mActivity)
                .setTitle("Sending log…")
                .setMessage("Keep the stereo online. This window says when it is done.")
                .setPositiveButton("OK", null)
                .show();
        LogUpload.send(mActivity.getCacheDir(), (ok, message) -> {
            if (progress.isShowing() && !mActivity.isFinishing() && !mActivity.isDestroyed()) {
                progress.setTitle(ok ? "Log sent ✓" : "Log NOT sent");
                progress.setMessage(message);
            }
            try {
                mActivity.showToast(ok ? "Log sent" : "Log NOT sent: " + message);
            } catch (Exception ignored) {
            }
        });
    }

    private void openGpsMapsIntent() {
        // Stereo build: the HCN stereo has no maps app; open CarLink so maps come from
        // Android Auto / CarPlay on the phone. Falls back to any maps app, then the toast.
        try {
            Intent carLink = mActivity.getPackageManager().getLaunchIntentForPackage("com.carlink.app");
            if (carLink != null) {
                carLink.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                mActivity.startActivity(carLink);
                return;
            }
        } catch (Exception ignored) {
        }
        try {
            Intent mapIntent = new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q="));
            mapIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            mActivity.startActivity(mapIntent);
        } catch (Exception e) {
            mActivity.showToast(mActivity.getString(R.string.toast_no_gps_app));
        }
    }

    private void openEngineeringMenuFromGpsLongPress() {
        // V24.5: Activar Modo Desarrollador Global (Referencia persistente para menú premium)
        if (mActivity.mPrefs != null) {
            mActivity.mPrefs.edit().putBoolean("pref_dev_mode_enabled", true).apply();
            mActivity.showToast("DEVELOPER_MODE: [UNLOCKED]");
        }

        if (mActivity.mMode == MainActivity.FmMode.FM_K706) {
            mActivity.mEngineeringDialog = new K706EngineeringDialog(mActivity);
            mActivity.mEngineeringDialog.setOnDismissListener(dialog -> mActivity.mEngineeringDialog = null);
            mActivity.mEngineeringDialog.show();
        } else if (mActivity.mMode == MainActivity.FmMode.FM_MT8163) {
            new EngineeringModeDialog(mActivity).show();
        } else if (mActivity.mMode == MainActivity.FmMode.FM_8259_8667) {
            new EngineeringModeDialog(mActivity).show();
        } else if (mActivity.mMode == MainActivity.FmMode.FM_SPD) {
            // SPD: reutilizar el Engineering dialog genérico (estado motor, logs, toggles dev).
            new EngineeringModeDialog(mActivity).show();
        } else if (mActivity.mMode == MainActivity.FmMode.FM_QS6) {
            mActivity.mQs6EngineeringDialog = new QS6EngineeringDialog(mActivity);
            mActivity.mQs6EngineeringDialog.setOnDismissListener(
                    dialog -> mActivity.mQs6EngineeringDialog = null);
            mActivity.mQs6EngineeringDialog.show();
        } else {
            mActivity.showToast(mActivity.getString(R.string.toast_basic_no_engineering));
        }
    }

    private void setupSeekButtons() {
        ImageButton btnSeekDown = mActivity.findViewById(R.id.btnSeekDown);
        ImageButton btnSeekUp = mActivity.findViewById(R.id.btnSeekUp);
        ImageButton btnFavPrev = mActivity.findViewById(R.id.btnFavPrev);
        ImageButton btnFavNext = mActivity.findViewById(R.id.btnFavNext);

        if (btnSeekDown != null) {
            btnSeekDown.setOnClickListener(v -> {
                mActivity.animateButton(btnSeekDown);
                mActivity.stepFreqDown();
            });
            btnSeekDown.setOnLongClickListener(v -> {
                Log.d(TAG, "Seek Down (Long Click) triggered");
                mActivity.onSeekDownEvent();
                return true;
            });
        }

        if (btnSeekUp != null) {
            btnSeekUp.setOnClickListener(v -> {
                mActivity.animateButton(btnSeekUp);
                mActivity.stepFreqUp();
            });
            btnSeekUp.setOnLongClickListener(v -> {
                Log.d(TAG, "Seek Up (Long Click) triggered");
                mActivity.onSeekUpEvent();
                return true;
            });
        }

        if (btnFavPrev != null) {
            btnFavPrev.setOnClickListener(v -> {
                mActivity.animateButton(btnFavPrev);
                mActivity.gotoPreviousFavorite();
            });
        }

        if (btnFavNext != null) {
            btnFavNext.setOnClickListener(v -> {
                mActivity.animateButton(btnFavNext);
                mActivity.gotoNextFavorite();
            });
        }
        
        // La asignación original a btnBand en setupSeekButtons ya no es necesaria pues la hemos
        // consolidad en setupControlButtons().
    }
}
