package com.voicetxt.reader;

import java.io.*;
import java.net.URI;
import java.nio.charset.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;
import javax.xml.parsers.*;
import org.xml.sax.*;
import org.xml.sax.helpers.DefaultHandler;

/** Cap source bytes and decoded characters separately. Archive entries stay in memory. */
final class BookIO {
  static final int SOURCE_LIMIT = 64 << 20, CHARACTER_LIMIT = 32 << 20;
  static final String FORMATS = "TXT · EPUB · DOCX · PDF · MD · HTML";

  static boolean supports(String s) {
    return s != null
        && s.toLowerCase(Locale.ROOT)
            .matches("(?s).+\\.(txt|epub|docx|pdf|md|markdown|html?|xhtml)");
  }

  static void copy(InputStream in, OutputStream out, int max) throws IOException {
    if (in == null) throw new IOException("Empty document");
    byte[] buf = new byte[32768];
    for (int n; (n = in.read(buf)) != -1; ) {
      if ((max -= n) < 0) throw new IOException("File size limit");
      out.write(buf, 0, n);
    }
  }

  static String readText(InputStream in) throws IOException {
    ByteArrayOutputStream raw = new ByteArrayOutputStream();
    copy(in, raw, SOURCE_LIMIT);
    return decode(raw.toByteArray());
  }

  static String decode(byte[] b) throws IOException {
    if (b.length >= 2 && ((b[0] == -1 && b[1] == -2) || (b[0] == -2 && b[1] == -1)))
      return chars(new ByteArrayInputStream(b), StandardCharsets.UTF_16);
    try {
      return chars(new ByteArrayInputStream(b), StandardCharsets.UTF_8);
    } catch (CharacterCodingException e) {
      return chars(new ByteArrayInputStream(b), Charset.forName("GB18030"));
    }
  }

  static String readStored(InputStream in) throws IOException {
    return chars(in, StandardCharsets.UTF_8);
  }

