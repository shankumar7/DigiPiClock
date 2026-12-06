package dev.digipiclock.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The Cancel button on the transfer notification. Not exported: only that button can reach it. */
public class Stop extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Keep.cancel();
    }
}
