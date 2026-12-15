package com.voicetxt.reader;

import android.graphics.*;
import android.os.*;
import android.util.LruCache;
import android.view.View;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.concurrent.*;

/** Main-thread cache. Queued decodes must not keep an old shelf or recycled row alive. */
final class ShelfCovers {
  private static final Handler main = new Handler(Looper.getMainLooper());
  private static final ThreadPoolExecutor worker = new ThreadPoolExecutor(
      1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
  static final int BUDGET = (int) Math.min(8L << 20, Runtime.getRuntime().maxMemory() / 32);
  final LruCache<String, Bitmap> images = new LruCache<String, Bitmap>(BUDGET) {
    @Override protected int sizeOf(String id, Bitmap value) {
      return value.getAllocationByteCount();
    }
  };
  private int revision;

  void remove(String id) {
    revision++;
    images.remove(id);
  }

  void clear() {
    revision++;
    images.evictAll();
  }

  static void cancel(ShelfGrid.Cell cell) {
    Object tag = cell.art.getTag();
    if (tag instanceof Request) {
      Request request = (Request) tag;
      request.cancelled = true;
      worker.remove(request);
      cell.art.setTag(null);
    }
    cell.art.setImageDrawable(null);
  }

  void bind(ShelfGrid.Cell cell, String id, File dir) {
    Bitmap cached = images.get(id);
    if (cached != null) {
      display(cell, cached);
      return;
    }
    Request task = new Request(this, cell, id, new File(dir, "cover_" + id + ".jpg"));
    cell.art.setTag(task);
    worker.execute(task);
  }

  private static void display(ShelfGrid.Cell cell, Bitmap image) {
    cell.art.setImageBitmap(image);
    cell.name.setVisibility(View.INVISIBLE);
    cell.tag.setVisibility(View.VISIBLE);
  }

  private static final class Request implements Runnable {
    final WeakReference<ShelfGrid.Cell> cell;
    final ShelfCovers cache;
    final String id;
    final File file;
    final int revision, edge;
    volatile boolean cancelled;

    Request(ShelfCovers cache, ShelfGrid.Cell cell, String id, File file) {
      this.cache = cache;
      this.revision = cache.revision;
      this.cell = new WeakReference<>(cell);
      this.id = id;
      this.file = file;
      this.edge = Math.max(1, cell.cover.getLayoutParams().height);
    }

    public void run() {
      if (cancelled || cell.get() == null || !file.isFile()) return;
      BitmapFactory.Options options = new BitmapFactory.Options();
      options.inJustDecodeBounds = true;
      BitmapFactory.decodeFile(file.getPath(), options);
      if (cancelled || options.outWidth <= 0 || options.outHeight <= 0) return;
      options.inJustDecodeBounds = false;
      options.inSampleSize = 1;
      int longest = Math.max(options.outWidth, options.outHeight);
      while (longest / options.inSampleSize >= 2 * edge) options.inSampleSize *= 2;
      // Let the decoder finish resizing to the actual card height between power-of-two steps.
      if (longest / options.inSampleSize > edge) {
        options.inDensity = longest / options.inSampleSize;
        options.inTargetDensity = edge;
        options.inScaled = true;
      }
      Bitmap image = BitmapFactory.decodeFile(file.getPath(), options);
      if (image == null || cancelled) return;
      main.post(() -> {
        ShelfGrid.Cell target = cell.get();
        if (cancelled || target == null || target.art.getTag() != this
            || cache.revision != revision) return;
        target.art.setTag(null);
        cache.images.put(id, image);
        display(target, image);
      });
    }
  }
}
