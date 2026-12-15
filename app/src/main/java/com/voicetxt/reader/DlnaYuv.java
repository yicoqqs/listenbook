package com.voicetxt.reader;

import java.nio.ByteBuffer;

/** Copies a rendered I420 page into successive flexible YUV420 encoder inputs. */
final class DlnaYuv {
  private final int width, height, area;
  private final byte[] page;
  private byte[] interleaved;
  private int packedFirst = -1;

  DlnaYuv(int width, int height) {
    if (width <= 0 || height <= 0 || ((width | height) & 1) != 0)
      throw new IllegalArgumentException("Expected even YUV420 dimensions");
    this.width = width;
    this.height = height;
    area = Math.multiplyExact(width, height);
    page = new byte[Math.addExact(area, area / 2)];
  }

  byte[] beginPage() {
    packedFirst = -1;
    return page;
  }

  void writeLuma(ByteBuffer y, int rowStride, int pixelStride) {
    writePlane(y, rowStride, pixelStride, 0, width, height);
  }

  void writeChroma(ByteBuffer u, int uRow, int uPixel, ByteBuffer v, int vRow, int vPixel) {
    int samples = area / 4;
    if (uPixel == 2 && vPixel == 2 && uRow == width && vRow == width && samples > 1
        && u.remaining() >= 2 * samples - 1 && v.remaining() >= 2 * samples - 1) {
      // The layout can vary between input images. Only the packed page is reused.
      if (adjacent(u, v)) {
        writePacked(u, v, area, area + samples);
        return;
      }
      if (adjacent(v, u)) {
        writePacked(v, u, area + samples, area);
        return;
      }
    }
    writePlane(u, uRow, uPixel, area, width / 2, height / 2);
    writePlane(v, vRow, vPixel, area + samples, width / 2, height / 2);
  }

  // Stride 2 also occurs on independent planes. Test a writable sample for
  // actual aliasing, without modifying any padding or trusting equal bytes.
  private static boolean adjacent(ByteBuffer first, ByteBuffer second) {
    int slot = first.position() + 1, sample = second.position();
    byte original = second.get(sample);
    if (first.get(slot) != original) return false;
    byte probe = (byte) ~original;
    second.put(sample, probe);
    try {
      return first.get(slot) == probe;
    } finally {
      second.put(sample, original);
    }
  }

  private void writePacked(ByteBuffer first, ByteBuffer second, int from, int other) {
    if (packedFirst != from) {
      if (interleaved == null) interleaved = new byte[area / 2];
      for (int i = 0; i < area / 4; i++) {
        interleaved[2 * i] = page[from + i];
        interleaved[2 * i + 1] = page[other + i];
      }
      packedFirst = from;
    }
    // Each plane may end exactly at its final sample. The final byte of the
    // pair is then only addressable through the second plane's view.
    int last = interleaved.length - 1;
    first.duplicate().put(interleaved, 0, last);
    second.put(second.position() + last - 1, interleaved[last]);
  }

  private void writePlane(
      ByteBuffer plane, int rowStride, int pixelStride, int offset, int cols, int rows) {
    ByteBuffer output = plane.duplicate();
    if (pixelStride == 1 && rowStride == cols) {
      output.put(page, offset, cols * rows);
      return;
    }
    int base = output.position();
    for (int row = 0; row < rows; row++) {
      int target = base + row * rowStride, start = offset + row * cols;
      if (pixelStride == 1) {
        output.position(target);
        output.put(page, start, cols);
      } else {
        for (int column = 0; column < cols; column++)
          output.put(target + column * pixelStride, page[start + column]);
      }
    }
  }
}
