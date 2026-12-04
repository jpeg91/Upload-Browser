package local.uploadbrowser;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.webkit.WebView;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * The private window. It is the same browser, but the manifest runs it in its own process, and
 * that process keeps its WebView data (cookies, cache, site storage) in a folder of its own. The
 * folder is emptied when the window starts and again when it closes, so nothing carries over.
 * It sits in the same task as the normal window, so the app looks as if it simply switched mode.
 */
public class PrivateActivity extends MainActivity {
    private static final String OPEN_MARKER = "private-window-open";
    private static boolean started; // once per process, before the first WebView exists

    /**
     * True while a private window is open. LinkActivity (in the normal process) uses this to send
     * links from other apps to the private window. The marker file says a window was opened and
     * not closed; the running process check guards against a marker left by a killed process.
     */
    static boolean isOpen(Context context) {
        if (!new File(context.getFilesDir(), OPEN_MARKER).exists()) return false;
        ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        List<ActivityManager.RunningAppProcessInfo> running =
                manager == null ? null : manager.getRunningAppProcesses();
        if (running == null) return false;
        String ours = context.getPackageName() + ":private";
        for (ActivityManager.RunningAppProcessInfo info : running) {
            if (ours.equals(info.processName)) return true;
        }
        return false;
    }

    @Override
    protected boolean isPrivate() {
        return true;
    }

    @Override
    protected void onCreate(Bundle saved) {
        if (!started) {
            started = true;
            // Must come before this process creates any WebView. Needs Android 9 or newer, which
            // is why the menu only offers the private window from there.
            if (Build.VERSION.SDK_INT >= 28) WebView.setDataDirectorySuffix("private");
            wipe(this); // in case the last private session was killed before it could tidy up
        }
        super.onCreate(saved);
        try {
            new File(getFilesDir(), OPEN_MARKER).createNewFile();
        } catch (IOException ignored) {
            // then links from other apps go to the normal window
        }
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false); // blank app-switcher preview
    }

    // Before Android 13 the app-switcher preview cannot be switched off directly. Marking the window
    // secure while we are in the background blanks it, and screenshots still work while we are in front.
    @Override
    protected void onPause() {
        if (Build.VERSION.SDK_INT < 33) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Build.VERSION.SDK_INT < 33) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    @Override
    protected void closePrivateWindow() {
        clearBrowsingData();
        finish();
        overridePendingTransition(0, 0); // back to the normal window with no animation
    }

    @Override
    protected void onDestroy() {
        boolean ending = isFinishing();
        super.onDestroy();
        if (ending) {
            new File(getFilesDir(), OPEN_MARKER).delete();
            wipe(this);
            // Stop this process so nothing of the session stays in memory.
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    android.os.Process.killProcess(android.os.Process.myPid());
                }
            }, 300);
        }
    }

    /** Deletes the private WebView folders. The normal window's folders never contain "private". */
    private static void wipe(Context context) {
        File data = context.getFilesDir().getParentFile();
        deleteMatching(data);
        deleteMatching(context.getCacheDir());
    }

    private static void deleteMatching(File parent) {
        File[] children = parent == null ? null : parent.listFiles();
        if (children == null) return;
        for (File child : children) {
            String name = child.getName().toLowerCase(Locale.ROOT);
            if (name.contains("webview") && name.contains("private")) deleteTree(child);
        }
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        file.delete();
    }
}
