package com.techgenius.tvoslauncher;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.voice.VoiceInteractionSession;

/** The mic button was pressed: show the launcher's voice search and close the system session. */
public class VoiceAssistSession extends VoiceInteractionSession {

    private final Handler main = new Handler(Looper.getMainLooper());

    public VoiceAssistSession(Context context) {
        super(context);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        try { setUiEnabled(false); } catch (Throwable ignored) { }
    }

    @Override
    public void onShow(Bundle args, int showFlags) {
        super.onShow(args, showFlags);
        try {
            VoiceCommands.start(getContext().getApplicationContext());
        } catch (Throwable ignored) { }
        // Close the (invisible) session right away so the next press opens a fresh one.
        main.postDelayed(() -> {
            try { hide(); } catch (Throwable ignored) { }
        }, 150);
    }
}
