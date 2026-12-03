package local.uploadbrowser;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.drawable.ColorDrawable;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Process;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.MimeTypeMap;
import android.webkit.ValueCallback;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * A file list drawn on top of the web page. It is a dialog inside the same activity,
 * so the browser stays in the foreground while you choose.
 */
class FilePicker {
    private static final class Entry {
        File file;
        boolean folder;
        long modified;
        long size;
        String lower; // lower-case name, for searching
        int kind; // KIND_NONE, KIND_IMAGE or KIND_VIDEO
    }

    /** The views of one list row. The path says which file the row currently shows. */
    private static final class Row {
        ImageView image;
        TextView label;
        TextView name;
        TextView detail;
        volatile String path;
    }

    private static final int SORT_NEWEST = 0;
    private static final int SORT_OLDEST = 1;
    private static final int SORT_NAME = 2;
    private static final int SORT_NAME_DESC = 3;
    private static final int SORT_LARGEST = 4;
    private static final int SORT_SMALLEST = 5;
    private static final String[] SORT_LABELS = {"Newest", "Oldest", "A-Z", "Z-A", "Largest", "Smallest"};
    private static final String[] SORT_TITLES = {"Newest first", "Oldest first", "Name A-Z", "Name Z-A",
            "Largest first", "Smallest first"};
    private static final int MENU_HIDDEN = 100;
    private static final int MENU_ALL_TYPES = 101;

    private static final int KIND_NONE = 0;
    private static final int KIND_IMAGE = 1;
    private static final int KIND_VIDEO = 2;

    // Thumbnails are small squares and the cache is capped, so this stays light.
    // It is shared between pickers and emptied when the app leaves the screen.
    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(4 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };
    private static final Set<String> FAILED = Collections.synchronizedSet(new HashSet<String>());
    private static final Object VIDEO_LOCK = new Object(); // one video frame at a time: they can be large

    static void clearCache() {
        CACHE.evictAll();
        FAILED.clear();
    }

    private final Activity activity;
    private final int themeStyle; // the dialog's theme: light, dark or pure black
    private final boolean dark;
    private final int accent; // the tick colour for selected files
    private final boolean incognito; // private window: remember nothing
    private final boolean multiple;
    private final AcceptFilter filter;
    private ValueCallback<Uri[]> callback;

    private final SharedPreferences prefs;
    private final Set<File> selected = new LinkedHashSet<>();
    private final List<Entry> entries = new ArrayList<>();
    private final File storage = Environment.getExternalStorageDirectory();

    private Dialog dialog;
    private TextView path;
    private TextView empty;
    private Button sortButton;
    private Button settingsButton;
    private Button done;
    private ListView list;
    private ArrayAdapter<Entry> adapter;
    private File folder;
    private int sort;
    private boolean showHidden;
    private boolean showAll;
    private String query = "";
    private final List<Entry> loaded = new ArrayList<>(); // everything in the folder, before searching
    private boolean loading;
    private boolean unreadable;
    private EditText search;
    private Button selectAll;
    private Button clearSearch;
    private volatile int listing; // ignores results from folders we have already left
    private final int thumb;
    private final Set<String> pending = Collections.synchronizedSet(new HashSet<String>());
    private ExecutorService pool;
    private boolean refreshQueued;

    FilePicker(Activity activity, boolean multiple, String[] accept, ValueCallback<Uri[]> callback,
            int themeStyle, boolean dark, int accent, boolean incognito) {
        this.activity = activity;
        this.themeStyle = themeStyle;
        this.dark = dark;
        this.accent = accent;
        this.incognito = incognito;
        this.multiple = multiple;
        this.filter = new AcceptFilter(accept);
        this.callback = callback;
        prefs = activity.getSharedPreferences("picker", Context.MODE_PRIVATE);
        sort = prefs.getInt("sort", prefs.getBoolean("newestFirst", true) ? SORT_NEWEST : SORT_NAME);
        showHidden = prefs.getBoolean("showHidden", false);
        showAll = prefs.getBoolean("showAll", false);
        thumb = dp(56);
    }

