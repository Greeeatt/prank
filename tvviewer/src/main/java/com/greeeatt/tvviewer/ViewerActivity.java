package com.greeeatt.tvviewer;

import android.app.Activity;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.regex.Pattern;

/** Minimal ADB-launched WebView host for one user-controlled local HTML session. */
public final class ViewerActivity extends Activity {
    public static final String EXTRA_URL = "url";
    private static final Pattern TOKEN_PATH =
            Pattern.compile("^/[A-Za-z0-9_-]{24,64}/?$");

    private WebView webView;
    private String allowedOrigin;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.rgb(13, 17, 23));
        getWindow().setNavigationBarColor(Color.rgb(13, 17, 23));
        getWindow().setBackgroundDrawableResource(android.R.color.black);
        applyImmersiveMode();

        String url = getIntent().getStringExtra(EXTRA_URL);
        Uri uri = url == null ? null : Uri.parse(url);
        if (!isAllowedSessionUrl(uri)) {
            showErrorAndFinish("Неверная или недоступная локальная сессия.");
            return;
        }

        allowedOrigin = originOf(uri);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(13, 17, 23));
        webView = new WebView(this);
        webView.setBackgroundColor(Color.rgb(13, 17, 23));
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setVerticalScrollBarEnabled(false);
        webView.setHorizontalScrollBarEnabled(false);
        webView.setFocusable(true);
        webView.setFocusableInTouchMode(false);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setSafeBrowsingEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        CookieManager.getInstance().setAcceptCookie(false);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false);

        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri target = request.getUrl();
                return !allowedOrigin.equals(originOf(target));
            }

            @Override
            public void onPageFinished(WebView view, String loadedUrl) {
                if (!allowedOrigin.equals(originOf(Uri.parse(loadedUrl)))) {
                    finish();
                    return;
                }
                applyImmersiveMode();
            }
        });

        root.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
        ));
        setContentView(root);
        webView.loadUrl(uri.toString());
    }

    private boolean isAllowedSessionUrl(Uri uri) {
        if (uri == null) return false;
        if (!"http".equalsIgnoreCase(uri.getScheme())) return false;
        if (uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) return false;
        if (uri.getPort() < 1024 || uri.getPort() > 65535) return false;
        String path = uri.getPath();
        if (path == null || !TOKEN_PATH.matcher(path).matches()) return false;
        String host = uri.getHost();
        if (host == null || !host.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) return false;
        try {
            InetAddress address = InetAddress.getByName(host);
            if (!(address instanceof Inet4Address)) return false;
            byte[] b = address.getAddress();
            int a = b[0] & 0xff;
            int second = b[1] & 0xff;
            return a == 10 ||
                    (a == 172 && second >= 16 && second <= 31) ||
                    (a == 192 && second == 168) ||
                    a == 127;
        } catch (Exception ignored) {
            return false;
        }
    }

    private String originOf(Uri uri) {
        return uri.getScheme() + "://" + uri.getHost() + ":" + uri.getPort();
    }

    private void applyImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                );
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                    View.SYSTEM_UI_FLAG_FULLSCREEN |
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            );
        }
    }

    private void showErrorAndFinish(String message) {
        TextView text = new TextView(this);
        text.setText(message);
        text.setTextColor(Color.WHITE);
        text.setTextSize(20);
        text.setGravity(android.view.Gravity.CENTER);
        text.setBackgroundColor(Color.rgb(13, 17, 23));
        setContentView(text);
        text.postDelayed(this::finish, 2500);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyImmersiveMode();
    }

    @Override
    public void onBackPressed() {
        finish();
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.stopLoading();
            webView.setWebChromeClient(null);
            webView.setWebViewClient(null);
            webView.loadUrl("about:blank");
            webView.removeAllViews();
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
