# Upload Browser

A tiny WebView browser whose file picker is drawn inside the app, so the page
stays in the foreground while you choose a file. Android 7.0 or newer.

## Setup
1. Install the signed APK.
2. Allow file access when asked. With root you can instead run (Android 11+):
   `su -c "appops set --uid local.uploadbrowser MANAGE_EXTERNAL_STORAGE allow"`
3. Type an address, or "Share" a page to Upload Browser from your usual browser.

## Limits
- Separate logins and cookies from your other browsers.
- No tabs, downloads, fullscreen video, camera capture or folder upload.
- No thumbnails in the picker. Hidden (dot) files are not listed.
- Android/data and Android/obb are not accessible.
- Some sign-in pages (Google's, for one) refuse to work in a WebView.
- Third-party cookies are allowed, so that embedded logins and upload widgets work.

## Building on GitHub
Every push builds the APK. Download it from the run's page under Actions,
in the "UploadBrowser" artifact. You can also start a run by hand there.

Without secrets the APK is unsigned. Sign it yourself before installing:

    apksigner sign --ks my.keystore --out UploadBrowser.apk UploadBrowser-unsigned.apk

To have Actions sign it, create a key if you don't have one:

    keytool -genkeypair -keystore my.keystore -alias mine -keyalg RSA -keysize 4096 -validity 10000

Then add these under Settings > Secrets and variables > Actions:

| Secret              | Value                                       |
|---------------------|---------------------------------------------|
| `KEYSTORE_BASE64`   | output of `base64 -w0 my.keystore`          |
| `KEYSTORE_PASSWORD` | the keystore password                       |
| `KEY_ALIAS`         | `mine`, or your alias                       |
| `KEY_PASSWORD`      | only if it differs from the keystore's      |

Never commit the keystore.

## Building locally
    ANDROID_HOME=/path/to/sdk ./build.sh
