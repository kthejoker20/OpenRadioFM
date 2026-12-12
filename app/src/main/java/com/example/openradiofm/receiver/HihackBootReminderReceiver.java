package com.example.openradiofm.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.example.openradiofm.util.HiHackBootReminder;

/**
 * Tras reinicio, muchas ROM apagan HiHack; no se puede volver a encender sin el usuario.
 * Esperamos unos segundos y marcamos {@link HiHackBootReminder#PREF_PENDING_AFTER_BOOT} si sigue apagado.
 */
public class HihackBootReminderReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        // No waiting here: sleeping 18 s inside goAsync() held the broadcast (and the shared IO thread)
        // just for the ROM to settle. Mark the reminder pending now; MainActivity.onResume() ->
        // HiHackBootReminder.onAppResumed() checks whether accessibility is really off before showing it.
        HiHackBootReminder.markPendingAfterBoot(context.getApplicationContext());
    }
}
