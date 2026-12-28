package com.derech.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

/** Shows why the app crashed. The user decides whether to share it. */
public class CrashActivity extends Activity {
    private String reason;
    private boolean wasEarly;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        wasEarly = state == null ? CrashLog.wasEarly(this) : state.getBoolean("early");
        reason = state == null ? CrashLog.take(this) : state.getString("reason");
        Ui ui = new Ui(this);
        Ui.Page screen = ui.screen(this, "Derech crashed");
        screen.list.addView(
                ui.text("This is why. It stays on your phone unless you share it.", 17, ui.INK, Ui.REGULAR),
                ui.fillWidth(16, 16, 16, 12));
        screen.list.addView(ui.primaryButton("Share the reason", view -> share()), ui.fillWidth(16, 0, 16, 2));
        if (wasEarly) {
            screen.list.addView(
                    ui.secondaryButton("Download the newest version", view -> download()), ui.fillWidth(16, 0, 16, 2));
        }
        screen.list.addView(
                ui.secondaryButton("Open Derech", view -> {
                    if (isTaskRoot()) {
                        startActivity(new Intent(this, MainActivity.class));
                    }
                    finish();
                }),
                ui.fillWidth(16, 0, 16, 16));
        screen.list.addView(ui.small(reason), ui.fillWidth(16, 0, 16, 16));
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("reason", reason);
        state.putBoolean("early", wasEarly);
    }

    private void share() {
        startActivity(Intent.createChooser(
                new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, reason), null));
    }

    private void download() {
        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(Renew.baseUrl + "Derech.apk")));
    }
}