    void show() {
        dialog = new Dialog(activity, themeStyle) {
            @Override
            public boolean dispatchKeyEvent(KeyEvent event) {
                if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                    if (event.getAction() == KeyEvent.ACTION_UP) back();
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }

            @Override
            public void onBackPressed() { // gesture navigation
                back();
            }
        };

        LinearLayout page = new LinearLayout(activity);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFocusableInTouchMode(true); // so the search box does not grab focus and the keyboard
        page.requestFocus();

        LinearLayout buttons = new LinearLayout(activity);
        addButton(buttons, "Cancel", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cancel();
            }
        });
        addButton(buttons, "Up", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                up();
            }
        });
        addButton(buttons, "Places", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showPlaces();
            }
        });
        sortButton = addButton(buttons, "", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSortMenu();
            }
        });
        settingsButton = addButton(buttons, "///", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSettingsMenu();
            }
        });
        page.addView(buttons);

        path = new TextView(activity);
        int pad = dp(16);
        path.setPadding(pad, dp(4), pad, dp(4));
        page.addView(path);

        LinearLayout searchRow = new LinearLayout(activity);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        search = new EditText(activity);
        search.setHint("Search this folder");
        search.setSingleLine(true);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable text) {
                query = text.toString().trim().toLowerCase(Locale.ROOT);
                clearSearch.setVisibility(text.length() > 0 ? View.VISIBLE : View.GONE);
                applyFilter(true);
            }
        });
        search.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                hideKeyboard();
                return true;
            }
        });
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        searchParams.leftMargin = pad;
        searchRow.addView(search, searchParams);
        clearSearch = new Button(activity, null, android.R.attr.borderlessButtonStyle);
        clearSearch.setText("✕");
        clearSearch.setMinWidth(0);
        clearSearch.setMinimumWidth(dp(48));
        clearSearch.setVisibility(View.GONE);
        clearSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                search.setText("");
            }
        });
        searchRow.addView(clearSearch, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(searchRow);

        empty = new TextView(activity);
        empty.setPadding(pad, pad, pad, pad);
        page.addView(empty);

        list = new ListView(activity);
        adapter = new ArrayAdapter<Entry>(activity, 0, entries) {
            @Override
            public View getView(int position, View recycled, ViewGroup parent) {
                View view = recycled != null ? recycled : newRow();
                Row row = (Row) view.getTag();
                Entry e = entries.get(position);
                String filePath = e.file.getPath();
                row.path = filePath;
                boolean ticked = selected.contains(e.file);
                row.name.setText((ticked ? "✓ " : "") + e.file.getName() + (e.folder ? "/" : ""));
                String when = DateFormat.getMediumDateFormat(activity).format(new Date(e.modified))
                        + " " + DateFormat.getTimeFormat(activity).format(new Date(e.modified));
                row.detail.setText(e.folder ? "Folder"
                        : Formatter.formatShortFileSize(activity, e.size) + "  ·  " + when);
                view.setBackgroundColor(ticked ? (accent & 0x00FFFFFF) | 0x33000000 : 0); // accent, see-through

                // Until a thumbnail is ready, show a folder symbol or the file's extension.
                row.image.setImageDrawable(null);
                row.label.setVisibility(View.VISIBLE);
                row.label.setTextSize(e.folder ? 22 : 12);
                row.label.setText(e.folder ? "📁" : extension(e.file.getName()));
                if (e.kind != KIND_NONE) {
                    String key = filePath + "|" + e.modified;
                    Bitmap cached = CACHE.get(key);
                    if (cached != null) {
                        row.image.setImageBitmap(cached);
                        row.label.setVisibility(View.GONE);
                    } else {
                        loadThumb(row, e, key);
                    }
                }
                return view;
            }
        };
        list.setAdapter(adapter);
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int state) {
                if (state == SCROLL_STATE_TOUCH_SCROLL) hideKeyboard();
            }

            @Override
            public void onScroll(AbsListView view, int first, int visible, int total) {
            }
        });
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                Entry e = entries.get(position);
                if (e.folder) {
                    open(e.file);
                } else if (multiple) {
                    if (!selected.remove(e.file)) selected.add(e.file);
                    adapter.notifyDataSetChanged();
                    updateDone();
                } else {
                    deliver(Collections.singletonList(e.file));
                }
            }
        });
        page.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        if (multiple) {
            LinearLayout bar = new LinearLayout(activity);
            selectAll = new Button(activity);
            selectAll.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleAll();
                }
            });
            bar.addView(selectAll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            done = new Button(activity);
            done.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    deliver(new ArrayList<>(selected));
                }
            });
            bar.addView(done, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2));
            page.addView(bar);
            updateDone();
        }

        dialog.setContentView(page);
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                if (pool != null) pool.shutdownNow(); // stop any thumbnails still waiting
                answer(null); // does nothing if files were already delivered
            }
        });
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        pool = Executors.newFixedThreadPool(2);
        dialog.show();
        dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);

        File start = new File(prefs.getString("folder",
                new File(storage, Environment.DIRECTORY_DOWNLOADS).getPath()));
        open(start.isDirectory() ? start : storage);
    }

    void cancel() {
        answer(null);
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
    }

    /** Hands the result to the page. WebView requires exactly one answer per request. */
    private void answer(Uri[] result) {
        if (callback == null) return;
        ValueCallback<Uri[]> target = callback;
        callback = null;
        target.onReceiveValue(result);
    }

    private void deliver(List<File> files) {
        if (files.isEmpty()) return;
        Uri[] uris = new Uri[files.size()];
        for (int i = 0; i < uris.length; i++) uris[i] = Uri.fromFile(files.get(i));
        if (!incognito) prefs.edit().putString("folder", folder.getPath()).apply();
        answer(uris);
        dialog.dismiss();
    }

    private void back() {
        if (search != null && search.getText().length() > 0) { // first Back clears the search
            search.setText("");
            return;
        }
        if (folder != null && !isTop(folder)) up();
        else cancel();
    }

    private void up() {
        if (folder != null && !isTop(folder)) open(folder.getParentFile());
    }

    private boolean isTop(File f) {
        return f.equals(storage) || f.getParentFile() == null || !f.getParentFile().canRead();
    }

    private void open(final File target) {
        if (target == null) return;
        final boolean changed = !target.equals(folder);
        folder = target;
        final int ticket = ++listing;
        final int mode = sort;
        final boolean hidden = showHidden;
        final boolean everything = showAll;
        path.setText(target.getPath());
        sortButton.setText(SORT_LABELS[mode] + " ▾");
        loading = true;
        if (changed) {
            loaded.clear();
            entries.clear();
            adapter.notifyDataSetChanged();
            if (search.getText().length() > 0) search.setText(""); // a new folder starts with a fresh search
            updateDone();
        }
        empty.setText("Loading…");
        empty.setVisibility(View.VISIBLE);

        // Large camera folders can be slow, so list them off the main thread.
        new Thread() {
            @Override
            public void run() {
                final List<Entry> found = new ArrayList<>();
                final File[] files = target.listFiles();
                if (files != null) {
                    for (File f : files) {
                        if (!hidden && f.getName().startsWith(".")) continue;
                        Entry e = new Entry();
                        e.file = f;
                        e.folder = f.isDirectory();
                        if (!e.folder && !everything && !filter.matches(f.getName(), mimeType(f.getName()))) continue;
                        e.lower = f.getName().toLowerCase(Locale.ROOT);
                        e.modified = f.lastModified();
                        e.size = f.length();
                        if (!e.folder) {
                            String type = mimeType(f.getName());
                            e.kind = type.startsWith("image/") ? KIND_IMAGE
                                    : type.startsWith("video/") ? KIND_VIDEO : KIND_NONE;
                        }
                        found.add(e);
                    }
                }
                Collections.sort(found, new Comparator<Entry>() {
                    @Override
                    public int compare(Entry a, Entry b) {
                        if (a.folder != b.folder) return a.folder ? -1 : 1; // folders first, A-Z
                        int result = 0;
                        if (!a.folder) {
                            switch (mode) {
                                case SORT_NEWEST: result = Long.compare(b.modified, a.modified); break;
                                case SORT_OLDEST: result = Long.compare(a.modified, b.modified); break;
                                case SORT_LARGEST: result = Long.compare(b.size, a.size); break;
                                case SORT_SMALLEST: result = Long.compare(a.size, b.size); break;
                                case SORT_NAME_DESC: return b.file.getName().compareToIgnoreCase(a.file.getName());
                                default: break;
                            }
                        }
                        if (result != 0) return result;
                        return a.file.getName().compareToIgnoreCase(b.file.getName());
                    }
                });
                activity.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (ticket != listing || !dialog.isShowing()) return;
                        loading = false;
                        unreadable = files == null;
                        loaded.clear();
                        loaded.addAll(found);
                        applyFilter(changed);
                    }
                });
            }
        }.start();
    }

    /** Shows the folder's files that match the search box. */
    private void applyFilter(boolean toTop) {
        if (loading) return; // the listing will call this again when it arrives
        entries.clear();
        for (Entry e : loaded) {
            if (query.isEmpty() || e.lower.contains(query)) entries.add(e);
        }
        adapter.notifyDataSetChanged();
        if (toTop) list.setSelection(0);
        if (entries.isEmpty()) {
            empty.setText(unreadable ? "Cannot read this folder"
                    : query.isEmpty() ? "No matching files" : "No files match your search");
            empty.setVisibility(View.VISIBLE);
        } else {
            empty.setVisibility(View.GONE);
        }
        updateDone();
    }

    private void showSortMenu() {
        PopupMenu popup = new PopupMenu(activity, sortButton);
        Menu menu = popup.getMenu();
        for (int i = 0; i < SORT_TITLES.length; i++) menu.add(1, i, i, SORT_TITLES[i]);
        menu.setGroupCheckable(1, true, true);
        menu.findItem(sort).setChecked(true);
        popup.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem item) {
                sort = item.getItemId();
                if (!incognito) prefs.edit().putInt("sort", sort).apply();
                open(folder);
                return true;
            }
        });
        popup.show();
    }

    /** The /// menu: switches that change which files are listed. */
    private void showSettingsMenu() {
        PopupMenu popup = new PopupMenu(activity, settingsButton);
        Menu menu = popup.getMenu();
        menu.add(0, MENU_HIDDEN, 0, "Show hidden files").setCheckable(true).setChecked(showHidden);
        if (!filter.acceptsEverything()) {
            menu.add(0, MENU_ALL_TYPES, 1, "Show all file types").setCheckable(true).setChecked(showAll);
            // The site's request, for reference; it cannot be tapped.
            menu.add(0, 0, 2, "Site asks for " + filter.describe()).setEnabled(false);
        }
        popup.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem item) {
                if (item.getItemId() == MENU_HIDDEN) {
                    showHidden = !showHidden;
                    if (!incognito) prefs.edit().putBoolean("showHidden", showHidden).apply();
                } else if (item.getItemId() == MENU_ALL_TYPES) {
                    showAll = !showAll;
                    if (!incognito) prefs.edit().putBoolean("showAll", showAll).apply();
                } else {
                    return true; // the information line
                }
                open(folder);
                return true;
            }
        });
        popup.show();
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
    }

    /** True when the button should clear the selection instead of adding to it. */
    private boolean clearMode() {
        boolean any = false;
        for (Entry e : entries) {
            if (e.folder) continue;
            any = true;
            if (!selected.contains(e.file)) return false;
        }
        return any || !selected.isEmpty();
    }

    /** Selects every file in the list (after searching and filtering), or clears the selection. */
    private void toggleAll() {
        if (clearMode()) {
            selected.clear();
        } else {
            for (Entry e : entries) if (!e.folder) selected.add(e.file);
        }
        adapter.notifyDataSetChanged();
        updateDone();
    }

    private View newRow() {
        Row row = new Row();
        LinearLayout view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.HORIZONTAL);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(dp(12), dp(4), dp(12), dp(4));

        FrameLayout box = new FrameLayout(activity);
        box.setBackground(new ColorDrawable(dark ? 0x22FFFFFF : 0x14000000));
        row.image = new ImageView(activity);
        row.image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        box.addView(row.image, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        row.label = new TextView(activity);
        row.label.setGravity(Gravity.CENTER);
        row.label.setTextColor(dark ? 0xAAFFFFFF : 0x99000000);
        box.addView(row.label, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        view.addView(box, new LinearLayout.LayoutParams(thumb, thumb));

        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        row.name = new TextView(activity);
        row.name.setTextSize(16);
        row.name.setSingleLine(true);
        row.name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        texts.addView(row.name);
        row.detail = new TextView(activity);
        row.detail.setTextSize(13);
        row.detail.setTextColor(dark ? 0xFFAAAAAA : 0xFF666666);
        row.detail.setSingleLine(true);
        texts.addView(row.detail);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        textParams.leftMargin = dp(12);
        view.addView(texts, textParams);

        view.setTag(row);
        return view;
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || name.length() - dot - 1 > 4) return "";
        return name.substring(dot + 1).toUpperCase(Locale.ROOT);
    }

    /** Decodes a thumbnail in the background, only for rows that are still on screen. */
    private void loadThumb(final Row row, final Entry e, final String key) {
        if (pool == null || FAILED.contains(key) || !pending.add(key)) return;
        final String filePath = e.file.getPath();
        final int ticket = listing;
        try {
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                    Bitmap bitmap = null;
                    boolean attempted = false;
                    try {
                        // The row may have scrolled away or the folder changed while we waited.
                        if (filePath.equals(row.path) && ticket == listing) {
                            attempted = true;
                            bitmap = e.kind == KIND_IMAGE ? imageThumb(e.file) : videoThumb(e.file);
                            if (bitmap != null) CACHE.put(key, bitmap);
                            else markFailed(key);
                        }
                    } catch (OutOfMemoryError oom) {
                        CACHE.evictAll();
                        markFailed(key);
                    } catch (Throwable broken) { // unreadable or unsupported file
                        markFailed(key);
                    } finally {
                        pending.remove(key);
                    }
                    final Bitmap result = bitmap;
                    final boolean done = attempted;
                    activity.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (dialog == null || !dialog.isShowing()) return;
                            if (done && filePath.equals(row.path)) {
                                if (result != null) {
                                    row.image.setImageBitmap(result);
                                    row.label.setVisibility(View.GONE);
                                }
                            } else {
                                refreshSoon(); // let visible rows ask again
                            }
                        }
                    });
                }
            });
        } catch (RejectedExecutionException closed) {
            pending.remove(key);
        }
    }

    private static void markFailed(String key) {
        if (FAILED.size() > 2000) FAILED.clear();
        FAILED.add(key);
    }

    /** Rebinds the visible rows once, however many requests ask for it. */
    private void refreshSoon() {
        if (refreshQueued) return;
        refreshQueued = true;
        list.postDelayed(new Runnable() {
            @Override
            public void run() {
                refreshQueued = false;
                if (dialog != null && dialog.isShowing()) adapter.notifyDataSetChanged();
            }
        }, 100);
    }

    private Bitmap imageThumb(File file) {
        String filePath = file.getPath();
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(filePath, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        int sample = 1; // decode at a fraction of the size, as big as needed and no bigger
        while (o.outWidth / (sample * 2) >= thumb && o.outHeight / (sample * 2) >= thumb) sample *= 2;
        o.inJustDecodeBounds = false;
        o.inSampleSize = sample;
        Bitmap source = BitmapFactory.decodeFile(filePath, o);
        if (source == null) return null; // for example HEIC photos before Android 9
        return square(source, orientation(file.getName(), filePath));
    }

    /** Camera photos store their rotation in EXIF data rather than in the pixels. */
    private static Matrix orientation(String name, String filePath) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".jpg") && !lower.endsWith(".jpeg")) return null;
        try {
            int o = new ExifInterface(filePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
            Matrix m = new Matrix();
            switch (o) {
                case 2: m.setScale(-1, 1); break;
                case 3: m.setRotate(180); break;
                case 4: m.setRotate(180); m.postScale(-1, 1); break;
                case 5: m.setRotate(90); m.postScale(-1, 1); break;
                case 6: m.setRotate(90); break;
                case 7: m.setRotate(-90); m.postScale(-1, 1); break;
                case 8: m.setRotate(-90); break;
                default: return null;
            }
            return m;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private Bitmap videoThumb(File file) {
        synchronized (VIDEO_LOCK) {
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try {
                retriever.setDataSource(file.getPath());
                long at = 0; // a moment in, because the very first frame is often black
                String duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (duration != null) {
                    try {
                        at = Math.min(1000000L, Long.parseLong(duration) * 500L);
                    } catch (NumberFormatException ignored) {
                        at = 0;
                    }
                }
                Bitmap frame = frameAt(retriever, at);
                if (frame == null && at != 0) frame = frameAt(retriever, 0);
                return frame == null ? null : square(frame, null);
            } finally {
                try {
                    retriever.release();
                } catch (Exception ignored) { // newer SDKs declare an IOException here
                    // nothing to do
                }
            }
        }
    }

    private Bitmap frameAt(MediaMetadataRetriever retriever, long micros) {
        if (Build.VERSION.SDK_INT >= 27) {
            // Decoded at a smaller size, which saves memory.
            return retriever.getScaledFrameAtTime(micros, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    thumb * 3, thumb * 3);
        }
        return retriever.getFrameAtTime(micros, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
    }

    /** Crops the middle square out of a bitmap, applies the rotation and scales it to thumbnail size. */
    private Bitmap square(Bitmap source, Matrix rotate) {
        int w = source.getWidth();
        int h = source.getHeight();
        int side = Math.min(w, h);
        Bitmap crop = Bitmap.createBitmap(source, (w - side) / 2, (h - side) / 2, side, side, rotate, true);
        if (crop != source) source.recycle();
        if (side == thumb) return crop;
        Bitmap out = Bitmap.createScaledBitmap(crop, thumb, thumb, true);
        if (out != crop) crop.recycle();
        return out;
    }

    private static String mimeType(String name) {
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
        return type != null ? type : "application/octet-stream";
    }

    private void showPlaces() {
        final List<String> names = new ArrayList<>();
        final List<File> places = new ArrayList<>();
        String[][] common = {
                {"Downloads", Environment.DIRECTORY_DOWNLOADS},
                {"Camera (DCIM)", Environment.DIRECTORY_DCIM},
                {"Pictures", Environment.DIRECTORY_PICTURES},
                {"Movies", Environment.DIRECTORY_MOVIES},
                {"Documents", Environment.DIRECTORY_DOCUMENTS},
        };
        for (String[] item : common) {
            File f = new File(storage, item[1]);
            if (f.isDirectory()) {
                names.add(item[0]);
                places.add(f);
            }
        }
        names.add("Internal storage");
        places.add(storage);
        // SD cards and USB drives show up as extra app folders; strip back to their root.
        for (File own : activity.getExternalFilesDirs(null)) {
            if (own == null) continue;
            int cut = own.getPath().indexOf("/Android/");
            if (cut <= 0) continue;
            File volume = new File(own.getPath().substring(0, cut));
            if (!volume.equals(storage)) {
                names.add("Card: " + volume.getName());
                places.add(volume);
            }
        }
        new AlertDialog.Builder(activity)
                .setItems(names.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        open(places.get(which));
                    }
                })
                .show();
    }

    private void updateDone() {
        if (done == null) return; // single-file requests have no bottom bar
        done.setText("Upload selected (" + selected.size() + ")");
        done.setEnabled(!selected.isEmpty());
        boolean clear = clearMode();
        boolean anyFile = false;
        for (Entry e : entries) if (!e.folder) { anyFile = true; break; }
        selectAll.setText(clear ? "Clear" : "Select all");
        selectAll.setEnabled(clear || anyFile);
    }

    private Button addButton(LinearLayout row, String text, View.OnClickListener action) {
        Button b = new Button(activity, null, android.R.attr.borderlessButtonStyle);
        b.setText(text);
        b.setOnClickListener(action);
        row.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return b;
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
