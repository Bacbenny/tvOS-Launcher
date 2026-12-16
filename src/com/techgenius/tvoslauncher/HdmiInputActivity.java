package com.techgenius.tvoslauncher;

import android.app.Activity;
import android.graphics.Color;
import android.media.tv.TvContract;
import android.media.tv.TvView;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Full-screen viewer for a pass-through TV input (HDMI / AV).
 *
 * Some TV firmwares (for example the Xiaomi MiTV-ASTP0, Android 9 / Amlogic) have no app that
 * handles the standard {@code VIEW content://android.media.tv/passthrough/<input>} intent, so
 * {@link Inputs#open} cannot switch input through the vendor's TV app. This activity talks to the
 * TV Input Framework directly with a {@link TvView}, so the input shows without any vendor app.
 * BACK (or HOME) leaves the input and returns to the launcher.
 */
public class HdmiInputActivity extends Activity {
    static final String EXTRA_INPUT_ID = "tv_input_id";
    static final String EXTRA_LABEL = "tv_input_label";

    private TvView tvView;
    private TextView status;
    private String inputId;
    private String label;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        inputId = getIntent().getStringExtra(EXTRA_INPUT_ID);
        label = getIntent().getStringExtra(EXTRA_LABEL);
        if (label == null) label = "";
        if (inputId == null || inputId.isEmpty()) {
            finish();
            return;
        }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        tvView = new TvView(this);
        root.addView(tvView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Shows the input name until video arrives (and again while the source has no picture).
        status = new TextView(this);
        status.setText(label);
        status.setTextColor(Color.WHITE);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        status.setGravity(Gravity.CENTER);
        root.addView(status, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        setContentView(root);

        tvView.setCallback(new TvView.TvInputCallback() {
            @Override
            public void onConnectionFailed(String id) {
                try {
                    Toast.makeText(HdmiInputActivity.this,
                            I18n.resourceString(HdmiInputActivity.this, R.string.message_cannot_switch_input, label),
                            Toast.LENGTH_LONG).show();
                } catch (Throwable ignored) {
                }
                finish();
            }

            @Override
            public void onDisconnected(String id) {
                finish();
            }

            @Override
            public void onVideoAvailable(String id) {
                status.setVisibility(android.view.View.GONE);
            }

            @Override
            public void onVideoUnavailable(String id, int reason) {
                status.setVisibility(android.view.View.VISIBLE);
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (tvView == null) return;
        try {
            tvView.setStreamVolume(1f);
            tvView.tune(inputId, TvContract.buildChannelUriForPassthroughInput(inputId));
        } catch (Throwable t) {
            finish();
        }
    }

    @Override
    protected void onStop() {
        // Release the input as soon as the user leaves (HOME / another app), so the TV hardware is free.
        if (tvView != null) {
            try {
                tvView.reset();
            } catch (Throwable ignored) {
            }
        }
        super.onStop();
    }
}
