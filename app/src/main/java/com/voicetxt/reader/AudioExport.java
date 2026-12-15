package com.voicetxt.reader;

import static com.voicetxt.reader.Ui.t;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.*;

/** Synthesis jobs never publish a partial WAV. The user chooses the output document. */
final class AudioExport {
  final MainActivity a;
  final int start;
  int count;
  volatile boolean running, cancelled;
  boolean automatic;
  final float speed;
  final String language, key;
  final Map<String, SystemSpeaker.Option> available = new HashMap<>();
  final Map<String, VoicePackages.Selection> packages = new HashMap<>();
  final Map<String, String> roles = new HashMap<>();
  volatile PackageSpeaker model;
  volatile SystemSpeaker.FileSynthesis system;
  SystemSpeaker dedicated;
  volatile OfflineTranslation.Session session;
  String active = "";
  ProgressDialog dialog;

  AudioExport(MainActivity a) {
    this.a = a;
    start = a.chapter;
    speed = a.rate;
    language = a.voiceLanguage();
    key = a.systemVoiceKey;
  }

  void menu() {
    if (running) {
      Ui.confirm(a, t(a, "停止生成？", "Stop generation?"), a.book, this::cancel);
      return;
    }
    Ui.menu(
        a,
        t(a, "使用当前音色与语速", "Current voice and rate"),
        new String[] {
          t(a, "缓存本章", "Prepare this chapter"),
          t(a, "从本章缓存 5 章", "Prepare 5 chapters"),
          t(a, "从本章缓存 10 章", "Prepare 10 chapters"),
          t(a, "导出本章 WAV", "Export chapter WAV"),
          t(a, "导出连续 5 章 WAV", "Export 5 chapters"),
          t(a, "导出整本 WAV（最多 2 GB）", "Export whole book (2 GB max)"),
          t(a, "充电时自动缓存下一章", "Prepare next chapter while charging")
              + (a.readingPrefs.getBoolean("chargeOnly", false) ? " ✓" : "")
        },
        i -> {
          if (i == 6) {
            a.readingPrefs
                .edit()
                .putBoolean("chargeOnly", !a.readingPrefs.getBoolean("chargeOnly", false))
                .apply();
            a.tools.autoCache();
            return;
          }
          whole = i == 5;
          count = i == 5 ? a.chapters.size() : new int[] {1, 5, 10, 1, 5}[i];
          if (i < 3) write(null);
          else
            a.startActivityForResult(
                new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("audio/wav")
                    .putExtra(Intent.EXTRA_TITLE, a.book + "-" + (i == 5 ? 1 : start + 1) + ".wav"),
                81);
        });
  }

  void cancel() {
    cancelled = true;
    if (session != null) session.cancel();
    if (model != null) model.stop();
  }

  void check() throws InterruptedIOException {
    if (cancelled
        || a.destroyed
        || automatic && !a.getSystemService(BatteryManager.class).isCharging())
      throw new InterruptedIOException();
  }

