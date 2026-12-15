package com.voicetxt.reader;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** Compares every byte, including guards and row padding, with a strided reference copy. */
public final class DlnaYuvTest {
  private static final byte GUARD = (byte) 0x91;

  private static final class Output {
    final ByteBuffer storage;
    final byte[] expected;

    Output(int size, boolean direct) {
      storage = direct ? ByteBuffer.allocateDirect(size) : ByteBuffer.allocate(size);
      expected = new byte[size];
      Arrays.fill(expected, GUARD);
      storage.duplicate().put(expected);
    }

    ByteBuffer plane(int offset, int row, int pixel, int w, int h, byte[] src, int start) {
      for (int y = 0; y < h; y++)
        for (int x = 0; x < w; x++) expected[offset + row * y + pixel * x] = src[start++];
      // A codec can expose only through the final sample, with non-zero position.
      ByteBuffer view = storage.duplicate();
      view.position(offset);
      view.limit(offset + row * (h - 1) + pixel * (w - 1) + 1);
      return view;
    }

    void verify(String label) {
      for (int i = 0; i < expected.length; i++)
        if (storage.get(i) != expected[i]) throw new AssertionError(label + " at byte " + i);
    }
  }

  private static byte[] render(DlnaYuv frame, int seed) {
    byte[] source = frame.beginPage();
    for (int i = 0; i < source.length; i++) source[i] = (byte) (i * 13 + i / 7 + seed);
    return source;
  }

  private static void independent(
      DlnaYuv frame, byte[] src, boolean direct, int pixel, int padding) {
    int row = 8 * pixel + padding, uvRow = 4 * pixel + padding;
    Output y = new Output(row * 6 + 7, direct);
    Output u = new Output(uvRow * 3 + 7, direct);
    Output v = new Output(uvRow * 3 + 7, direct);
    ByteBuffer luma = y.plane(1, row, pixel, 8, 6, src, 0);
    ByteBuffer first = u.plane(2, uvRow, pixel, 4, 3, src, 48);
    ByteBuffer second = v.plane(3, uvRow, pixel, 4, 3, src, 60);
    frame.writeLuma(luma, row, pixel);
    frame.writeChroma(first, uvRow, pixel, second, uvRow, pixel);
    if (luma.position() != 1 || first.position() != 2 || second.position() != 3)
      throw new AssertionError("Changed plane position");
    y.verify("Y");
    u.verify("independent U");
    v.verify("independent V");
  }

  private static void shared(
      DlnaYuv frame, byte[] src, boolean direct, boolean vu, int width, int height, int padding) {
    int area = width * height, row = width + padding;
    Output pair = new Output(row * height / 2 + 7, direct);
    ByteBuffer u = pair.plane(vu ? 3 : 2, row, 2, width / 2, height / 2, src, area);
    ByteBuffer v = pair.plane(vu ? 2 : 3, row, 2, width / 2, height / 2, src, area + area / 4);
    int uLimit = u.limit(), vLimit = v.limit();
    frame.writeChroma(u, row, 2, v, row, 2);
    if (u.position() != (vu ? 3 : 2) || v.position() != (vu ? 2 : 3)
        || u.limit() != uLimit || v.limit() != vLimit)
      throw new AssertionError("Changed shared plane bounds");
    pair.verify(vu ? "VU" : "UV");
  }

  public static void main(String[] args) {
    DlnaYuv frame = new DlnaYuv(8, 6);
    for (boolean direct : new boolean[] {false, true}) {
      byte[] src = render(frame, 11);
      independent(frame, src, direct, 1, 0);
      independent(frame, src, direct, 1, 5);
      shared(frame, src, direct, false, 8, 6, 0);
      shared(frame, src, direct, false, 8, 6, 0);
      // Same stride, same initial bytes, different storage. No alias may be assumed.
      independent(frame, src, direct, 2, 0);
      shared(frame, src, direct, true, 8, 6, 0);
      shared(frame, render(frame, 99), direct, true, 8, 6, 0);
      shared(frame, src, direct, true, 8, 6, 4);
      independent(frame, src, direct, 3, 2);
    }
    DlnaYuv tiny = new DlnaYuv(2, 2);
    shared(tiny, render(tiny, 1), true, false, 2, 2, 0);
    DlnaYuv hd = new DlnaYuv(1280, 720);
    shared(hd, render(hd, 17), true, false, 1280, 720, 0);
    shared(hd, render(hd, 18), true, true, 1280, 720, 0);
    System.out.println("YUV planar, strided and interleaved copies passed");
  }
}
