package com.hydro.tidegauge;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Build;
import androidx.core.app.NotificationCompat;

public class AlertReceiver extends BroadcastReceiver {
    public static final String ALERT_CHANNEL_ID = "tide_alert_channel";

    @Override
    public void onReceive(Context context, Intent intent) {
        String station = intent.getStringExtra("station");
        String timeStr = intent.getStringExtra("timeStr");
        boolean beep = intent.getBooleanExtra("beep", true);

        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    ALERT_CHANNEL_ID,
                    "Tide Reading Alerts",
                    NotificationManager.IMPORTANCE_HIGH
            );
            ch.enableVibration(true);
            nm.createNotificationChannel(ch);
        }

        Intent openIntent = new Intent(context, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(
                context, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("Upcoming Tide Reading in 10s")
                .setContentText((station != null ? station : "Station") + " — Next reading: " + (timeStr != null ? timeStr : ""))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi);

        if (nm != null) nm.notify(2002, builder.build());

        if (beep) {
            try {
                ToneGenerator tg = new ToneGenerator(AudioManager.STREAM_ALARM, 100);
                tg.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 600);
            } catch (Exception ignored) {}
        }
    }
}

cat << 'EOF' > app/src/main/java/com/hydro/tidegauge/MainActivity.java
package com.hydro.tidegauge;

import android.Manifest;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public class MainActivity extends AppCompatActivity {

    public class AndroidBridge {
        @JavascriptInterface
        public void saveExport(String fileName, String mimeType, String content, String customPath) {
            try {
                String safeName = (fileName == null || fileName.trim().isEmpty())
                        ? "tide_export.txt"
                        : fileName.replaceAll("[^a-zA-Z0-9._-]", "_");
                String relPath = (customPath == null || customPath.trim().isEmpty())
                        ? Environment.DIRECTORY_DOWNLOADS
                        : customPath.trim().replaceFirst("^/+", "").replaceFirst("^storage/emulated/0/+", "");
                if (!relPath.endsWith("/")) relPath += "/";

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentResolver resolver = getContentResolver();
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
                    values.put(MediaStore.Downloads.MIME_TYPE, mimeType);
                    values.put(MediaStore.Downloads.RELATIVE_PATH, relPath);

                    Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) throw new Exception("MediaStore insert returned null");
                    try (OutputStream os = resolver.openOutputStream(uri)) {
                        os.write(content.getBytes(StandardCharsets.UTF_8));
                    }
                } else {
                    File dir = new File(Environment.getExternalStorageDirectory(), relPath);
                    if (!dir.exists()) dir.mkdirs();
                    File out = new File(dir, safeName);
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        fos.write(content.getBytes(StandardCharsets.UTF_8));
                    }
                }

                final String savedTo = relPath + safeName;
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Saved to " + savedTo, Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                final String msg = e.getMessage();
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Export failed: " + msg, Toast.LENGTH_LONG).show());
            }
        }

        @JavascriptInterface
        public void startObservationService(String station) {
            Intent svc = new Intent(MainActivity.this, ObservationService.class);
            svc.putExtra("station", station);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svc);
            } else {
                startService(svc);
            }
        }

        @JavascriptInterface
        public void stopObservationService() {
            stopService(new Intent(MainActivity.this, ObservationService.class));
            cancelAlert();
        }

        @JavascriptInterface
        public void scheduleNextAlert(long triggerAtMillis, String station, String timeStr, boolean beep) {
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent intent = new Intent(MainActivity.this, AlertReceiver.class);
            intent.putExtra("station", station);
            intent.putExtra("timeStr", timeStr);
            intent.putExtra("beep", beep);
            PendingIntent pi = PendingIntent.getBroadcast(
                    MainActivity.this, 101, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
            );
            long now = System.currentTimeMillis();
            if (triggerAtMillis > now) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi);
                } else {
                    am.setExact(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi);
                }
            }
        }

        @JavascriptInterface
        public void cancelAlert() {
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent intent = new Intent(MainActivity.this, AlertReceiver.class);
            PendingIntent pi = PendingIntent.getBroadcast(
                    MainActivity.this, 101, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
            );
            am.cancel(pi);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
            }
        }
        WebView webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient());
        webView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");
        webView.loadUrl("file:///android_asset/index.html");
        setContentView(webView);
    }
}