  static String chars(InputStream in, Charset cs) throws IOException {
    Reader r =
        new InputStreamReader(
            in,
            cs.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT));
    StringBuilder result = new StringBuilder();
    char[] buf = new char[16384];
    boolean cr = false;
    for (int n; (n = r.read(buf)) != -1; ) {
      if (result.length() + n > CHARACTER_LIMIT) throw new IOException("Book too long");
      for (int i = 0; i < n; i++) {
        char ch = buf[i];
        if (ch != 0 && ch != '\uFEFF' && !(ch == '\n' && cr)) result.append(ch == '\r' ? '\n' : ch);
        cr = ch == '\r';
      }
    }
    return result.toString();
  }

  static String html(String html) {
    String visible =
        html.replaceAll("(?is)<!--.*?-->|<(script|style|head)\\b[^>]*>.*?</\\1\\s*>", "")
            .replaceAll(
                "(?i)</?(?:br|p|div|section|h[1-6]|li|tr|blockquote|w:p|w:br)\\b[^>]*>", "\n")
            .replaceAll("<(?:/?[a-zA-Z]|!|\\?)[^>]{0,8192}>", "");
    Matcher m =
        Pattern.compile("&(nbsp|lt|gt|quot|apos|amp|#(?:[xX][0-9a-fA-F]{1,6}|[0-9]{1,7}));")
            .matcher(visible);
    StringBuffer out = new StringBuffer();
    while (m.find()) {
      String token = m.group(1), replacement;
      switch (token) {
        case "nbsp":
          replacement = " ";
          break;
        case "lt":
          replacement = "<";
          break;
        case "gt":
          replacement = ">";
          break;
        case "quot":
          replacement = "\"";
          break;
        case "apos":
          replacement = "'";
          break;
        case "amp":
          replacement = "&";
          break;
        default:
          int cp =
              token.charAt(1) == 'x' || token.charAt(1) == 'X'
                  ? Integer.parseInt(token.substring(2), 16)
                  : Integer.parseInt(token.substring(1));
          replacement =
              cp > 0 && Character.isValidCodePoint(cp) && (cp < 0xd800 || cp > 0xdfff)
                  ? new String(Character.toChars(cp))
                  : "\ufffd";
      }
      m.appendReplacement(out, Matcher.quoteReplacement(replacement));
    }
    m.appendTail(out);
    return out.toString().replaceAll("[\\t ]*\\n[\\t ]*", "\n").replaceAll("\\n{2,}", "\n").trim();
  }

  static String markdown(String input) {
    return input
        .replaceAll("(?m)^ {0,3}#{1,6} +", "")
        .replaceAll("!?\\[([^\\]\\n]*)\\]\\([^\\)\\n]*\\)", "$1")
        .replace("**", "");
  }

  interface Node {
    void read(String tag, Attributes attrs);
  }

  private static void xml(String data, Node node) throws IOException {
    try {
      if (data.contains("<!DOCTYPE") || data.contains("<!ENTITY")) throw new IOException("DTD");
      SAXParserFactory factory = SAXParserFactory.newInstance();
      factory.setNamespaceAware(true);
      factory
          .newSAXParser()
          .parse(
              new InputSource(new StringReader(data)),
              new DefaultHandler() {
                @Override
                public InputSource resolveEntity(String p, String s) throws SAXException {
                  throw new SAXException("External reference");
                }

                @Override
                public void startElement(String uri, String local, String q, Attributes a) {
                  node.read(local, a);
                }
              });
    } catch (Exception e) {
      throw new IOException("Invalid EPUB index", e);
    }
  }

  static String part(ZipFile z, String path, int[] budget) throws IOException {
    ZipEntry entry = z.getEntry(path);
    if (entry == null || entry.isDirectory() || entry.getSize() > budget[0])
      throw new IOException("Invalid document entry");
    try (InputStream in = z.getInputStream(entry)) {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      copy(in, bytes, budget[0]);
      budget[0] -= bytes.size();
      return decode(bytes.toByteArray());
    }
  }

  static String archive(File f, String name) throws IOException {
    try (ZipFile z = new ZipFile(f)) {
      if (z.size() > 12000) throw new IOException("Too many files");
      int[] budget = {SOURCE_LIMIT};
      if (name.toLowerCase(Locale.ROOT).endsWith(".docx"))
        return html(part(z, "word/document.xml", budget));
      String[] opf = {null};
      xml(
          part(z, "META-INF/container.xml", budget),
          (tag, a) -> {
            if ("rootfile".equals(tag) && opf[0] == null) opf[0] = a.getValue("full-path");
          });
      if (opf[0] == null) throw new IOException("Missing rootfile");
      Map<String, String> manifest = new HashMap<>();
      List<String> spine = new ArrayList<>();
      xml(
          part(z, opf[0], budget),
          (tag, a) -> {
            if ("item".equals(tag)) manifest.put(a.getValue("id"), a.getValue("href"));
            if ("itemref".equals(tag) && !"no".equals(a.getValue("linear")))
              spine.add(a.getValue("idref"));
          });
      StringBuilder text = new StringBuilder();
      for (String id : spine) {
        String href = manifest.get(id);
        if (href == null) throw new IOException("Missing chapter");
        URI entry =
            URI.create(opf[0].replace(" ", "%20")).resolve(href.replace(" ", "%20")).normalize();
        if (entry.isAbsolute()
            || entry.getAuthority() != null
            || entry.getPath().startsWith("/")
            || entry.getPath().startsWith("../")) throw new IOException("External chapter");
        String body = html(part(z, entry.getPath(), budget));
        if (body.isEmpty()) continue;
        if ((long) text.length() + body.length() + 2 > CHARACTER_LIMIT)
          throw new IOException("Book too long");
        if (text.length() > 0) text.append("\n\n");
        text.append(body);
      }
      if (text.length() == 0) throw new IOException("Empty EPUB");
      return text.toString();
    }
  }
}
