package com.voicetxt.reader;

import android.content.*;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.*;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.text.PDFTextStripper;
import java.io.*;
import java.nio.charset.*;
import java.util.Locale;

final class DocumentImport {
  static String read(Context context, InputStream in, String name) throws Exception {
    if (!BookIO.supports(name)) throw new IOException("Unsupported file");
    String lower = name.toLowerCase(Locale.ROOT);
    File tmp = File.createTempFile("reading-", ".part", context.getCacheDir());
    try {
      try (OutputStream os = new BufferedOutputStream(new FileOutputStream(tmp))) {
        BookIO.copy(in, os, BookIO.SOURCE_LIMIT);
      }
      if (lower.endsWith(".pdf")) return pdf(context, tmp);
      if (lower.endsWith(".epub") || lower.endsWith(".docx")) return BookIO.archive(tmp, lower);
      String text;
      try (BufferedInputStream stream = new BufferedInputStream(new FileInputStream(tmp))) {
        stream.mark(4);
        int a = stream.read(), b = stream.read();
        stream.reset();
        text =
            BookIO.chars(
                stream,
                (a == 255 && b == 254) || (a == 254 && b == 255)
                    ? StandardCharsets.UTF_16
                    : StandardCharsets.UTF_8);
      } catch (CharacterCodingException broken) {
        try (InputStream stream = new FileInputStream(tmp)) {
          text = BookIO.chars(stream, Charset.forName("GB18030"));
        }
      }
      if (lower.endsWith("htm") || lower.endsWith("html")) return BookIO.html(text);
      if (lower.endsWith(".md") || lower.endsWith(".markdown")) return BookIO.markdown(text);
      return text;
    } finally {
      tmp.delete();
    }
  }

  static String pdf(Context context, File f) throws Exception {
    PDFBoxResourceLoader.init(context.getApplicationContext());
    StringBuilder book = new StringBuilder();
    TextRecognizer ocr = null;
    try (PDDocument pdf = PDDocument.load(f);
        ParcelFileDescriptor fd =
            ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        PdfRenderer renderer = new PdfRenderer(fd)) {
      if (!pdf.getCurrentAccessPermission().canExtractContent() || pdf.getNumberOfPages() > 3000)
        throw new IOException("Unsupported PDF");
      PDFTextStripper stripper = new PDFTextStripper();
      for (int i = 0; i < pdf.getNumberOfPages(); i++) {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        stripper.setStartPage(i + 1);
        stripper.setEndPage(i + 1);
        String text = stripper.getText(pdf).trim();
        if (text.isEmpty()) {
          if (ocr == null)
            ocr = TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
          try (PdfRenderer.Page page = renderer.openPage(i)) {
            double scale = 1800.0 / Math.max(1, Math.max(page.getWidth(), page.getHeight()));
            Bitmap image =
                Bitmap.createBitmap(
                    Math.max(1, (int) (page.getWidth() * scale)),
                    Math.max(1, (int) (page.getHeight() * scale)),
                    Bitmap.Config.ARGB_8888);
            try {
              image.eraseColor(Color.WHITE);
              page.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
              text = Tasks.await(ocr.process(InputImage.fromBitmap(image, 0))).getText();
            } finally {
              image.recycle();
            }
          }
        }
        if (text.length() + book.length() + 2 > BookIO.CHARACTER_LIMIT)
          throw new IOException("Book too long");
        book.append(text).append("\n\n");
      }
      return book.toString();
    } finally {
      if (ocr != null) ocr.close();
    }
  }
}
