package com.voicetxt.reader;

import android.content.*;
import com.k2fsa.sherpa.onnx.GeneratedAudio;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

final class AudioCache {
  static final AtomicInteger writes = new AtomicInteger();

  static File dir(Context c) {
    return new File(c.getCacheDir(), "speech-wave-v1");
  }

  static File file(Context c, String voice, float rate, String text) {
    try {
      return new File(dir(c), OfflineTranslation.hash(voice + "\n" + rate + "\n" + text) + ".wav");
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  static CastPcm read(File f) {
    try {
      if (!f.isFile() || f.length() > 32 << 20) return null;
      CastPcm clip = CastPcm.readWave(f);
      f.setLastModified(System.currentTimeMillis());
      return clip;
    } catch (IOException invalid) {
      f.delete();
      return null;
    }
  }

  static CastPcm pcm(GeneratedAudio audio) {
    float[] values = audio.getSamples();
    short[] samples = new short[values.length];
    for (int i = 0; i < samples.length; i++)
      samples[i] = (short) (32767 * Math.max(-1f, Math.min(1f, values[i])));
    return new CastPcm(samples, audio.getSampleRate());
  }

  static GeneratedAudio generated(CastPcm clip) {
    float[] samples = new float[clip.samples.length];
    for (int i = 0; i < samples.length; i++) samples[i] = clip.samples[i] / 32768f;
    return new GeneratedAudio(samples, clip.rate);
  }

  static void put(Context context, File f, CastPcm clip) throws IOException {
    File folder = dir(context);
    if (!folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory()) throw new IOException();
    if (clip.samples.length == 0 || folder.getUsableSpace() < 64L << 20)
      throw new IOException("Storage");
    File tmp = File.createTempFile("clip-", ".part", folder);
    try {
      try (FileOutputStream out = new FileOutputStream(tmp)) {
        out.write(DlnaCast.wav(clip.samples, clip.rate));
      }
      Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
    } finally {
      tmp.delete();
    }
    if (writes.incrementAndGet() % 24 == 1) trim(context);
  }

  static void trim(Context c) {
    long limit = c.getSharedPreferences("reading_settings", 0).getInt("audioLimit", 256);
    prune(dir(c), Math.max(128, Math.min(1024, limit)) << 20, 10000);
  }

  static void prune(File dir, long limit, int count) {
    File[] files = LibraryFiles.files(dir);
    long used = 0;
    for (File f : files) used += f.length();
    if (used <= limit && files.length <= count) return;
    Arrays.sort(files, Comparator.comparingLong(File::lastModified));
    int remaining = files.length;
    for (File f : files) {
      if (used <= limit && remaining <= count) break;
      if (!f.isFile() || f.getName().endsWith(".part") || f.getName().endsWith(".new")) continue;
      long bytes = f.length();
      if (f.delete()) {
        used -= bytes;
        remaining--;
      }
    }
  }
}
