package com.hamsa.app;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.net.Uri;
import android.os.*;
import android.webkit.*;
import android.webkit.CookieManager;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.util.*;
import org.json.*;

public class MainActivity extends Activity {
    private static final String INSTALL = "com.hamsa.app.INSTALL";
    private WebView web;
    private ValueCallback<Uri[]> filePick;
    private PermissionRequest pending;
    private String server;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        web.setFitsSystemWindows(true);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                if (sameOrigin(r.getUrl())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl())); }
                catch (ActivityNotFoundException e) { toast("مفيش تطبيق يفتح اللينك ده"); }
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(PermissionRequest r) {
                runOnUiThread(() -> {
                    if (!sameOrigin(r.getOrigin())) { r.deny(); return; }
                    List<String> need = new ArrayList<>();
                    for (String res : r.getResources()) {
                        String p = permissionFor(res);
                        if (p != null && checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
                    }
                    if (need.isEmpty()) { grant(r); return; }
                    if (pending != null) pending.deny();
                    pending = r;
                    requestPermissions(need.toArray(new String[0]), 1);
                });
            }

            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (filePick != null) filePick.onReceiveValue(null);
                filePick = cb;
                try { startActivityForResult(p.createIntent(), 2); }
                catch (ActivityNotFoundException e) { filePick = null; return false; }
                return true;
            }
        });

        web.setDownloadListener((url, agent, disposition, mime, length) -> {
            Uri u = Uri.parse(url);
            if (!sameOrigin(u)) return;
            String name = URLUtil.guessFileName(url, disposition, mime);
            DownloadManager.Request q = new DownloadManager.Request(u);
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null) q.addRequestHeader("Cookie", cookie);
            q.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            if (Build.VERSION.SDK_INT >= 29) q.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            else q.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, name);
            getSystemService(DownloadManager.class).enqueue(q);
            toast("بيتم التنزيل: " + name);
        });

        server = prefs().getString("server", BuildConfig.SERVER);
        if (!handleLink(getIntent())) {
            if (server.isEmpty()) askServer(); else web.loadUrl(server);
        }
        checkUpdate();
    }

    private SharedPreferences prefs() { return getSharedPreferences("app", MODE_PRIVATE); }

    private void toast(String t) { Toast.makeText(this, t, Toast.LENGTH_LONG).show(); }

    private boolean sameOrigin(Uri u) {
        Uri s = Uri.parse(server);
        return "https".equals(u.getScheme()) && u.getHost() != null
                && u.getHost().equalsIgnoreCase(s.getHost()) && u.getPort() == s.getPort();
    }

    private boolean setServer(String url) {
        url = url.trim();
        Uri u = Uri.parse(url);
        if (!"https".equals(u.getScheme()) || u.getHost() == null) {
            toast("العنوان لازم يبدأ بـ https://");
            return false;
        }
        server = url;
        prefs().edit().putString("server", url).apply();
        web.loadUrl(url);
        return true;
    }

    private void askServer() {
        EditText in = new EditText(this);
        in.setHint("https://name-space.hf.space");
        AlertDialog d = new AlertDialog.Builder(this).setTitle("عنوان السيرفر").setView(in)
                .setCancelable(false).setPositiveButton("دخول", null).show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (setServer(in.getText().toString())) d.dismiss();
        });
    }

    // hamsa://join?server=https://...
    private boolean handleLink(Intent i) {
        Uri u = i == null ? null : i.getData();
        if (u == null || !"hamsa".equals(u.getScheme())) return false;
        String url = u.getQueryParameter("server");
        if (url == null) return false;
        new AlertDialog.Builder(this).setTitle("الاتصال بالسيرفر ده؟").setMessage(url)
                .setPositiveButton("اتصال", (d, w) -> setServer(url))
                .setNegativeButton("إلغاء", (d, w) -> {
                    if (web.getUrl() == null) { if (server.isEmpty()) askServer(); else web.loadUrl(server); }
                })
                .setCancelable(false).show();
        return true;
    }

    private static String permissionFor(String res) {
        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)) return Manifest.permission.RECORD_AUDIO;
        if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res)) return Manifest.permission.CAMERA;
        return null;
    }

    private void grant(PermissionRequest r) {
        List<String> ok = new ArrayList<>();
        for (String res : r.getResources()) {
            String p = permissionFor(res);
            if (p != null && checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) ok.add(res);
        }
        if (ok.isEmpty()) r.deny(); else r.grant(ok.toArray(new String[0]));
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] res) {
        if (code == 1 && pending != null) { grant(pending); pending = null; }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        if (code == 2 && filePick != null) {
            filePick.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            filePick = null;
        }
    }

    private void checkUpdate() {
        new Thread(() -> {
            try {
                JSONObject rel = new JSONObject(new String(
                        read(open("https://api.github.com/repos/" + BuildConfig.REPO + "/releases/latest")), "UTF-8"));
                int latest = Integer.parseInt(rel.getString("tag_name").substring(1));
                if (latest <= BuildConfig.VERSION_CODE) return;
                String url = rel.getJSONArray("assets").getJSONObject(0).getString("browser_download_url");
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    new AlertDialog.Builder(this).setTitle("فيه تحديث جديد")
                            .setPositiveButton("تحديث", (d, w) -> install(url))
                            .setNegativeButton("بعدين", null).show();
                });
            } catch (Exception ignored) { }
        }).start();
    }

    private void install(String url) {
        if (!getPackageManager().canRequestPackageInstalls()) {
            toast("اسمح للتطبيق بالتثبيت، وبعدين اقفله وافتحه تاني");
            startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        toast("بينزل التحديث...");
        new Thread(() -> {
            try {
                PackageInstaller pi = getPackageManager().getPackageInstaller();
                int id = pi.createSession(new PackageInstaller.SessionParams(
                        PackageInstaller.SessionParams.MODE_FULL_INSTALL));
                try (PackageInstaller.Session session = pi.openSession(id)) {
                    try (InputStream in = open(url); OutputStream out = session.openWrite("app", 0, -1)) {
                        copy(in, out);
                        session.fsync(out);
                    }
                    Intent done = new Intent(this, MainActivity.class).setAction(INSTALL);
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT
                            | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                    session.commit(PendingIntent.getActivity(this, 0, done, flags).getIntentSender());
                }
            } catch (Exception e) {
                runOnUiThread(() -> toast("التحديث فشل: " + e.getMessage()));
            }
        }).start();
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (INSTALL.equals(i.getAction())) {
            int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1);
            Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION && confirm != null) startActivity(confirm);
            else if (status != PackageInstaller.STATUS_SUCCESS) toast("التثبيت ما تمش");
        } else handleLink(i);
    }

    private static InputStream open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        return c.getInputStream();
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
    }

    private static byte[] read(InputStream in) throws IOException {
        try (InputStream i = in; ByteArrayOutputStream o = new ByteArrayOutputStream()) {
            copy(i, o);
            return o.toByteArray();
        }
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack(); else moveTaskToBack(true);
    }
}
