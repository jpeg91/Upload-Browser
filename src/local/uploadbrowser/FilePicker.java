package local.uploadbrowser;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Environment;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.MimeTypeMap;
import android.webkit.ValueCallback;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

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
    }

    private final Activity activity;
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
    private Button done;
    private ListView list;
    private ArrayAdapter<Entry> adapter;
    private File folder;
    private boolean newestFirst;
    private boolean showAll;
    private int listing; // ignores results from folders we have already left

    FilePicker(Activity activity, boolean multiple, String[] accept, ValueCallback<Uri[]> callback) {
        this.activity = activity;
        this.multiple = multiple;
        this.filter = new AcceptFilter(accept);
        this.callback = callback;
        prefs = activity.getSharedPreferences("picker", Context.MODE_PRIVATE);
        newestFirst = prefs.getBoolean("newestFirst", true);
    }

    void show() {
        dialog = new Dialog(activity, android.R.style.Theme_DeviceDefault_Light_NoActionBar) {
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
                newestFirst = !newestFirst;
                prefs.edit().putBoolean("newestFirst", newestFirst).apply();
                open(folder);
            }
        });
        page.addView(buttons);

        path = new TextView(activity);
        int pad = dp(16);
        path.setPadding(pad, dp(4), pad, dp(4));
        page.addView(path);

        if (!filter.acceptsEverything()) {
            CheckBox all = new CheckBox(activity);
            all.setText("Show all file types (site asks for " + filter.describe() + ")");
            all.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton box, boolean checked) {
                    showAll = checked;
                    open(folder);
                }
            });
            page.addView(all);
        }

        empty = new TextView(activity);
        empty.setPadding(pad, pad, pad, pad);
        page.addView(empty);

        list = new ListView(activity);
        adapter = new ArrayAdapter<Entry>(activity, android.R.layout.simple_list_item_2,
                android.R.id.text1, entries) {
            @Override
            public View getView(int position, View recycled, ViewGroup parent) {
                View row = recycled != null ? recycled : activity.getLayoutInflater()
                        .inflate(android.R.layout.simple_list_item_2, parent, false);
                Entry e = entries.get(position);
                boolean ticked = selected.contains(e.file);
                TextView name = row.findViewById(android.R.id.text1);
                TextView detail = row.findViewById(android.R.id.text2);
                name.setText((ticked ? "✓ " : "") + e.file.getName() + (e.folder ? "/" : ""));
                String when = DateFormat.getMediumDateFormat(activity).format(new Date(e.modified))
                        + " " + DateFormat.getTimeFormat(activity).format(new Date(e.modified));
                detail.setText(e.folder ? "Folder"
                        : Formatter.formatShortFileSize(activity, e.size) + "  ·  " + when);
                row.setBackgroundColor(ticked ? 0x331F6F78 : 0);
                return row;
            }
        };
        list.setAdapter(adapter);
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
            done = new Button(activity);
            done.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    deliver(new ArrayList<>(selected));
                }
            });
            page.addView(done);
            updateDone();
        }

        dialog.setContentView(page);
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                answer(null); // does nothing if files were already delivered
            }
        });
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
        prefs.edit().putString("folder", folder.getPath()).apply();
        answer(uris);
        dialog.dismiss();
    }

    private void back() {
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
        final boolean newest = newestFirst;
        final boolean everything = showAll;
        path.setText(target.getPath());
        sortButton.setText(newest ? "Newest" : "A-Z");
        if (changed) {
            entries.clear();
            adapter.notifyDataSetChanged();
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
                        if (f.getName().startsWith(".")) continue;
                        Entry e = new Entry();
                        e.file = f;
                        e.folder = f.isDirectory();
                        if (!e.folder && !everything && !filter.matches(f.getName(), mimeType(f.getName()))) continue;
                        e.modified = f.lastModified();
                        e.size = f.length();
                        found.add(e);
                    }
                }
                Collections.sort(found, new Comparator<Entry>() {
                    @Override
                    public int compare(Entry a, Entry b) {
                        if (a.folder != b.folder) return a.folder ? -1 : 1;
                        if (newest && !a.folder) {
                            int byDate = Long.compare(b.modified, a.modified);
                            if (byDate != 0) return byDate;
                        }
                        return a.file.getName().compareToIgnoreCase(b.file.getName());
                    }
                });
                activity.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (ticket != listing || !dialog.isShowing()) return;
                        entries.clear();
                        entries.addAll(found);
                        adapter.notifyDataSetChanged();
                        if (changed) list.setSelection(0);
                        empty.setText(files == null ? "Cannot read this folder" : "No matching files");
                        empty.setVisibility(found.isEmpty() ? View.VISIBLE : View.GONE);
                    }
                });
            }
        }.start();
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
        done.setText("Upload selected (" + selected.size() + ")");
        done.setEnabled(!selected.isEmpty());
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
