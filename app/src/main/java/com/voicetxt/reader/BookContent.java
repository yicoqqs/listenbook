package com.voicetxt.reader;

import android.content.Context;
import java.io.*;
import java.security.*;
import java.util.*;

/** Per-operation index of the immutable, decoded UTF-8 books, never the source path or title.
 *  Only open existing files whose byte lengths match an incoming document. Used on LibraryDb.io. */
final class BookContent {
  private final Context app;
  private final Map<Long, List<String>> lengths = new HashMap<>();
  private final Map<String, List<String>> hashes = new HashMap<>();
  private final MessageDigest sha;
  private final byte[] buffer = new byte[32768];

  BookContent(Context app, Set<String> active, boolean includeRemoved) {
    this.app = app;
    try {
      sha = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
    for (File f : LibraryFiles.files(app.getFilesDir())) {
      String name = f.getName();
      if (!name.startsWith("book_") || !name.endsWith(".txt") || name.length() <= 9) continue;
      String id = name.substring(5, name.length() - 4);
      if (!LibraryFiles.valid(id)) continue;
      if (!active.contains(id) && !(includeRemoved && ShelfStore.recoverable(app, id))) continue;
      lengths.computeIfAbsent(f.length(), ignored -> new ArrayList<>()).add(id);
    }
  }

  String digest(File f) throws IOException {
    try (InputStream in = new FileInputStream(f)) {
      return digest(in, f.length());
    }
  }

  String digest(InputStream in, long size) throws IOException {
    sha.reset();
    long total = 0;
    for (int n; (n = in.read(buffer)) != -1;) {
      if ((total += n) > size) throw new IOException("Unexpected book length");
      sha.update(buffer, 0, n);
    }
    if (total != size) throw new IOException("Incomplete book");
    return android.util.Base64.encodeToString(sha.digest(), android.util.Base64.NO_WRAP);
  }

  List<String> matches(long length, String hash) throws IOException {
    List<String> candidates = lengths.remove(length);
    if (candidates != null) {
      for (String id : candidates) {
        File file = app.getFileStreamPath(LibraryFiles.book(id));
        if (file.isFile()) hashes.computeIfAbsent(digest(file), k -> new ArrayList<>()).add(id);
      }
    }
    return hashes.getOrDefault(hash, Collections.emptyList());
  }
}
