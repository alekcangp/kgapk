package ru.krutayagorka.tv;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.MimeTypeMap;
import android.webkit.WebView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import com.getcapacitor.BridgeActivity;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends BridgeActivity {

    @Override
    public void onCreate(Bundle savedInstanceState) {
        clearStaleWebCache();
        super.onCreate(savedInstanceState);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                WebView webView = getBridge() != null ? getBridge().getWebView() : null;
                if (webView == null) {
                    leaveApp();
                    return;
                }
                webView.evaluateJavascript(
                    "(function(){try{return window.KgsBack?window.KgsBack():'exit'}catch(e){return 'exit'}})()",
                    value -> {
                        if (value != null && value.contains("handled")) return;
                        runOnUiThread(this::leaveApp);
                    }
                );
            }

            private void leaveApp() {
                setEnabled(false);
                getOnBackPressedDispatcher().onBackPressed();
            }
        });

        WebView webView = getBridge() != null ? getBridge().getWebView() : null;
        if (webView == null) {
            return;
        }

        String userAgent = webView.getSettings().getUserAgentString();
        if (userAgent != null && !userAgent.contains("KgsTV/")) {
            // KgsTV/2.0 — маркер APK-сборки, KgsApp/<версия> — версия приложения
            // для проверки обновлений на сайте.
            webView.getSettings().setUserAgentString(
                userAgent + " KgsTV/2.0 KgsApp/" + BuildConfig.VERSION_NAME);
        }

        webView.setBackgroundColor(Color.parseColor("#102536"));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams params = getWindow().getAttributes();
            params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(params);
        }

        installDiagnostics(webView);
        installMouseBridge(webView);
        webView.addJavascriptInterface(new SystemBars(), "KgsTheme");
        webView.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimeType, long contentLength) {
                new Thread(() -> saveDownload(url, contentDisposition)).start();
            }
        });
    }

    /**
     * Мышь на ТВ: наведение приходит с верными координатами, а нажатие в
     * правой половине — с неверными. Поэтому по отпусканию кнопки мыши
     * нативный слой отправляет в JS настоящую точку клика в пикселях WebView
     * (window.KgsMouseTap). JS сам переводит её в CSS-пиксели страницы.
     */
    private volatile WebView mouseWebView;
    private volatile int mouseViewWidth;
    private volatile int mouseViewHeight;
    private volatile float mouseDownX, mouseDownY;
    private volatile float mouseUpX, mouseUpY;
    private volatile float mouseHoverX, mouseHoverY;
    private volatile long mouseDownAt, mouseUpAt, mouseHoverAt;
    private volatile boolean mousePressed;
    private volatile int mouseButton;

    private void installMouseBridge(WebView webView) {
        mouseWebView = webView;
        mouseViewWidth = webView.getWidth();
        mouseViewHeight = webView.getHeight();
        webView.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            mouseViewWidth = v.getWidth();
            mouseViewHeight = v.getHeight();
        });
        webView.addJavascriptInterface(new MouseBridge(), "KgsMouse");
    }

    private class MouseBridge {
        @JavascriptInterface
        public float getLastDownX() {
            return mouseDownX;
        }

        @JavascriptInterface
        public float getLastDownY() {
            return mouseDownY;
        }

        @JavascriptInterface
        public long getLastDownAgeMs() {
            return mouseDownAt == 0 ? -1 : SystemClock.uptimeMillis() - mouseDownAt;
        }

        @JavascriptInterface
        public float getLastUpX() {
            return mouseUpX;
        }

        @JavascriptInterface
        public float getLastUpY() {
            return mouseUpY;
        }

        @JavascriptInterface
        public long getLastUpAgeMs() {
            return mouseUpAt == 0 ? -1 : SystemClock.uptimeMillis() - mouseUpAt;
        }

        @JavascriptInterface
        public float getLastHoverX() {
            return mouseHoverX;
        }

        @JavascriptInterface
        public float getLastHoverY() {
            return mouseHoverY;
        }

        @JavascriptInterface
        public long getLastHoverAgeMs() {
            return mouseHoverAt == 0 ? -1 : SystemClock.uptimeMillis() - mouseHoverAt;
        }

        @JavascriptInterface
        public float getViewWidth() {
            return mouseViewWidth;
        }

        @JavascriptInterface
        public float getViewHeight() {
            return mouseViewHeight;
        }
    }

    /**
     * Отправляет в страницу событие мыши в настоящей точке нажатия.
     * JS сам решает, что нужно: если страница уже получила нажатие
     * в этой точке, повторное событие не отправляется.
     */
    private void dispatchPageEvent(WebView webView, String name, float viewX, float viewY, int button) {
        String script = "window." + name + "&&window." + name + "("
                + Float.toString(viewX) + "," + Float.toString(viewY) + ","
                + Integer.toString(button) + ")";
        try {
            webView.evaluateJavascript(script, null);
        } catch (Exception ignored) {
            // страница ещё не готова — пропускаем
        }
    }

    /** Отправляет в страницу колесо мыши: точка под курсором и шаг прокрутки. */
    private void dispatchPageWheel(WebView webView, float viewX, float viewY, float delta) {
        String script = "window.KgsMouseWheel&&window.KgsMouseWheel("
                + Float.toString(viewX) + "," + Float.toString(viewY) + ","
                + Float.toString(delta) + ")";
        try {
            webView.evaluateJavascript(script, null);
        } catch (Exception ignored) {
            // страница ещё не готова — пропускаем
        }
    }

    /** Кнопка мыши в терминах DOM: 0 — левая, 1 — средняя, 2 — правая. */
    private static int domButton(int buttonState) {
        if ((buttonState & MotionEvent.BUTTON_SECONDARY) != 0) return 2;
        if ((buttonState & MotionEvent.BUTTON_TERTIARY) != 0) return 1;
        return 0;
    }

    private static boolean isMouseSource(MotionEvent ev) {
        int source = ev.getSource();
        return (source & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE;
    }

    private void recordMouseEvent(MotionEvent ev) {
        if (ev == null || !isMouseSource(ev)) return;
        WebView webView = mouseWebView;
        if (webView == null) return;
        int[] loc = new int[2];
        webView.getLocationInWindow(loc);
        float localX = ev.getX() - loc[0];
        float localY = ev.getY() - loc[1];
        long now = SystemClock.uptimeMillis();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mouseDownX = localX;
                mouseDownY = localY;
                mouseDownAt = now;
                mousePressed = true;
                mouseButton = domButton(ev.getButtonState());
                dispatchPageEvent(webView, "KgsMousePress", localX, localY, mouseButton);
                break;
            case MotionEvent.ACTION_UP:
                mouseUpX = localX;
                mouseUpY = localY;
                mouseUpAt = now;
                boolean tapped = mousePressed
                        && Math.abs(localX - mouseDownX) < 24f
                        && Math.abs(localY - mouseDownY) < 24f;
                mousePressed = false;
                if (tapped) {
                    dispatchPageEvent(webView, "KgsMouseTap", localX, localY, mouseButton);
                } else {
                    dispatchPageEvent(webView, "KgsMouseEnd", localX, localY, mouseButton);
                }
                mouseButton = 0;
                break;
            case MotionEvent.ACTION_HOVER_ENTER:
            case MotionEvent.ACTION_HOVER_MOVE:
                mouseHoverX = localX;
                mouseHoverY = localY;
                mouseHoverAt = now;
                break;
            case MotionEvent.ACTION_SCROLL: {
                mouseHoverX = localX;
                mouseHoverY = localY;
                mouseHoverAt = now;
                // Один щелчок колеса — как 100 пикселей прокрутки в браузере.
                float scroll = ev.getAxisValue(MotionEvent.AXIS_VSCROLL);
                if (scroll != 0f) dispatchPageWheel(webView, localX, localY, scroll * 100f);
                break;
            }
            default:
                break;
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        recordMouseEvent(ev);
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent ev) {
        recordMouseEvent(ev);
        return super.dispatchGenericMotionEvent(ev);
    }

    private class SystemBars {
        @JavascriptInterface
        public void setColor(String hex) {
            int color;
            try { color = Color.parseColor(hex); }
            catch (IllegalArgumentException e) { return; }
            final int barColor = color;
            runOnUiThread(() -> {
                getWindow().setStatusBarColor(barColor);
                getWindow().setNavigationBarColor(barColor);
                getWindow().setBackgroundDrawable(new ColorDrawable(barColor));
            });
        }
    }

    private static final int DIAGNOSTICS_MAX_CHROMIUM = 80;
    private TextView diagnosticsView;

    private void installDiagnostics(WebView webView) {
        // Диагностический оверлей нужен только для отладки на проблемных WebView.
        // В релизе он не должен перекрывать интерфейс, если страница не отрисовалась.
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0) return;
        final int chromium = chromiumMajor(webView.getSettings().getUserAgentString());
        if (chromium <= 0 || chromium >= DIAGNOSTICS_MAX_CHROMIUM
                || !(webView.getParent() instanceof ViewGroup)) return;
        TextView view = new TextView(this);
        view.setTextSize(13f);
        view.setTextColor(Color.parseColor("#f3f1e8"));
        view.setBackgroundColor(Color.parseColor("#e60a1713"));
        int pad = Math.round(12 * getResources().getDisplayMetrics().density);
        view.setPadding(pad, pad, pad, pad);
        view.setText(diagnosticsText(chromium, "проверяю WebGL2…"));
        ((ViewGroup) webView.getParent()).addView(view);
        diagnosticsView = view;
        probePage(webView, chromium, 2500);
        probePage(webView, chromium, 7000);
    }

    private void probePage(WebView webView, int chromium, long delayMs) {
        webView.postDelayed(() -> {
            if (diagnosticsView == null) return;
            webView.evaluateJavascript(
                "(function(){try{\n"
                    + "var c=document.createElement('canvas');\n"
                    + "var gl2=!!(window.WebGL2RenderingContext&&c.getContext('webgl2'));\n"
                    + "var app=document.getElementById('app');\n"
                    + "var kids=app?app.children.length:-1;\n"
                    + "return 'gl2='+(gl2?'1':'0')+';kids='+kids+';err='+(window.__kgLastError||'');\n"
                    + "}catch(e){return 'err='+e;}})()",
                value -> {
                    if (diagnosticsView == null) return;
                    String raw = value == null ? "" : value.replace("\"", "");
                    boolean drawn = raw.contains("kids=") && !raw.contains("kids=0") && !raw.contains("kids=-1");
                    String error = raw.contains(";err=") ? raw.substring(raw.indexOf(";err=") + 5) : "";
                    diagnosticsView.setText(diagnosticsText(chromium,
                        "WebGL2: " + (raw.contains("gl2=1") ? "да" : "нет")
                            + (drawn ? " · приложение отрисовалось" : "")
                            + (error.isEmpty() ? "" : "\nОшибка: " + error)));
                    if (drawn) diagnosticsView.postDelayed(this::removeDiagnostics, 6000);
                });
        }, delayMs);
    }

    private String diagnosticsText(int chromium, String details) {
        return "WebView: " + currentWebViewPackage() + " · Android " + Build.VERSION.RELEASE
            + "\nChromium " + chromium + " · " + details;
    }

    private void removeDiagnostics() {
        if (diagnosticsView == null) return;
        ViewGroup parent = (ViewGroup) diagnosticsView.getParent();
        if (parent != null) parent.removeView(diagnosticsView);
        diagnosticsView = null;
    }

    private static String currentWebViewPackage() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PackageInfo info = WebView.getCurrentWebViewPackage();
            if (info != null) {
                String version = info.versionName == null ? "" : " " + info.versionName;
                return info.packageName + version;
            }
        }
        return "неизвестно";
    }

    private static int chromiumMajor(String userAgent) {
        if (userAgent == null) return 0;
        Matcher matcher = Pattern.compile("Chrome/(\\d+)").matcher(userAgent);
        if (!matcher.find()) return 0;
        try { return Integer.parseInt(matcher.group(1)); }
        catch (NumberFormatException e) { return 0; }
    }

    private void clearStaleWebCache() {
        try {
            android.content.SharedPreferences prefs = getSharedPreferences("kgsport", MODE_PRIVATE);
            int versionCode = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
            if (prefs.getInt("webVersion", 0) == versionCode) return;
            File root = new File(getFilesDir().getParentFile(), "app_webview");
            deleteRecursively(new File(root, "Default/Service Worker"));
            deleteRecursively(new File(root, "Default/Cache"));
            deleteRecursively(new File(root, "Default/Code Cache"));
            prefs.edit().putInt("webVersion", versionCode).apply();
        } catch (Exception ignored) { }
    }

    private static void deleteRecursively(File target) {
        File[] children = target.listFiles();
        if (children != null) {
            for (File child : children) deleteRecursively(child);
        }
        target.delete();
    }

    private static final int REQUEST_WRITE_DOWNLOADS = 4211;
    private String pendingDownloadUrl;
    private String pendingDownloadDisposition;

    /**
     * Android 6–9 пишут в общую папку «Загрузки» только с выданным в рантайме
     * WRITE_EXTERNAL_STORAGE: спрашиваем разрешение, а без него отдаём файл
     * через FileProvider (диалог «Поделиться»).
     */
    private void saveDownload(String url, String contentDisposition) {
        if (needsLegacyWritePermission()) {
            pendingDownloadUrl = url;
            pendingDownloadDisposition = contentDisposition;
            runOnUiThread(() -> ActivityCompat.requestPermissions(
                this,
                new String[] { Manifest.permission.WRITE_EXTERNAL_STORAGE },
                REQUEST_WRITE_DOWNLOADS
            ));
            return;
        }
        storeDownload(url, contentDisposition);
    }

    private boolean needsLegacyWritePermission() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
            && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
            && ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_WRITE_DOWNLOADS) return;
        String url = pendingDownloadUrl;
        String contentDisposition = pendingDownloadDisposition;
        pendingDownloadUrl = null;
        pendingDownloadDisposition = null;
        if (url == null) return;
        boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        new Thread(() -> {
            if (granted) storeDownload(url, contentDisposition);
            else shareDownload(url, contentDisposition);
        }).start();
    }

    @SuppressWarnings("deprecation") // getExternalStoragePublicDirectory используется только на Android <= 9
    private void storeDownload(String url, String contentDisposition) {
        String fileName = fileNameFrom(url, contentDisposition);
        String mime = mimeTypeFor(fileName);
        try {
            String storedName;
            String where;
            try (InputStream src = openStream(url)) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    storedName = saveToMediaStore(src, fileName, mime);
                    where = "Загрузки";
                } else {
                    // Android 9 и ниже: пишем в публичную папку «Загрузки», чтобы файл
                    // был виден в файловом менеджере, а не в приватном каталоге приложения.
                    File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                    if (dir == null) throw new IOException("Недоступна папка загрузок");
                    if (!dir.exists() && !dir.mkdirs()) throw new IOException("Не удалось создать папку");
                    File file = new File(dir, fileName);
                    try (OutputStream dst = new FileOutputStream(file)) { copy(src, dst); }
                    storedName = file.getName();
                    where = "Загрузки";
                }
            }
            toast("Файл сохранён: " + storedName + " (" + where + ")");
        } catch (Exception e) {
            toast("Не удалось сохранить " + fileName);
        }
    }

    /** Без разрешения на запись отдаём файл из кэша через системный диалог. */
    private void shareDownload(String url, String contentDisposition) {
        String fileName = fileNameFrom(url, contentDisposition);
        try {
            File dir = new File(getCacheDir(), "downloads");
            if (!dir.exists() && !dir.mkdirs()) throw new IOException("Не удалось создать папку");
            File file = new File(dir, fileName);
            try (InputStream src = openStream(url); OutputStream dst = new FileOutputStream(file)) {
                copy(src, dst);
            }
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", file);
            Intent send = new Intent(Intent.ACTION_SEND)
                .setType(mimeTypeFor(fileName))
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            runOnUiThread(() -> {
                // startActivity выполняется уже после try/catch, поэтому ловим
                // отсутствие обработчиков отдельно: на TV их может не быть.
                try {
                    startActivity(Intent.createChooser(send, "Сохранить трек"));
                } catch (Exception e) {
                    toast("Не удалось открыть «Поделиться»: " + fileName);
                    return;
                }
                toast("Файл готов: " + fileName);
            });
        } catch (Exception e) {
            toast("Не удалось сохранить " + fileName);
        }
    }

    private String saveToMediaStore(InputStream src, String fileName, String mime) throws IOException {
        ContentResolver resolver = getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("Не удалось создать файл");
        try {
            OutputStream raw = resolver.openOutputStream(uri);
            if (raw == null) throw new IOException("Нет потока записи");
            try (OutputStream dst = raw) { copy(src, dst); }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(uri, done, null, null);
        } catch (IOException e) {
            resolver.delete(uri, null, null);
            throw e;
        }
        String stored = displayName(uri);
        if (stored != null && !fileName.equals(stored)) {
            ContentValues fix = new ContentValues();
            fix.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            resolver.update(uri, fix, null, null);
            String repaired = displayName(uri);
            if (repaired != null) stored = repaired;
        }
        return stored != null ? stored : fileName;
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(
                uri, new String[] { MediaStore.MediaColumns.DISPLAY_NAME }, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) return cursor.getString(0);
        } catch (Exception ignored) { }
        return null;
    }

    private InputStream openStream(String url) throws IOException {
        Uri uri = Uri.parse(url);
        String host = uri.getHost();
        if ("localhost".equals(host) || "127.0.0.1".equals(host)) {
            String path = uri.getPath();
            if (path == null || path.contains("..")) throw new IOException("Некорректный путь");
            return getAssets().open("public" + path);
        }
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(30_000);
        String cookie = CookieManager.getInstance().getCookie(url);
        if (cookie != null) connection.setRequestProperty("Cookie", cookie);
        try {
            connection.connect();
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
            return connection.getInputStream();
        } catch (IOException e) {
            connection.disconnect();
            throw e;
        }
    }

    private static String fileNameFrom(String url, String contentDisposition) {
        String name = fileNameFromDisposition(contentDisposition);
        if (name == null || name.isEmpty()) {
            // getLastPathSegment уже отдаёт раскодированный сегмент: повторный
            // URLDecoder.decode ломал имена с «%» (IllegalArgumentException).
            String segment = Uri.parse(url).getLastPathSegment();
            if (segment != null) name = segment;
        }
        if (name == null || name.isEmpty()) name = "track.gpx";
        return name.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    /**
     * Имя из Content-Disposition. Понимает filename*=UTF-8''… (RFC 5987) и
     * отбрасывает хвостовые параметры после ';', иначе они попадали в имя файла.
     */
    private static String fileNameFromDisposition(String contentDisposition) {
        if (contentDisposition == null) return null;
        String lower = contentDisposition.toLowerCase();
        int extended = lower.indexOf("filename*=");
        if (extended >= 0) {
            String value = parameterAt(contentDisposition, extended + "filename*=".length());
            int marker = value.indexOf("''");
            if (marker > 0) value = value.substring(marker + 2);
            return Uri.decode(value);
        }
        int plain = lower.indexOf("filename=");
        if (plain < 0) return null;
        String value = parameterAt(contentDisposition, plain + "filename=".length());
        if (value.length() > 1 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }
        return value;
    }

    /** Значение параметра заголовка: до ';' либо до закрывающей кавычки. */
    private static String parameterAt(String source, int from) {
        String rest = source.substring(from).trim();
        if (rest.startsWith("\"")) {
            int end = rest.indexOf('"', 1);
            if (end > 0) return rest.substring(1, end);
        }
        int semi = rest.indexOf(';');
        return (semi >= 0 ? rest.substring(0, semi) : rest).trim();
    }

    private static String mimeTypeFor(String fileName) {
        int dot = fileName.lastIndexOf('.');
        String extension = dot >= 0 ? fileName.substring(dot + 1).toLowerCase() : "";
        if ("gpx".equals(extension)) return "application/gpx+xml";
        if ("kml".equals(extension)) return "application/vnd.google-earth.kml+xml";
        String guessed = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
        return guessed != null ? guessed : "application/octet-stream";
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        out.flush();
    }

    @Override
    public void onDestroy() {
        removeDiagnostics();
        mouseWebView = null;
        super.onDestroy();
    }

    private void toast(String message) {
        runOnUiThread(() -> Toast.makeText(getApplicationContext(), message, Toast.LENGTH_LONG).show());
    }
}