package com.voicetxt.reader;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Synthetic documents only. Nothing is read from a user's book or storage provider. */
public final class BookImportTest {
    private static final String CONTAINER = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
            + "<container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\" version=\"1.0\">"
            + "<rootfiles><rootfile full-path=\"OPS/book.opf\" media-type=\"application/oebps-package+xml\"/>"
            + "</rootfiles></container>";
    private static final String PACKAGE = "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\">"
            + "<manifest><item id=\"second\" href=\"pages/2.xhtml\" media-type=\"application/xhtml+xml\"/>"
            + "<item id=\"first\" href=\"pages/a%20b.xhtml#h\" media-type=\"application/xhtml+xml\"/>"
            + "<item id=\"aux\" href=\"pages/toc.xhtml\" media-type=\"application/xhtml+xml\"/></manifest>"
            + "<spine><itemref idref=\"first\"/><itemref idref=\"aux\" linear=\"no\"/>"
            + "<itemref idref=\"second\"/></spine></package>";
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    @FunctionalInterface interface Read { void run() throws Exception; }
    private static void reject(String fixture, Read check) throws Exception {
        try {
            check.run();
            throw new AssertionError("bad document accepted: " + fixture);
        } catch (IOException expected) { /* expected a document-level error */ }
    }

    private static InputStream syntheticAscii(int bytes) {
        return new InputStream() {
            int left = bytes;
            public int read() { return left-- > 0 ? 'A' : -1; }
            public int read(byte[] b,int offset,int n) {
                if (left <= 0) return -1;
                int size=Math.min(left,n);
                Arrays.fill(b,offset,offset+size,(byte)'A');
                left -= size;
                return size;
            }
        };
    }

    private static void invalidInputs() throws Exception {
        reject("null stream", () -> BookIO.readText(null));
        reject("truncated UTF-8", () -> BookIO.readStored(new ByteArrayInputStream(new byte[]{(byte)0xe4,(byte)0xb8})));
        reject("truncated UTF-16", () -> BookIO.readText(new ByteArrayInputStream(new byte[]{-1,-2,63})));
        ByteArrayOutputStream max = new ByteArrayOutputStream();
        BookIO.copy(syntheticAscii(32768),max,32768);
        check(max.size()==32768,"exact size limit rejected");
        if (!Boolean.getBoolean("qa.quick")) {
            reject("source 1 byte over", () -> BookIO.copy(syntheticAscii(BookIO.SOURCE_LIMIT+1),
                    OutputStream.nullOutputStream(),BookIO.SOURCE_LIMIT));
            reject("decoded characters 1 over",
                    () -> BookIO.readStored(syntheticAscii(BookIO.CHARACTER_LIMIT+1)));
        }
        Path fixture = Files.createTempFile("qa-bad-", ".epub");
        try {
            Files.writeString(fixture,"not a document archive");
            reject("broken ZIP", () -> BookIO.archive(fixture.toFile(),"bad.epub"));
            epub(fixture,"<package><manifest></package>");
            reject("invalid EPUB index", () -> BookIO.archive(fixture.toFile(),"bad.epub"));
            epub(fixture,PACKAGE.replaceAll("<itemref [^>]+/>",""));
            reject("empty spine", () -> BookIO.archive(fixture.toFile(),"empty.epub"));
            reject("no Word document body", () -> BookIO.archive(fixture.toFile(),"empty.docx"));
            epub(fixture,PACKAGE.replace("pages/2.xhtml","https://example.invalid/2.xhtml"));
            reject("non-local chapter", () -> BookIO.archive(fixture.toFile(),"missing.epub"));
            epub(fixture,PACKAGE.replace("pages/2.xhtml","pages/part/../2.xhtml"));
            check(BookIO.archive(fixture.toFile(),"local.epub").contains("日落。"),"relative path normalization");
        } finally {
            Files.deleteIfExists(fixture);
        }
        System.out.println("PASS: size boundaries, incomplete encodings, malformed documents, empty spine, relative EPUB path");
    }

    private static void checkEncoding(Charset charset) throws Exception {
        String raw = "\uFEFF第一章\r\n小马\u0000过河。\r这一页有𠮷。\n";
        String expected = "第一章\n小马过河。\n这一页有𠮷。\n";
        String decoded = BookIO.readText(new ByteArrayInputStream(raw.getBytes(charset)));
        check(expected.equals(decoded), "signature or CR/LF handling " + charset);
    }

    private static void largeText() throws Exception {
        int chars = 12 * 1024 * 1024;
        byte[] encoded = "书".repeat(chars).getBytes("GB18030");
        check(encoded.length == 24 * 1024 * 1024, "large file fixture size");
        String decoded = BookIO.readText(new ByteArrayInputStream(encoded));
        check(decoded.length() == chars && decoded.chars().allMatch(c -> c == '书'), "GB18030 corruption");
        byte[] stored = decoded.getBytes(StandardCharsets.UTF_8);
        check(stored.length == 36 * 1024 * 1024, "stored fixture size");
        String restored = BookIO.readStored(new ByteArrayInputStream(stored));
        check(decoded.equals(restored), "converted book cannot open or loses characters");
        System.out.println("PASS: 24 MiB GB18030 -> 36 MiB UTF-8 -> 12,582,912 original characters");
    }

