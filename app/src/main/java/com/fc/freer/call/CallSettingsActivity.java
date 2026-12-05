package com.fc.freer.call;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.RadioGroup;

import androidx.appcompat.app.AppCompatActivity;

import com.fc.freer.R;
import com.fc.freer.im.ImManager;
import com.fc.freer.im.dock.DockCheckLevel;
import com.fc.freer.manager.FidManager;
import com.fc.freer.utils.ToolbarUtils;

/** Call settings (VOICE_SPEC §10): Available for calls, Message checking, Always relay, and in debug builds a test relay. */
public class CallSettingsActivity extends AppCompatActivity {

    /**
     * Without notifications Android drops the incoming-call notification and the
     * full-screen call screen it carries, so a call in the background cannot ring.
     * The battery question follows this one, so the two prompts do not overlap.
     */
    private final androidx.activity.result.ActivityResultLauncher<String> notificationPermission =
            registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
                    granted -> {
                        if (!granted) explainNotificationsOff();
                        else askToIgnoreBatteryOptimisation();
                    });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_call_settings);
        ToolbarUtils.setupToolbar(this, getString(R.string.call_settings));
        CallManager calls = CallManager.getInstance(this);

        CheckBox available = findViewById(R.id.cbAvailableForCalls);
        available.setChecked(calls.availableForCalls());
        available.setOnCheckedChangeListener((b, on) -> {
            calls.setAvailableForCalls(on);
            if (on) askForNotificationsThenBattery();
        });
        // Turned on before this check existed, or allowed and later revoked.
        if (calls.availableForCalls() && !notificationsAllowed()) askForNotificationsThenBattery();

        // How often the DOCKs are checked, and so how soon calls, meetings and messages arrive (§6.3).
        RadioGroup checking = findViewById(R.id.rgDockChecking);
        checking.check(switch (DockCheckLevel.get(this)) {
            case FAST -> R.id.rbDockFast;
            case BATTERY_SAVER -> R.id.rbDockSaver;
            default -> R.id.rbDockNormal;
        });
        checking.setOnCheckedChangeListener((g, id) -> {
            DockCheckLevel.set(this, id == R.id.rbDockFast ? DockCheckLevel.FAST
                    : id == R.id.rbDockSaver ? DockCheckLevel.BATTERY_SAVER : DockCheckLevel.NORMAL);
            ImManager im = FidManager.getInstance().getImManager();
            if (im != null) im.applyDockIntervals();
        });

        CheckBox ownAec = findViewById(R.id.cbOwnEchoCanceller);
        ownAec.setChecked(calls.ownEchoCanceller());
        ownAec.setOnCheckedChangeListener((b, on) -> calls.setOwnEchoCanceller(on));

        CheckBox alwaysRelay = findViewById(R.id.cbAlwaysRelay);
        alwaysRelay.setChecked(calls.alwaysRelay());
        alwaysRelay.setOnCheckedChangeListener((b, on) -> calls.setAlwaysRelay(on));

        // Testing only: a release build always calls through the callee's home.CALL (§6.2).
        findViewById(R.id.callRelayGroup).setVisibility(
                com.fc.freer.BuildConfig.DEBUG ? android.view.View.VISIBLE : android.view.View.GONE);
        EditText relay = findViewById(R.id.etCallRelay);
        relay.setText(calls.relayOverride());
        relay.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                calls.setRelayOverride(s.toString());
            }
        });
    }

    private boolean notificationsAllowed() {
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) return false;
        return androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled();
    }

    private void askForNotificationsThenBattery() {
        if (notificationsAllowed()) {
            askToIgnoreBatteryOptimisation();
        } else if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS);
        } else {
            explainNotificationsOff(); // switched off in system settings: only there can it come back
        }
    }

    /** Denied, or denied for good: say what it costs and offer the system page. */
    private void explainNotificationsOff() {
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setMessage(R.string.call_notifications_off)
                .setPositiveButton(R.string.call_open_notification_settings, (d, w) -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
                    } catch (RuntimeException e) {
                        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName())));
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** Doze would otherwise stop the keepalive that lets a call reach this phone (§6.3). */
    private void askToIgnoreBatteryOptimisation() {
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm == null || pm.isIgnoringBatteryOptimizations(getPackageName())) return;
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }
}
