package com.example.openradiofm.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import com.example.openradiofm.service.RadioMediaService;

/**
 * Personal build: lets another app of the user's (CarLink) drive the radio from its floating
 * panel while CarPlay / Android Auto is projecting. It only maps a command to the same service
 * actions the widgets already use; it starts no engine work of its own.
 *
 * Contract (see also {@link RadioMediaService#ACTION_NOW_PLAYING}):
 *   action  com.example.openradiofm.REMOTE_CONTROL
 *   extra   "cmd"  one of: seek_up, seek_down, prev_preset, next_preset, toggle, tune, status
 *           ("status": re-send now-playing if the radio service already runs; never starts it)
 *   extra   "freq_khz" (int) with cmd "tune": the frequency to tune to
 */
public class RemoteControlReceiver extends BroadcastReceiver {
    private static final String TAG = "RemoteControlReceiver";

    public static final String ACTION_REMOTE_CONTROL = "com.example.openradiofm.REMOTE_CONTROL";
    public static final String EXTRA_CMD = "cmd";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !ACTION_REMOTE_CONTROL.equals(intent.getAction())) return;
        final String cmd = intent.getStringExtra(EXTRA_CMD);
        if (cmd == null) return;
        if (!"status".equals(cmd)) com.example.openradiofm.ui.main.DeepForensics.carLink(intent);

        if ("status".equals(cmd)) {
            RadioMediaService.emitNowPlayingIfRunning();
            return;
        }
        String svcAction = null;
        switch (cmd) {
            case "seek_up":      svcAction = RadioMediaService.ACTION_WIDGET_SEEK_UP; break;
            case "seek_down":    svcAction = RadioMediaService.ACTION_WIDGET_SEEK_DOWN; break;
            case "prev_preset":  svcAction = RadioMediaService.ACTION_WIDGET_PREV_PRESET; break;
            case "next_preset":  svcAction = RadioMediaService.ACTION_WIDGET_NEXT_PRESET; break;
            case "toggle":
            case "play_pause":   svcAction = RadioMediaService.ACTION_WIDGET_TOGGLE_MUTE; break;
            case "tune":         svcAction = RadioMediaService.ACTION_REMOTE_TUNE; break;
            default: return;
        }

        try {
            Intent svc = new Intent(context, RadioMediaService.class);
            svc.setAction(svcAction);
            svc.putExtra(RadioMediaService.EXTRA_REMOTE_FREQ_KHZ, intent.getIntExtra(RadioMediaService.EXTRA_REMOTE_FREQ_KHZ, 0));
            // Service already running: same handlers, in-process (no foreground start/stop per command).
            if (RadioMediaService.deliverCommandIfRunning(svc)) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(svc);
            } else {
                context.startService(svc);
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not start RadioMediaService (" + svcAction + ")", e);
        }
    }
}
