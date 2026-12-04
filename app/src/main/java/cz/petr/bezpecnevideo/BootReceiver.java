package cz.petr.bezpecnevideo;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** After the TV starts, phones and the PC page can reach it without opening the app first. */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) LanService.start(context);
    }
}
