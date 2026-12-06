package app.pumping;

import android.app.Activity;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.json.JSONException;
import org.json.JSONObject;

/** Holds a temporary local-only hotspot in the test APK's own process. */
public final class PhysicalHotspotFixtureActivity extends Activity {
    private WifiManager.LocalOnlyHotspotReservation reservation;
    private File destination;

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        var slot = getIntent().getStringExtra("slot");
        if (slot == null || !slot.matches("[a-f0-9]{12}")) {
            finish();
            return;
        }
        destination = new File(getFilesDir(), "physical-hotspot-" + slot + ".json");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        var label = new TextView(this);
        label.setText("Pumping temporary hotspot fixture");
        setContentView(label);
        publish("waiting", true, null);

        var wifi = getSystemService(WifiManager.class);
        try {
            wifi.startLocalOnlyHotspot(new WifiManager.LocalOnlyHotspotCallback() {
                @Override
                public void onStarted(WifiManager.LocalOnlyHotspotReservation value) {
                    reservation = value;
                    if (Build.VERSION.SDK_INT >= 30) {
                        var config = value.getSoftApConfiguration();
                        publish("ssid", config.getSsid(), config.getPassphrase());
                    } else {
                        var config = value.getWifiConfiguration();
                        publish("ssid", config.SSID, config.preSharedKey);
                    }
                }

                @Override
                public void onFailed(int reason) {
                    publish("reason", reason, null);
                }
            }, new Handler(Looper.getMainLooper()));
        } catch (SecurityException failure) {
            publish("reason", "permission", null);
        }
    }

    private void publish(String key, Object value, String passphrase) {
        var partial = new File(destination.getPath() + ".partial");
        try {
            var result = new JSONObject().put(key, value);
            if (passphrase != null) {
                result.put("passphrase", passphrase);
            }
            try (var output = new FileOutputStream(partial)) {
                output.write(result.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!partial.renameTo(destination)) {
                throw new IOException("Could not publish hotspot fixture state");
            }
        } catch (IOException | JSONException failure) {
            throw new IllegalStateException("Could not write hotspot fixture state", failure);
        }
    }

    @Override
    protected void onDestroy() {
        if (reservation != null) {
            reservation.close();
        }
        super.onDestroy();
    }
}
