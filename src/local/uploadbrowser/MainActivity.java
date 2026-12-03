package local.uploadbrowser;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.util.Patterns;
import android.view.Gravity;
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
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;
import java.util.regex.Matcher;

public class MainActivity extends Activity {
    // Browser modes. The order matches MODE_NAMES, which is the order of the list on screen.
    private static final int MODE_DEFAULT = 0;
    private static final int MODE_DESKTOP_CHROME = 1;
    private static final int MODE_ANDROID_CHROME = 2;
    private static final int MODE_DESKTOP_FIREFOX = 3;
    private static final int MODE_IPHONE_SAFARI = 4;
    private static final int MODE_CUSTOM = 5;
    private static final String[] MODE_NAMES = {"Default (WebView)", "Desktop Chrome (Windows)",
            "Android Chrome", "Desktop Firefox", "iPhone Safari", "Custom..."};
    private static final String[] CHIP_NAMES = {"", "Desktop Chrome", "Android Chrome",
            "Desktop Firefox", "iPhone Safari", "Custom UA"};

    // Update these now and then so sites see a current browser version.
    private static final String UA_DESKTOP_CHROME =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
            + "Chrome/158.0.0.0 Safari/537.36";
    private static final String UA_ANDROID_CHROME =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) "
            + "Chrome/158.0.0.0 Mobile Safari/537.36";
    private static final String UA_DESKTOP_FIREFOX =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:161.0) Gecko/20100101 Firefox/161.0";
    private static final String UA_IPHONE_SAFARI =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_7 like Mac OS X) AppleWebKit/605.1.15 "
            + "(KHTML, like Gecko) Version/26.6 Mobile/15E148 Safari/604.1";

    // Desktop modes lay the page out at this width (then it is scaled down to fit the screen).
    private static final int DESKTOP_WIDTH = 1024;
    private static final String DESKTOP_VIEWPORT_JS = "(function(){"
            + "var m=document.querySelector('meta[name=viewport]');"
            + "if(!m){m=document.createElement('meta');m.name='viewport';"
            + "(document.head||document.documentElement).appendChild(m);}"
            + "m.setAttribute('content','width=" + DESKTOP_WIDTH + "');})();";

    // Themes. "System" follows the phone's light/dark setting; the others are fixed.
    private static final int THEME_SYSTEM = 0;
    private static final int THEME_LIGHT = 1;
    private static final int THEME_DARK = 2;
    private static final int THEME_BLACK = 3;
    private static final String[] THEME_NAMES = {"System", "Light", "Dark", "Pure black"};
    private static final int ACCENT = 0xFF00A9E0; // also set in res/values/themes.xml
    private static final int ACCENT_PRIVATE = 0xFFD6280B; // private window, also in themes.xml

    private static final String PREFS = "settings";
    private static final String KEY_THEME = "theme";
    private static final String KEY_MODE = "browser_mode";
    private static final String KEY_CUSTOM_UA = "custom_user_agent";

    private LinearLayout root;
    private EditText address;
    private TextView chip;
    private SharedPreferences prefs;
    private int mode;
    private String customUa = ""; // the saved custom user agent (not saved from a private window)
    private int themeSetting; // what the user chose, including System
    private int appliedTheme; // what is actually showing: THEME_LIGHT, THEME_DARK or THEME_BLACK
    private ProgressBar progress;
    private WebView web;
    private FilePicker picker;
    private String currentUrl;
    private long lastTouch; // Android 5 to 6 cannot tell a tapped link from a redirect, so we track taps

    @Override
    protected void onCreate(Bundle saved) {
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        themeSetting = prefs.getInt(KEY_THEME, THEME_SYSTEM);
        if (themeSetting < 0 || themeSetting >= THEME_NAMES.length) themeSetting = THEME_SYSTEM;
        appliedTheme = resolveTheme();
        setTheme(themeStyle(appliedTheme)); // must happen before any view is created
        super.onCreate(saved);
        mode = prefs.getInt(KEY_MODE, MODE_DEFAULT);
        customUa = prefs.getString(KEY_CUSTOM_UA, "");
        if (mode < 0 || mode >= MODE_NAMES.length) mode = MODE_DEFAULT;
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

        // Shows the active browser mode, and only when it is not Default. Tap it to change mode.
        chip = new TextView(this);
        chip.setTextSize(12);
        chip.setSingleLine(true);
        chip.setTextColor(isPrivate() ? 0xFFFFFFFF : 0xFF000000);
        chip.setPadding(dp(10), dp(5), dp(10), dp(5));
        GradientDrawable chipBackground = new GradientDrawable();
        chipBackground.setColor(accent());
        chipBackground.setCornerRadius(dp(14));
        chip.setBackground(chipBackground);
        chip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showModeList();
            }
        });
        LinearLayout.LayoutParams chipParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipParams.gravity = Gravity.CENTER_VERTICAL;
        chipParams.leftMargin = dp(4);
        bar.addView(chip, chipParams);
        updateChip();

        final Button menu = new Button(this, null, android.R.attr.borderlessButtonStyle);
        menu.setText("///");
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
        // Dark pages only where a site offers its own dark mode: never darken pages by force.
        if (Build.VERSION.SDK_INT >= 29) s.setForceDark(WebSettings.FORCE_DARK_OFF);
        s.setUserAgentString(userAgentFor(mode)); // null means the WebView's own default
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
            public void onPageFinished(WebView view, String url) {
                // Desktop modes: many pages say "width=device-width" in their viewport tag, which
                // would keep the phone layout even with a desktop user agent, so override it.
                if (desktopLayout()) view.evaluateJavascript(DESKTOP_VIEWPORT_JS, null);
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
                picker = new FilePicker(MainActivity.this, multiple, params.getAcceptTypes(), callback,
                        themeStyle(appliedTheme), appliedTheme != THEME_LIGHT, accent(), isPrivate());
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
        m.add(0, 5, 0, "Browser mode...");
        m.add(0, 6, 0, "Theme...");
        if (isPrivate()) {
            m.add(0, 7, 0, "Close private window");
        } else {
            m.add(0, 7, 0, Build.VERSION.SDK_INT >= 28 ? "Private window" : "Private window (Android 9+)")
                    .setEnabled(Build.VERSION.SDK_INT >= 28);
        }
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
                    case 5:
                        showModeList();
                        break;
                    case 6:
                        showThemeList();
                        break;
                    case 7:
                        if (isPrivate()) closePrivateWindow();
                        else openPrivateWindow();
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

    /** True in the private window (PrivateActivity), which runs in its own process. */
    protected boolean isPrivate() {
        return false;
    }

    private int accent() {
        return isPrivate() ? ACCENT_PRIVATE : ACCENT;
    }

    private void openPrivateWindow() {
        start(new Intent(this, PrivateActivity.class));
        overridePendingTransition(0, 0); // no slide: it should look like the app just switched
    }

    /** Only the private window does anything here. */
    protected void closePrivateWindow() {
    }

    /** Forgets everything this window's WebView holds. */
    protected void clearBrowsingData() {
        web.stopLoading();
        CookieManager cookies = CookieManager.getInstance();
        cookies.removeAllCookies(null);
        cookies.flush();
        WebStorage.getInstance().deleteAllData();
        web.clearCache(true);
        web.clearHistory();
        web.clearFormData();
    }

    private boolean systemDark() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Turns the chosen setting into the theme that should be showing right now. */
    private int resolveTheme() {
        if (themeSetting == THEME_SYSTEM) return systemDark() ? THEME_DARK : THEME_LIGHT;
        return themeSetting;
    }

    /** The style for a theme. The styles live in res/values/themes.xml. */
    private int themeStyle(int which) {
        String name = which == THEME_BLACK ? "AppBlack" : which == THEME_DARK ? "AppDark" : "AppLight";
        if (isPrivate()) name += "Private"; // same look, red accent
        int id = getResources().getIdentifier(name, "style", getPackageName());
        if (id != 0) return id;
        return which == THEME_LIGHT ? android.R.style.Theme_DeviceDefault_Light_NoActionBar
                : android.R.style.Theme_DeviceDefault_NoActionBar;
    }

    private void showThemeList() {
        new AlertDialog.Builder(this)
                .setTitle("Theme")
                .setSingleChoiceItems(THEME_NAMES, themeSetting, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        dialog.dismiss();
                        if (which != themeSetting) setThemeSetting(which);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void setThemeSetting(int which) {
        themeSetting = which;
        if (!isPrivate()) prefs.edit().putInt(KEY_THEME, which).apply();
        // The theme is applied when the activity is built, so rebuild it. The page comes back
        // through saveState/restoreState, the same way it does after Android reclaims memory.
        if (resolveTheme() != appliedTheme) recreate();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // We handle uiMode ourselves, so the phone switching light/dark does not restart us.
        if (themeSetting == THEME_SYSTEM && resolveTheme() != appliedTheme) recreate();
    }

    /** The user agent string for a mode, or null for the WebView's default. */
    private String userAgentFor(int which) {
        switch (which) {
            case MODE_DESKTOP_CHROME: return UA_DESKTOP_CHROME;
            case MODE_ANDROID_CHROME: return UA_ANDROID_CHROME;
            case MODE_DESKTOP_FIREFOX: return UA_DESKTOP_FIREFOX;
            case MODE_IPHONE_SAFARI: return UA_IPHONE_SAFARI;
            case MODE_CUSTOM:
                return customUa.isEmpty() ? null : customUa;
            default: return null;
        }
    }

    /** True when the page should be laid out at desktop width. */
    private boolean desktopLayout() {
        switch (mode) {
            case MODE_DESKTOP_CHROME:
            case MODE_DESKTOP_FIREFOX:
                return true;
            case MODE_CUSTOM:
                // A custom string counts as desktop unless it names a phone or tablet.
                String ua = customUa.toLowerCase(Locale.ROOT);
                return !ua.isEmpty() && !(ua.contains("mobile") || ua.contains("android")
                        || ua.contains("iphone") || ua.contains("ipad"));
            default:
                return false;
        }
    }

    private void updateChip() {
        boolean modeOn = mode != MODE_DEFAULT && !(mode == MODE_CUSTOM && userAgentFor(mode) == null);
        boolean on = modeOn || isPrivate();
        chip.setVisibility(on ? View.VISIBLE : View.GONE);
        if (on) {
            String text = modeOn ? CHIP_NAMES[mode] : "";
            if (isPrivate()) text = modeOn ? "Private · " + text : "Private";
            chip.setText(text);
            chip.setContentDescription((isPrivate() ? "Private window. " : "")
                    + (modeOn ? "Browser mode: " + MODE_NAMES[mode] + ". " : "")
                    + "Tap to change browser mode.");
        }
    }

    private void showModeList() {
        new AlertDialog.Builder(this)
                .setTitle("Browser mode")
                .setSingleChoiceItems(MODE_NAMES, mode, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        dialog.dismiss();
                        if (which == MODE_CUSTOM) askCustomUserAgent();
                        else if (which != mode) setMode(which);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void askCustomUserAgent() {
        final EditText input = new EditText(this);
        input.setHint("User agent string");
        input.setText(customUa);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setMaxLines(5);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
                .setTitle("Custom user agent")
                .setView(box)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Use", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String text = input.getText().toString().replaceAll("[\\r\\n]+", " ").trim();
                        if (text.isEmpty()) {
                            toast("Nothing entered");
                            return;
                        }
                        customUa = text;
                        if (!isPrivate()) prefs.edit().putString(KEY_CUSTOM_UA, text).apply();
                        setMode(MODE_CUSTOM);
                    }
                })
                .show();
    }

    private void setMode(int which) {
        mode = which;
        if (!isPrivate()) prefs.edit().putInt(KEY_MODE, mode).apply();
        web.getSettings().setUserAgentString(userAgentFor(mode));
        updateChip();
        web.reload(); // the new identity only applies once the page is loaded again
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
        else if (isPrivate()) closePrivateWindow(); // leaving a private window ends it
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
