package pl.crisishelp.app;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {

    private static final int REQ_FILE = 1;
    private static final int REQ_BACKUP = 2;

    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private String pendingBackup = null;

    private CameraManager camera;
    private String torchId = null;
    private boolean torchOn = false;

    // Sygnał SOS latarką: ... --- ...
    private final Handler sosHandler = new Handler(Looper.getMainLooper());
    private boolean sosRunning = false;
    private int sosStep = 0;
    private static final int U = 250; // jednostka Morse'a w ms
    // pary: [włączona, wyłączona] w jednostkach
    private static final int[] SOS = {
            1, 1, 1, 1, 1, 3,   // S
            3, 1, 3, 1, 3, 3,   // O
            1, 1, 1, 1, 1, 7    // S + przerwa
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setTextZoom(100);

        web.addJavascriptInterface(new Bridge(), "Android");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if ("file".equals(u.getScheme())) return false;
                openExternal(u);
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                try {
                    startActivityForResult(params.createIntent(), REQ_FILE);
                } catch (ActivityNotFoundException e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        });

        camera = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        try {
            for (String id : camera.getCameraIdList()) {
                Boolean flash = camera.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (flash != null && flash) { torchId = id; break; }
            }
        } catch (Exception ignored) { }

        web.loadUrl("file:///android_asset/index.html");
    }

    /** tel:, sms:, geo: itp. otwieramy w aplikacjach systemowych */
    private void openExternal(Uri uri) {
        String scheme = uri.getScheme();
        Intent i = new Intent("tel".equals(scheme) ? Intent.ACTION_DIAL : Intent.ACTION_VIEW, uri);
        try {
            startActivity(i);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Brak aplikacji do otwarcia", Toast.LENGTH_SHORT).show();
        }
    }

    private boolean setTorch(boolean on) {
        if (torchId == null) return false;
        try {
            camera.setTorchMode(torchId, on);
            torchOn = on;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private final Runnable sosTick = new Runnable() {
        @Override
        public void run() {
            if (!sosRunning) return;
            boolean on = sosStep % 2 == 0;
            setTorch(on);
            int delay = SOS[sosStep] * U;
            sosStep = (sosStep + 1) % SOS.length;
            sosHandler.postDelayed(this, delay);
        }
    };

    private void stopSos() {
        sosRunning = false;
        sosHandler.removeCallbacks(sosTick);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE) {
            if (fileCallback != null) {
                fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
                fileCallback = null;
            }
        } else if (requestCode == REQ_BACKUP) {
            String json = pendingBackup;
            pendingBackup = null;
            if (resultCode != RESULT_OK || data == null || data.getData() == null || json == null) return;
            try (OutputStream out = getContentResolver().openOutputStream(data.getData())) {
                out.write(json.getBytes(StandardCharsets.UTF_8));
                web.evaluateJavascript("window.toast && toast('Kopia zapisana')", null);
            } catch (Exception e) {
                web.evaluateJavascript("window.toast && toast('Nie udało się zapisać kopii')", null);
            }
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        web.evaluateJavascript("window.goBack ? window.goBack() : false", value -> {
            if (!"true".equals(value)) MainActivity.super.onBackPressed();
        });
    }

    @Override
    protected void onDestroy() {
        stopSos();
        if (torchOn) setTorch(false);
        super.onDestroy();
    }

    /** Funkcje dostępne ze strony jako window.Android */
    private class Bridge {
        @JavascriptInterface
        public String version() {
            try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
            catch (Exception e) { return "?"; }
        }

        @JavascriptInterface
        public boolean hasTorch() { return torchId != null; }

        @JavascriptInterface
        public boolean torch(boolean on) {
            runOnUiThread(() -> { stopSos(); setTorch(on); });
            return torchId != null;
        }

        @JavascriptInterface
        public boolean sos(boolean on) {
            runOnUiThread(() -> {
                stopSos();
                if (on && torchId != null) {
                    sosRunning = true;
                    sosStep = 0;
                    sosHandler.post(sosTick);
                } else {
                    setTorch(false);
                }
            });
            return torchId != null;
        }

        /** Ekran zawsze włączony + maksymalna jasność (latarka ekranowa) */
        @JavascriptInterface
        public void brightScreen(boolean on) {
            runOnUiThread(() -> {
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.screenBrightness = on ? 1f : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
                getWindow().setAttributes(lp);
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        @JavascriptInterface
        public void saveBackup(String json, String fileName) {
            runOnUiThread(() -> {
                pendingBackup = json;
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("application/json");
                i.putExtra(Intent.EXTRA_TITLE, fileName);
                try {
                    startActivityForResult(i, REQ_BACKUP);
                } catch (ActivityNotFoundException e) {
                    pendingBackup = null;
                    Toast.makeText(MainActivity.this, "Nie można zapisać pliku", Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public void shareText(String text) {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_TEXT, text);
                startActivity(Intent.createChooser(i, "Udostępnij"));
            });
        }
    }
}
