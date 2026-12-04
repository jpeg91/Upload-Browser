package local.uploadbrowser;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;

/**
 * The door for links and shares from other apps. It has no screen: it passes the link to the
 * private window if one is open (so opening a link never ends a private session), otherwise to
 * the normal window, and closes at once.
 */
public class LinkActivity extends Activity {
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Intent incoming = getIntent();
        if (incoming != null) {
            Intent forward = new Intent(incoming);
            forward.setComponent(new ComponentName(this,
                    PrivateActivity.isOpen(this) ? PrivateActivity.class : MainActivity.class));
            forward.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                startActivity(forward);
            } catch (ActivityNotFoundException | SecurityException ignored) {
                // nothing sensible to do: the link is dropped
            }
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
