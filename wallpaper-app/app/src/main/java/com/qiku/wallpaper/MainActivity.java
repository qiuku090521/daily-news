package com.qiku.wallpaper;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.WallpaperManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.documentfile.provider.DocumentFile;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_DIR = 1001;
    private static final String PREF = "wallpaper";
    private static final String KEY_TREE = "tree_uri";

    private final List<DocumentFile> files = new ArrayList<>();
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(12 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };

    private GridView grid;
    private TextView empty;
    private TextView count;
    private ThumbAdapter adapter;
    private SharedPreferences sp;
    private int cellPx;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sp = getSharedPreferences(PREF, MODE_PRIVATE);
        cellPx = (int) (getResources().getDisplayMetrics().widthPixels / 3f);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#F5F5F7"));

        // 顶部栏
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(18), dp(18), dp(14), dp(10));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText("壁纸");
        title.setTextSize(24);
        title.setTextColor(Color.parseColor("#1C1C1E"));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titles.addView(title);

        count = new TextView(this);
        count.setTextSize(12);
        count.setTextColor(Color.parseColor("#8E8E93"));
        count.setText("未选择文件夹");
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(3);
        titles.addView(count, clp);

        bar.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView pick = new TextView(this);
        pick.setText("选择文件夹");
        pick.setTextSize(13);
        pick.setTextColor(Color.WHITE);
        pick.setGravity(Gravity.CENTER);
        pick.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(Color.parseColor("#0A84FF"));
        btnBg.setCornerRadius(dp(18));
        pick.setBackground(new RippleDrawable(
                ColorStateList.valueOf(Color.parseColor("#33FFFFFF")), btnBg, null));
        pick.setOnClickListener(v -> chooseFolder());
        bar.addView(pick);

        root.addView(bar);

        // 内容区
        FrameLayout content = new FrameLayout(this);

        grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setHorizontalSpacing(dp(9));
        grid.setVerticalSpacing(dp(9));
        grid.setPadding(dp(18), dp(6), dp(18), dp(24));
        grid.setClipToPadding(false);
        grid.setVerticalScrollBarEnabled(false);
        adapter = new ThumbAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> applyWallpaper(files.get(position), false));
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            showLongPress(files.get(position));
            return true;
        });
        content.addView(grid, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        empty = new TextView(this);
        empty.setText("还没有图片\n点右上角选一个文件夹");
        empty.setTextSize(14);
        empty.setTextColor(Color.parseColor("#8E8E93"));
        empty.setGravity(Gravity.CENTER);
        empty.setLineSpacing(dp(6), 1f);
        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.gravity = Gravity.CENTER;
        content.addView(empty, elp);

        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

        String saved = sp.getString(KEY_TREE, null);
        if (saved != null) loadTree(Uri.parse(saved));
    }

    private void chooseFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(i, REQ_DIR);
        } catch (Exception e) {
            toast("这台手机没有文件选择器");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_DIR && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri tree = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(
                        tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {
            }
            sp.edit().putString(KEY_TREE, tree.toString()).apply();
            cache.evictAll();
            loadTree(tree);
        }
    }

    private void loadTree(Uri tree) {
        count.setText("正在读取…");
        pool.execute(() -> {
            List<DocumentFile> list = new ArrayList<>();
            try {
                DocumentFile dir = DocumentFile.fromTreeUri(this, tree);
                if (dir != null && dir.canRead()) {
                    for (DocumentFile f : dir.listFiles()) {
                        String t = f.getType();
                        if (!f.isDirectory() && t != null && t.startsWith("image/")) {
                            list.add(f);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            Collections.sort(list, new Comparator<DocumentFile>() {
                @Override
                public int compare(DocumentFile a, DocumentFile b) {
                    String x = a.getName() == null ? "" : a.getName();
                    String y = b.getName() == null ? "" : b.getName();
                    return x.compareToIgnoreCase(y);
                }
            });
            ui.post(() -> {
                files.clear();
                files.addAll(list);
                adapter.notifyDataSetChanged();
                empty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
                count.setText(list.isEmpty() ? "这个文件夹里没有图片" : (list.size() + " 张图片"));
            });
        });
    }

    private void showLongPress(final DocumentFile f) {
        new AlertDialog.Builder(this)
                .setItems(new String[]{"设为桌面壁纸", "设为锁屏壁纸"}, (d, which) ->
                        applyWallpaper(f, which == 1))
                .show();
    }

    private void applyWallpaper(final DocumentFile f, final boolean lock) {
        toast("正在设置…");
        pool.execute(() -> {
            Bitmap bm = null;
            try {
                DisplayMetrics dm = getResources().getDisplayMetrics();
                bm = decode(f.getUri(), dm.widthPixels, dm.heightPixels);
                if (bm != null) {
                    WallpaperManager wm = WallpaperManager.getInstance(this);
                    if (Build.VERSION.SDK_INT >= 24) {
                        wm.setBitmap(bm, null, true,
                                lock ? WallpaperManager.FLAG_LOCK : WallpaperManager.FLAG_SYSTEM);
                    } else {
                        wm.setBitmap(bm);
                    }
                }
            } catch (Exception e) {
                bm = null;
            }
            final boolean ok = bm != null;
            ui.post(() -> toast(ok ? (lock ? "已设为锁屏壁纸" : "已设为桌面壁纸") : "这张图读不出来"));
        });
    }

    private Bitmap decode(Uri uri, int tw, int th) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            InputStream is = getContentResolver().openInputStream(uri);
            if (is == null) return null;
            BitmapFactory.decodeStream(is, null, bounds);
            is.close();
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= tw && bounds.outHeight / (sample * 2) >= th) {
                sample *= 2;
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            is = getContentResolver().openInputStream(uri);
            if (is == null) return null;
            Bitmap src = BitmapFactory.decodeStream(is, null, o);
            is.close();
            if (src == null) return null;

            return cropCentered(src, tw, th);
        } catch (Throwable t) {
            return null;
        }
    }

    private Bitmap cropCentered(Bitmap src, int tw, int th) {
        int w = src.getWidth();
        int h = src.getHeight();
        float scale = Math.max((float) tw / w, (float) th / h);
        int nw = Math.max(1, Math.round(w * scale));
        int nh = Math.max(1, Math.round(h * scale));
        Bitmap scaled = Bitmap.createScaledBitmap(src, nw, nh, true);
        int x = Math.max(0, (nw - tw) / 2);
        int y = Math.max(0, (nh - th) / 2);
        int cw = Math.min(tw, nw);
        int ch = Math.min(th, nh);
        Bitmap out = Bitmap.createBitmap(scaled, x, y, cw, ch);
        if (scaled != src) scaled.recycle();
        if (out != src) src.recycle();
        return out;
    }

    private Bitmap thumb(Uri uri, int px) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            InputStream is = getContentResolver().openInputStream(uri);
            if (is == null) return null;
            BitmapFactory.decodeStream(is, null, bounds);
            is.close();

            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= px && bounds.outHeight / (sample * 2) >= px) {
                sample *= 2;
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            is = getContentResolver().openInputStream(uri);
            if (is == null) return null;
            Bitmap bm = BitmapFactory.decodeStream(is, null, o);
            is.close();
            return bm;
        } catch (Throwable t) {
            return null;
        }
    }

    private class ThumbAdapter extends BaseAdapter {

        @Override
        public int getCount() {
            return files.size();
        }

        @Override
        public Object getItem(int position) {
            return files.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            final RoundImage iv;
            if (convertView instanceof RoundImage) {
                iv = (RoundImage) convertView;
            } else {
                iv = new RoundImage(MainActivity.this, dp(12));
                iv.setLayoutParams(new GridView.LayoutParams(cellPx, cellPx));
                iv.setBackgroundColor(Color.parseColor("#E5E5EA"));
            }

            final DocumentFile f = files.get(position);
            final String key = f.getUri().toString();
            iv.setTag(key);
            iv.setImageDrawable(null);
            iv.setBackgroundColor(Color.parseColor("#E5E5EA"));

            Bitmap cached = cache.get(key);
            if (cached != null) {
                iv.setImageBitmap(cached);
                return iv;
            }

            pool.execute(() -> {
                final Bitmap bm = thumb(f.getUri(), 400);
                if (bm == null) return;
                cache.put(key, bm);
                ui.post(() -> {
                    if (key.equals(iv.getTag())) {
                        iv.setImageBitmap(bm);
                    }
                });
            });

            return iv;
        }
    }

    private static class RoundImage extends ImageView {
        private final Path path = new Path();
        private final RectF rect = new RectF();
        private final float radius;

        RoundImage(Context c, float r) {
            super(c);
            radius = r;
            setScaleType(ScaleType.CENTER_CROP);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            rect.set(0, 0, getWidth(), getHeight());
            path.reset();
            path.addRoundRect(rect, radius, radius, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(path);
            super.onDraw(canvas);
            canvas.restore();
        }
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}