    private static void entry(ZipOutputStream stream, String name, String contents) throws IOException {
        stream.putNextEntry(new ZipEntry(name));
        stream.write(contents.getBytes(StandardCharsets.UTF_8));
        stream.closeEntry();
    }

    private static void epub(Path file, String opf) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            entry(zip, "mimetype", "application/epub+zip");
            entry(zip, "META-INF/container.xml", CONTAINER);
            entry(zip, "OPS/book.opf", opf);
            entry(zip, "OPS/pages/toc.xhtml", "<p>目录页</p>");
            entry(zip, "OPS/pages/2.xhtml", "<html><body><p>第二章 山路</p><p>日落。</p></body></html>");
            entry(zip, "OPS/pages/a b.xhtml", "<html><head><title>隐藏</title></head><body>"
                    + "<script>隐藏</script><style>.隐藏 {}</style><h1 id=\"h\">第一章 &#x51FA;发</h1>"
                    + "<p>小马 &amp; 小猫。</p></body></html>");
        }
    }

    private static void archives() throws Exception {
        Path book = Files.createTempFile("qa-", ".epub");
        Path doc = Files.createTempFile("qa-", ".docx");
        try {
            epub(book, PACKAGE);
            String text = BookIO.archive(book.toFile(), "文本.EPUB");
            check(text.startsWith("第一章 出发") && text.endsWith("日落。"), "spine order or entity");
            check(text.contains("小马 & 小猫。") && !text.contains("目录页") && !text.contains("隐藏"),
                    "EPUB content selection");
            epub(book, PACKAGE.replace("pages/2.xhtml", "broken.xhtml"));
            try {
                BookIO.archive(book.toFile(), "缺正文.epub");
                throw new AssertionError("missing chapter accepted as a complete book");
            } catch (IOException expected) { /* incomplete book */ }
            epub(book, PACKAGE.replace("idref=\"first\"", "idref=\"deleted\""));
            try {
                BookIO.archive(book.toFile(), "缺索引.epub");
                throw new AssertionError("missing spine entry accepted as a complete book");
            } catch (IOException expected) { /* incomplete spine */ }
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(doc))) {
                entry(zip, "word/document.xml", "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">"
                    + "<w:body><w:p><w:r><w:t>第一</w:t></w:r><w:r><w:t>章</w:t></w:r></w:p>"
                    + "<w:p><w:r><w:t>正文。</w:t><w:br/><w:t>第二行。</w:t></w:r></w:p></w:body></w:document>");
                entry(zip, "word/footer.xml", "<w:t>页脚</w:t>");
            }
            String docText = BookIO.archive(doc.toFile(), "文本.DOCX");
            check("第一章\n正文。\n第二行。".equals(docText), "DOCX adjacent runs or line break");
        } finally {
            Files.deleteIfExists(book);
            Files.deleteIfExists(doc);
        }
    }

    public static void main(String[] args) throws Exception {
        for (Charset cs : List.of(StandardCharsets.UTF_8, StandardCharsets.UTF_16LE,
                                 StandardCharsets.UTF_16BE, Charset.forName("GB18030"))) checkEncoding(cs);
        String nearBoundary = "字".repeat(16383) + "\r\n" + "文字";
        check(BookIO.readStored(new ByteArrayInputStream(nearBoundary.getBytes(StandardCharsets.UTF_8)))
              .equals(nearBoundary.replace("\r\n", "\n")), "CRLF crossing read buffer");
        for (String ext : List.of("txt", "epub", "docx", "md", "markdown", "html", "htm", "xhtml", "pdf")) {
            check(BookIO.supports("我的书." + ext.toUpperCase(Locale.ROOT)), "lost format " + ext);
        }
        check(!BookIO.supports("我的书.txt.bak") && !BookIO.supports(null), "incorrect format detection");
        String md = BookIO.markdown("## 第一章\n**小马**[过河](https://example.invalid)");
        check(md.equals("第一章\n小马过河"), "Markdown content");
        check("A\nB".equals(BookIO.html("<html><style>hidden</style><p>A<br/>B</p></html>")), "HTML breaks");
        check("3 < 4, 5 > 1".equals(BookIO.html("<p>3 < 4, 5 > 1</p>")), "math expression lost as a tag");
        check("&#65;".equals(BookIO.html("<p>&amp;#65;</p>")), "HTML entity decoded twice");
        check("😀 😀".equals(BookIO.html("&#x1F600; &#X1F600;")), "hexadecimal entity case");
        check("\ufffd\ufffd\ufffd".equals(BookIO.html("&#0;&#xD800;&#x110000;")), "invalid scalar retained");
        try {
            BookIO.copy(new ByteArrayInputStream(new byte[16]), new ByteArrayOutputStream(), 15);
            throw new AssertionError("size limit ignored");
        } catch (IOException expected) { /* one byte over limit */ }
        archives();
        invalidInputs();
        System.out.println("PASS: 4 encodings, CRLF boundary, formats, EPUB order and failures, DOCX, Markdown, HTML");
        if (!Boolean.getBoolean("qa.quick")) largeText();
    }
}
