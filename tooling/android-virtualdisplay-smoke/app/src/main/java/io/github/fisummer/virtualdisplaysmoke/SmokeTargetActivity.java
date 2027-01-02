package io.github.fisummer.virtualdisplaysmoke;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;

/** Small deterministic target app whose changing frame proves virtual-display rendering. */
public final class SmokeTargetActivity extends Activity {
    public static volatile boolean clickReceived = false;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView label;
    private long frame = 0;

    private final Runnable pulse = new Runnable() {
        @Override public void run() {
            if (label == null || isFinishing()) return;
            label.setText("DSH VirtualDisplay frame " + (++frame));
            handler.postDelayed(this, 250L);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        label = new TextView(this);
        label.setTextSize(22f);
        label.setText("DSH VirtualDisplay starting");
        label.setPadding(24, 24, 24, 24);
        label.setOnClickListener(view -> {
            clickReceived = true;
            label.setText("DSH_CLICK_RECEIVED");
        });
        setContentView(label);
    }

    @Override protected void onResume() {
        super.onResume();
        handler.removeCallbacks(pulse);
        handler.post(pulse);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(pulse);
        super.onPause();
    }
}
