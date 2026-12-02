# Upload Browser

A tiny WebView browser whose file picker is drawn inside the app, so the page
stays in the foreground while you choose a file. Android 5.0 or newer.

Android's normal file chooser opens as a separate screen, which pushes the browser into the background. On some phones that makes the page reload or lose the upload. Upload Browser avoids this by drawing its own file list as a dialog inside the browser's own activity, so the page never leaves the foreground.

## Setup
1. Install the signed APK.
2. Allow file access when asked. With root you can instead run (Android 11+):
   `su -c "appops set --uid local.uploadbrowser MANAGE_EXTERNAL_STORAGE allow"`
3. Type an address, or "Share" a page to Upload Browser from your usual browser.

## Limits
- Separate logins and cookies from your other browsers.
- No tabs, downloads, fullscreen video, camera capture or folder upload.
- Thumbnails need the file to be readable as an image or video the phone can decode. HEIC photos only get a thumbnail on Android 9 and newer, and some videos (for example HEVC on older hardware) fall back to the plain label.
- On Android 5 and 6 the app cannot tell whether you tapped a link or a page redirected by itself, so it treats a link as tapped if you touched the page in the last 1.5 seconds. This only affects `mailto:`, `tel:`, `sms:` and `market:` links.
- Old phones run an old WebView, which only updates while Google still supports that Android version. Some recent sites may not work there, and as far as I know phones older than Android 7.1 do not trust the certificate root that Let's Encrypt now uses, so some HTTPS sites will show certificate errors.
- Android/data and Android/obb are not accessible.
- Some sign-in pages (Google's, for one) refuse to work in a WebView.
- Third-party cookies are allowed, so that embedded logins and upload widgets work.

## How it works

## Source layout
| File | Job |
|------|-----|
| `MainActivity.java` | The browser: address bar, menu, WebView setup, links in and out, file-access permission. |
| `FilePicker.java` | The in-app file list that appears when a page asks for a file. |
| `AcceptFilter.java` | Reads the page's `accept` attribute and decides which files to show. Plain Java, no Android classes. |
| `AndroidManifest.xml` | Permissions and the link/share entry points. |
| `build.sh`, `.github/workflows/build.yml` | The build, with no Gradle. |

### The browser screen
The screen is a vertical stack: the address bar with a menu button, a thin progress bar, then the WebView. Typing in the bar works like this:
- Text starting with `http://` or `https://` is loaded as it is.
- Text with no spaces that contains a dot (or starts with `localhost`) gets `https://` added.
- Anything else is searched on DuckDuckGo.

The bar shows the current address, except while you are typing in it. Back goes through the page history, and once there is none left it sends the app to the background instead of closing it, so the page stays alive.

### Links in and out
- **Opening links:** the app registers for `http` and `https` links, so it can be chosen to open them.
- **Share to the app:** it also accepts shared plain text. It takes the first web address found in the text, so "Share" from another browser works even when the text has a title around the link.
- **Already running:** the activity is single-task, so a new link reaches the running instance, closes any open picker and loads in the same view.
- **Navigation rules:** `http` and `https` stay inside the app. `mailto`, `tel`, `sms` and `market` links are handed to other apps, but only when you tapped them (not when a page redirects by itself). Every other scheme is ignored. Android 7.0 and newer tell the app whether a link was tapped. Android 5 and 6 do not, so there the app remembers when you last touched the page and counts a link as tapped if that was under 1.5 seconds ago.
- **Menu:** Reload, Forward, Share link and File access.

### What happens when a page asks for a file
1. The page's upload button triggers the WebView's file chooser request. The request carries whether several files are allowed and the page's `accept` list.
2. Any picker already open is cancelled.
3. If file access has not been granted, the request is answered with "nothing chosen" (WebView needs an answer every time or the page's button stops working), and a dialog offers to grant access. After allowing it, tap the site's upload button again.
4. Otherwise the picker opens on top of the page.
5. When you choose, the file paths go back to the page as `file:` addresses and the picker closes. Cancelling, pressing Back at the top level, or dismissing the dialog in any way answers "nothing chosen". The answer is sent exactly once, whichever way the picker ends.

### File access
- **Android 11 and newer:** the app needs "All files access" (`MANAGE_EXTERNAL_STORAGE`). The Allow button opens this app's own page in Settings, or the general list if that page is unavailable. The `appops` command in Setup does the same thing with root.
- **Android 6 to 10:** a normal read-storage permission request.
- **Android 5.x:** the permission is granted when the app is installed, so nothing is asked.

The picker reads folders directly with ordinary file access. That is why it needs this permission and why `Android/data` and `Android/obb` cannot be opened.

### The file picker
- **Start folder:** the last folder you picked from, or Downloads the first time.
- **Top bar:** Cancel, Up, Places, Sort (a menu of sort orders) and `///` (a menu of switches: Show hidden files, and Show all file types when the site restricts types). Places lists the standard folders (Downloads, Camera, Pictures, Movies, Documents), internal storage, and any SD card or USB drive. Cards are found by looking at the app's per-volume folders and trimming back to the volume root.
- **Rows:** each row has a square slot on the left, then the name and the size and date. The slot shows a folder symbol, or the file's extension, until a thumbnail is ready.
- **Thumbnails:** see the next section.
- **Listing:** folders are read on a background thread, because camera folders can hold thousands of files. Each folder change gets a ticket number, and results from a folder you have already left are thrown away, so a slow listing cannot overwrite a newer one.
- **Order:** folders always come first, A-Z. Files are sorted by newest, oldest, name A-Z, name Z-A, largest or smallest, and ties fall back to name A-Z. Your choice is remembered.
- **Search:** the box under the path narrows the current folder as you type, matching any part of a name regardless of capitals. The list is filtered in memory, so it is instant and the folder is not read again. The ✕ button, or pressing Back once, clears it. Opening a different folder also clears it, and scrolling hides the keyboard.
- **Filtering:** `AcceptFilter` understands extensions (`.png`), exact types (`image/png`), wildcard types (`image/*`) and `*/*`. Entries it does not recognise are ignored. If nothing usable is left, or the site accepts everything, no filter applies. When a filter is active, a "Show all file types" switch appears in the `///` menu, for sites that ask for the wrong type, along with a line showing what the site asked for. The choice is remembered.
- **Hidden files:** names starting with a dot are not listed unless Show hidden files is ticked in the `///` menu. The choice is remembered.
- **Choosing:** for a single-file request, tapping a file delivers it. For a multiple-file request, tapping ticks or unticks files, and the bottom button reads "Upload selected (n)". Next to it, Select all ticks every file currently in the list (so it respects the search and the file-type filter, and skips folders). When everything in the list is already ticked, or only files from other folders are ticked, it becomes Clear, which unticks everything. The count includes files ticked in other folders.
- **Back:** goes up one folder at a time, and cancels once you are at the top.

### Thumbnails
Images and videos get a small square thumbnail in their row. The app draws these itself instead of using Android's thumbnail database, because that database only knows files the media scanner has indexed (nothing in `.nomedia` folders or freshly copied files), and it works differently on every Android version. Decoding the file directly behaves the same on all of them.
- **Images:** the file's size is read first, then it is decoded at a fraction of its size (halving until it is just big enough), so a 12 MP photo costs a few hundred KB, not tens of MB. The middle square is cropped out and scaled to the slot size. JPEG photos are rotated using their EXIF orientation, so camera photos are not sideways.
- **Videos:** one frame is taken with `MediaMetadataRetriever`, about a second in (or halfway for very short clips), because the first frame is often black. On Android 8.1 and newer the frame is decoded at a reduced size. Video frames are fetched one at a time, because a full-size frame can be large on older versions.
- **Only when needed:** rows are filled in as they appear, by two low-priority background threads. A row that has scrolled away, or a folder that has been left, is skipped before any decoding starts, so a fast scroll through a big folder does not leave a backlog.
- **Memory:** finished thumbnails go into a 4 MB in-memory cache that is shared between picker openings and emptied when the app leaves the screen. Nothing is written to disk. A file that fails to decode is remembered, so it is not retried on every scroll.
- **Failures are quiet:** unreadable files, unsupported formats and out-of-memory situations leave the label in place and never affect the picker.

### Keeping the page alive
- Rotating the phone, changing font size and similar changes do not restart the activity, so the page and picker are not rebuilt.
- If Android still has to recreate the activity, the page state and address are saved and restored.
- If the WebView's renderer process is killed, the app replaces the WebView, reloads the last address and shows a short message, instead of crashing.
- Cookies are written to disk whenever the app is paused, so logins survive the app being killed.
- Cookies, including third-party ones, are enabled so embedded logins and upload widgets work. The WebView itself is not allowed to read `file:` pages.

### The build
- `build.sh` runs the SDK's command-line tools directly: `aapt2` packs the resources and manifest, `javac` compiles the Java (Java 8 language level), `d8` converts it to Android's format, `zipalign` aligns the APK, and `apksigner` signs it if a keystore is provided.
- It targets Android 14 (API 34) and supports Android 5.0 (API 21) and newer.
