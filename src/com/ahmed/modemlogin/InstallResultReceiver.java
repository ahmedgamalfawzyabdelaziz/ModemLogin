package com.ahmed.modemlogin;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

/**
 * Receives the PackageInstaller session result for an in-app update. The system
 * sends STATUS_PENDING_USER_ACTION with the confirmation intent to show; every
 * other status is a real success/failure the update card must surface instead of
 * leaving the user with a downloaded APK that silently never installs.
 */
public class InstallResultReceiver extends BroadcastReceiver {

    static final String ACTION = "com.ahmed.modemlogin.INSTALL_RESULT";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        int sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    context.startActivity(confirm);
                    return;
                } catch (Exception e) {
                    // Fall through to a visible failure below.
                }
            }
            UpdateManager.get(context).onInstallResult(sessionId,
                    PackageInstaller.STATUS_FAILURE,
                    "تعذر فتح شاشة تأكيد التثبيت من النظام.");
            return;
        }
        String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        UpdateManager.get(context).onInstallResult(sessionId, status, message);
    }
}
