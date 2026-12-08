package com.voicetxt.reader;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Moves the locally muxed MP4 index ahead of its media for progressive HTTP playback. */
final class DlnaMp4 {
    static byte[] fastStart(byte[] movie) throws IOException {
        ByteBuffer data = ByteBuffer.wrap(movie);
        Box media = null, index = null;
        for (int offset = 0; offset < movie.length;) {
            Box box = new Box(data, offset, movie.length);
            if ("mdat".equals(box.type) && media == null) media = box;
            if ("moov".equals(box.type)) index = box;
            offset = box.end;
        }
        if (media == null || index == null) throw new IOException("Missing MP4 media or index");
        if (index.start < media.start) return movie;

        adjustOffsets(data, index.body, index.end, media.start, index.start, index.end - index.start);
        byte[] reordered = new byte[movie.length];
        System.arraycopy(movie, 0, reordered, 0, media.start);
        System.arraycopy(movie, index.start, reordered, media.start, index.end - index.start);
        System.arraycopy(movie, media.start, reordered, media.start + index.end - index.start, index.start - media.start);
        System.arraycopy(movie, index.end, reordered, index.end, movie.length - index.end);
        return reordered;
    }

    private static void adjustOffsets(ByteBuffer data, int from, int end, int oldMedia, int oldIndex, int shift) throws IOException {
        for (int offset = from; offset < end;) {
            Box box = new Box(data, offset, end);
            switch (box.type) {
                case "trak":
                case "mdia":
                case "minf":
                case "stbl":
                    adjustOffsets(data, box.body, box.end, oldMedia, oldIndex, shift);
                    break;
                case "stco":
                case "co64":
                    int width = "stco".equals(box.type) ? 4 : 8;
                    if (box.end - box.body < 8) throw new IOException("Invalid MP4 chunk table");
                    int count = data.getInt(box.body + 4);
                    int start = box.body + 8;
                    if (count < 0 || count > (box.end - start) / width) throw new IOException("Invalid MP4 chunk count");
                    for (int i = 0; i < count; i++) {
                        int at = start + i * width;
                        long old = width == 4 ? Integer.toUnsignedLong(data.getInt(at)) : data.getLong(at);
                        if (old >= oldMedia && old < oldIndex) {
                            if (width == 4) data.putInt(at, (int) (old + shift));
                            else data.putLong(at, old + shift);
                        }
                    }
                    break;
                default:
                    break;
            }
            offset = box.end;
        }
    }

    private static final class Box {
        final String type;
        final int start, body, end;

        Box(ByteBuffer data, int start, int limit) throws IOException {
            if (limit - start < 8) throw new IOException("Incomplete MP4 box");
            int header = 8;
            long size = Integer.toUnsignedLong(data.getInt(start));
            if (size == 1) {
                header = 16;
                if (limit - start < header) throw new IOException("Incomplete MP4 box size");
                size = data.getLong(start + 8);
            } else if (size == 0) {
                size = limit - start;
            }
            if (size < header || size > limit - start) throw new IOException("Invalid MP4 box size");
            type = new String(data.array(), start + 4, 4, StandardCharsets.US_ASCII);
            this.start = start;
            body = start + header;
            end = start + (int) size;
        }
    }

    private DlnaMp4() {}
}
