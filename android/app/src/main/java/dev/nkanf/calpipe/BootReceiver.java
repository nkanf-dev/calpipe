package dev.nkanf.calpipe;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restart daemon after reboot if the owner left it enabled. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        Store store = new Store(ctx);
        if (!store.enabled()) return;
        try {
            ctx.startForegroundService(new Intent(ctx, DaemonService.class));
        } catch (Exception e) {
            LogBus.log("boot start failed: " + e);
        }
    }
}
