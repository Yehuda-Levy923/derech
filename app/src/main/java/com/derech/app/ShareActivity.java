package com.derech.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** Receives an address or a location from another app and hands it to the main screen. */
public class ShareActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String text = "";
        boolean isSelection = false;
        try {
            Intent intent = getIntent();
            CharSequence shared = null;
            if (Intent.ACTION_VIEW.equals(intent.getAction())) {
                shared = "geo".equals(intent.getScheme()) ? intent.getDataString() : null;
            } else if (Intent.ACTION_PROCESS_TEXT.equals(intent.getAction())) {
                shared = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);
                isSelection = true;
            } else if (Intent.ACTION_SEND.equals(intent.getAction())) {
                shared = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            }
            text = shared == null ? "" : shared.toString();
        } catch (RuntimeException e) {
            // Another app can attach data that can't be read.
            text = "";
        }
        MainActivity.pendingShare =
                text.length() > SharedText.MAX_LENGTH ? text.substring(0, SharedText.MAX_LENGTH) : text;
        MainActivity.pendingShareIsSelection = isSelection;
        startActivity(new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }
}
