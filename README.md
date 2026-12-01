# Upload Browser

A tiny WebView browser whose file picker is drawn inside the app, so the page
stays in the foreground while you choose a file. Android 7.0 or newer.

## Setup
1. Install the APK.
2. Allow file access when asked.
3. Type an address, or "Share" a page to Upload Browser from your usual browser.

## Limits
- Separate logins and cookies from your other browsers.
- No tabs, downloads, fullscreen video, camera capture or folder upload. Very basic WebView browser.
- No thumbnails in the picker. Hidden (dot) files are not listed.
- Android/data and Android/obb are not accessible.
- Some sign-in pages (Google's, for one) refuse to work in a WebView.
- Third-party cookies are allowed, so that embedded logins and upload widgets work.

## Building locally
    ANDROID_HOME=/path/to/sdk ./build.sh
