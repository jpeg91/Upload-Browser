package local.uploadbrowser;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.util.Patterns;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.regex.Matcher;

public class MainActivity extends Activity {
    private LinearLayout root;
    private EditText address;
    private ProgressBar progress;
    private WebView web;
    private FilePicker picker;
    private String currentUrl;
    private long lastTouch; // Android 5 to 6 cannot tell a tapped link from a redirect, so we track taps

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        buildLayout();

        boolean restored = saved != null && web.restoreState(saved) != null;
        if (!restored) {
            String url = urlFrom(getIntent());
            if (url == null && saved != null) url = saved.getString("url");
            if (url != null) web.loadUrl(url);
            else address.requestFocus();
        } else {
            currentUrl = saved.getString("url");
            address.setText(currentUrl);
        }

        if (saved == null && !hasFileAccess()) askForFileAccess();
    }

    private void buildLayout() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(this);

        address = new EditText(this);
        address.setSingleLine(true);
        address.setHint("Address or search");
        address.setSelectAllOnFocus(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        address.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int action, KeyEvent event) {
                if (event != null && event.getAction() != KeyEvent.ACTION_DOWN) return true;
                go(address.getText().toString());
                return true;
            }
        });
        bar.addView(address, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        final Button menu = new Button(this, null, android.R.attr.borderlessButtonStyle);
        menu.setText("⋮");
        menu.setTextSize(22);
        menu.setContentDescription("Menu");
        menu.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showMenu(menu);
            }
        });
        bar.addView(menu, new LinearLayout.LayoutParams(dp(52), ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(bar);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setVisibility(View.INVISIBLE);
        root.addView(progress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        addWebView();
        setContentView(root);
    }

    private void addWebView() {
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setAllowFileAccess(false);
        // Some logins and upload widgets live in third-party frames.
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleLink(request.getUrl(), request.hasGesture()); // Android 7.0 and newer
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) { // Android 5 and 6
                return handleLink(Uri.parse(url), SystemClock.uptimeMillis() - lastTouch < 1500);
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                currentUrl = url;
                if (!address.hasFocus()) address.setText(url);
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // The page's process was killed. Replace the view instead of crashing.
                if (view != web) return true;
                closePicker();
                root.removeView(web);
                web.destroy();
                addWebView();
                if (currentUrl != null) web.loadUrl(currentUrl);
                toast("Page process was killed, reloading");
                return true;
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int percent) {
                progress.setProgress(percent);
                progress.setVisibility(percent < 100 ? View.VISIBLE : View.INVISIBLE);
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                    FileChooserParams params) {
                closePicker();
                if (!hasFileAccess()) {
                    // The callback must always be answered, or the page's button stops working.
                    callback.onReceiveValue(null);
                    askForFileAccess();
                    return true;
                }
                boolean multiple = params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE;
                picker = new FilePicker(MainActivity.this, multiple, params.getAcceptTypes(), callback);
                picker.show();
                return true;
            }
        });

        if (Build.VERSION.SDK_INT < 24) {
            web.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    lastTouch = SystemClock.uptimeMillis();
                    return false; // never consume the touch
                }
            });
        }

        root.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
    }

    /** Returns true if the app handled the link itself, false to let the WebView load it. */
    private boolean handleLink(Uri uri, boolean tapped) {
        String scheme = String.valueOf(uri.getScheme()).toLowerCase(java.util.Locale.ROOT);
        if (scheme.equals("http") || scheme.equals("https")) return false;
        if (tapped && (scheme.equals("mailto") || scheme.equals("tel")
                || scheme.equals("sms") || scheme.equals("market"))) {
            start(new Intent(Intent.ACTION_VIEW, uri));
        }
        return true;
    }

    private void showMenu(View anchor) {
        PopupMenu popup = new PopupMenu(this, anchor);
        Menu m = popup.getMenu();
        m.add(0, 1, 0, "Reload");
        m.add(0, 2, 0, "Forward").setEnabled(web.canGoForward());
        m.add(0, 3, 0, "Share link").setEnabled(currentUrl != null);
        m.add(0, 4, 0, "File access");
        popup.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem item) {
                switch (item.getItemId()) {
                    case 1:
                        web.reload();
                        break;
                    case 2:
                        web.goForward();
                        break;
                    case 3:
                        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(Intent.EXTRA_TEXT, currentUrl);
                        start(Intent.createChooser(send, "Share link"));
                        break;
                    default:
                        if (hasFileAccess()) toast("File access already allowed");
                        else askForFileAccess();
                }
                return true;
            }
        });
        popup.show();
    }

    private void go(String input) {
        String text = input.trim();
        if (text.isEmpty()) return;
        String url;
        if (text.matches("(?i)^https?://.*")) url = text;
        else if (!text.contains(" ") && (text.contains(".") || text.startsWith("localhost"))) url = "https://" + text;
        else url = "https://duckduckgo.com/?q=" + Uri.encode(text);
        InputMethodManager keyboard = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        keyboard.hideSoftInputFromWindow(address.getWindowToken(), 0);
        address.clearFocus();
        address.setText(url);
        web.requestFocus();
        web.loadUrl(url);
    }

    /** Returns the http(s) link carried by a "view" or "share" intent, if any. */
    private static String urlFrom(Intent intent) {
        if (intent == null) return null;
        if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            String url = intent.getData().toString();
            return url.matches("(?i)^https?://.*") ? url : null;
        }
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if (text == null) return null;
            Matcher found = Patterns.WEB_URL.matcher(text);
            while (found.find()) {
                String url = found.group();
                if (url.matches("(?i)^https?://.*")) return url;
            }
        }
        return null;
    }

    private boolean hasFileAccess() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        if (Build.VERSION.SDK_INT < 23) return true; // granted at install time
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void askForFileAccess() {
        new AlertDialog.Builder(this)
                .setTitle("File access needed")
                .setMessage("The built-in file picker needs permission to read your files. "
                        + "Allow it once, then tap the website's upload button again.")
                .setNegativeButton("Not now", null)
                .setPositiveButton("Allow", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (Build.VERSION.SDK_INT >= 30) {
                            Intent own = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:" + getPackageName()));
                            try {
                                startActivity(own);
                            } catch (ActivityNotFoundException e) {
                                start(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                            }
                        } else {
                            requestPermissions(new String[] {Manifest.permission.READ_EXTERNAL_STORAGE}, 1);
                        }
                    }
                })
                .show();
    }

    private void closePicker() {
        if (picker != null) {
            picker.cancel();
            picker = null;
        }
    }

    private void start(Intent intent) {
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            toast("No app can open that");
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String url = urlFrom(intent);
        if (url != null) {
            closePicker();
            address.clearFocus();
            web.loadUrl(url);
        }
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else moveTaskToBack(true); // keep the page alive rather than closing it
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
        out.putString("url", currentUrl);
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) FilePicker.clearCache(); // drop thumbnails when we leave the screen
    }

    @Override
    protected void onPause() {
        CookieManager.getInstance().flush();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        closePicker();
        root.removeView(web);
        web.destroy();
        super.onDestroy();
    }
}