  void write(Uri dest) {
    if (running || a.destroyed || a.chapters.isEmpty()) return;
    if (a.playing) a.stop();
    if (!a.ensureReadingVoice()) {
      a.toast(a.getString(R.string.ui_63));
      return;
    }
    running = true;
    String base = a.systemVoiceKey;
    CompletableFuture<Boolean> initialized = new CompletableFuture<>();
    dedicated = new SystemSpeaker(a);
    dedicated.init(
        () -> {
          if (dedicated.initialized) initialized.complete(true);
        });

    VoicePackages voices = VoicePackages.get(a);
    for (VoiceModel v : voices.list(language))
      for (int j = 0; j < v.speakers; j++)
        packages.put(v.key(j), new VoicePackages.Selection(v, j));
    boolean multi = a.readingPrefs.getBoolean("roles", false);
    if (multi)
      for (Map.Entry<String, ?> e : a.readingPrefs.getAll().entrySet())
        if (e.getKey().startsWith("character:") && e.getValue() instanceof String)
          roles.put(e.getKey().substring(10), (String) e.getValue());
    SpeechRules rules =
        new SpeechRules(
            a.readingPrefs.getString("filter", ""),
            a.readingPrefs.getString("dictionary", ""),
            a.readingPrefs.getBoolean("smart", false));
    String target = a.readingLanguage;
    if (!automatic) {
      dialog = new ProgressDialog(a);
      dialog.setTitle(t(a, "生成音频", "Preparing audio"));
      dialog.setMessage(a.book);
      dialog.setCancelable(false);
      dialog.setButton(
          android.content.DialogInterface.BUTTON_NEGATIVE,
          a.getString(android.R.string.cancel),
          (d, w) -> cancel());
      dialog.show();
    }
    a.releaseIdleModel();
    new Thread(
            () -> {
              boolean success = false;
              File tmp = null;
              try (CpuWork wake = new CpuWork(a)) {
                initialized.get(30, TimeUnit.SECONDS);
                for (SystemSpeaker.Option opt : dedicated.options)
                  if (SystemSpeaker.offlineUsable(opt.voice)) available.put(opt.key, opt);
                int first =
                    automatic
                        ? start + 1
                        : count == a.chapters.size() && dest != null && whole ? 0 : start;
                int limit = Math.min(first + count, a.chapters.size());
                if (dest != null) tmp = File.createTempFile("export-", ".wav", a.getCacheDir());
                try (RandomAccessFile output =
                    tmp == null ? null : new RandomAccessFile(tmp, "rw")) {
                  if (output != null) output.seek(44);
                  int clips = 0;
                  for (int i = first; i < limit; i++) {
                    check();
                    MainActivity.Chapter c = a.chapters.get(i);
                    PlaybackWindow window =
                        PlaybackWindow.make(
                            a.text, c.start, c.end, !target.isEmpty(), false, multi, rules);
                    List<String> lines = window.lines;
                    if (!target.isEmpty()) {
                      session = a.translation.session(lines, target, a.text, window.starts);
                      lines = session;
                    }
                    for (int j = 0; j < lines.size(); j++) {
                      check();
                      if (j % 4 == 0 && !automatic) {
                        String progress = a.chapterName(c) + "\n" + (j + 1) + " / " + lines.size();
                        a.runOnUiThread(
                            () -> {
                              if (dialog != null && dialog.isShowing()) dialog.setMessage(progress);
                            });
                      }
                      String role = window.roles.get(j);
                      String voice = roles.get(role.isEmpty() ? "旁白" : role);
                      if (voice == null && !role.isEmpty()) voice = roles.get("对话");
                      if (!available.containsKey(voice) && !packages.containsKey(voice))
                        voice = base;
                      CastPcm clip = render(voice, lines.get(j));
                      check();
                      if (output != null) append(output, clip);
                      clips++;
                    }
                    if (session != null) {
                      session.cancel();
                      session = null;
                    }
                  }
                  if (clips == 0) throw new IOException("No speech");
                  if (output != null) {
                    int bytes = (int) output.length() - 44;
                    byte[] header = DlnaCast.wav(new short[0], 24000);
                    ByteBuffer.wrap(header)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(4, 36 + bytes)
                        .putInt(40, bytes);
                    output.seek(0);
                    output.write(header);
                  }
                }
                check();
                if (dest != null)
                  try (InputStream in = new FileInputStream(tmp);
                      OutputStream out = a.getContentResolver().openOutputStream(dest, "wt")) {
                    BookIO.copy(in, out, Integer.MAX_VALUE);
                  }
                success = true;
              } catch (Exception ex) {
                android.util.Log.w(
                    "ReaderExport", "Audio export failed: " + ex.getClass().getSimpleName());
              } finally {
                if (session != null) session.cancel();
                if (model != null) model.close();
                if (tmp != null) tmp.delete();
                AudioCache.trim(a);
                final boolean ok = success;
                a.runOnUiThread(
                    () -> {
                      running = false;
                      dedicated.close();
                      if (a.destroyed) return;
                      if (dialog != null && dialog.isShowing()) dialog.dismiss();
                      if (!automatic && !cancelled)
                        a.toast(
                            ok
                                ? t(a, "音频生成完成", "Audio ready")
                                : t(
                                    a,
                                    "生成失败，请检查音色、翻译模型和存储空间",
                                    "Check voice, translation model and storage"));
                      a.warmCurrentModel();
                    });
              }
            },
            "Book-audio-export")
        .start();
  }

  boolean whole;

  CastPcm render(String voice, String text) throws Exception {
    VoicePackages.Selection pack = packages.get(voice);
    File file =
        AudioCache.file(a, pack == null ? voice : voice + "|" + pack.pack.digest, speed, text);
    CastPcm saved = AudioCache.read(file);
    if (saved != null) return saved;
    if (!voice.equals(active)) {
      if (model != null) {
        model.close();
        model = null;
      }
      system = null;
      if (pack != null) {
        model = new PackageSpeaker(a, pack, language);
        CompletableFuture<Boolean> ready = new CompletableFuture<>();
        model.init(
            error -> {
              if (error != null) ready.completeExceptionally(error);
              else ready.complete(true);
            });
        ready.get(90, TimeUnit.SECONDS);
      } else {
        SystemSpeaker.Option opt = available.get(voice);
        if (opt == null) throw new IOException();
        system = dedicated.prepareCast(opt, speed);
      }
      active = voice;
    }
    check();
    if (pack != null) {
      CastPcm result =
          AudioCache.pcm(
              model.generate(
                  text, 0, speed, new OfflineSpeaker.CancelCallback(model, model.epoch)));
      if (!file.isFile() || result.samples.length == 0) throw new IOException();
      return result;
    }
    CastPcm result = system.render(text, () -> !cancelled && !a.destroyed);
    check();
    AudioCache.put(a, file, result);
    return result;
  }

  static void append(RandomAccessFile out, CastPcm clip) throws IOException {
    long frames = (long) clip.samples.length * 24000 / clip.rate;
    if (out.length() + 2 * frames > Integer.MAX_VALUE - 128)
      throw new IOException("WAV size limit");
    ByteBuffer b = ByteBuffer.allocate(32768).order(ByteOrder.LITTLE_ENDIAN);
    for (long i = 0; i < frames; i++) {
      double x = i * clip.rate / 24000.0;
      int l = (int) x, r = Math.min(l + 1, clip.samples.length - 1);
      b.putShort(
          (short) Math.round(clip.samples[l] + (clip.samples[r] - clip.samples[l]) * (x - l)));
      if (!b.hasRemaining()) {
        out.write(b.array());
        b.clear();
      }
    }
    out.write(b.array(), 0, b.position());
  }
}
