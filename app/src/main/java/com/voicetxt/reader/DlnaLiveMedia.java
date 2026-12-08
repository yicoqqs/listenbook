package com.voicetxt.reader;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.util.ArrayList;

/** Keeps a bounded window of the live HTTP response for the selected receiver. */
final class DlnaLiveMedia {
    static final class Delivery {
        final int version;
        final long startMs, throughMs;

        Delivery(int version, long startMs, long throughMs) {
            this.version = version;
            this.startMs = startMs;
            this.throughMs = throughMs;
        }
    }

    private static final class Chunk {
        final byte[] bytes;
        final long startMs, endMs;

        Chunk(byte[] bytes, long startMs, long endMs) {
            this.bytes = bytes;
            this.startMs = startMs;
            this.endMs = endMs;
        }
    }

    private final ArrayList<Chunk> chunks = new ArrayList<>();
    private Socket reader;
    private int first, deliveryVersion;
    private long playbackMs, deliveryStartMs, sentThroughMs, durationMs;
    private boolean finished, cancelled;

    synchronized void append(byte[] bytes, long endMs) {
        if (cancelled) return;
        chunks.add(new Chunk(bytes, durationMs, endMs));
        durationMs = endMs;
        notifyAll();
    }

    synchronized boolean advancePlayback(int version, long elapsed) {
        if (version != deliveryVersion || cancelled) return false;
        playbackMs = Math.max(playbackMs, elapsed);
        while (chunks.size() > 1 && chunks.get(0).endMs <= playbackMs - 20000) {
            chunks.remove(0);
            first++;
        }
        return true;
    }

    synchronized Delivery delivery() { return new Delivery(deliveryVersion, deliveryStartMs, sentThroughMs); }
    synchronized long playbackMs() { return playbackMs; }
    synchronized long durationMs() { return durationMs; }
    synchronized boolean finished() { return finished; }

    private int playbackChunk() {
        int index = 0;
        while (index < chunks.size() && chunks.get(index).startMs < playbackMs) index++;
        return first + index;
    }

    synchronized void finish() {
        finished = true;
        notifyAll();
    }

    synchronized void cancel() {
        cancelled = true;
        chunks.clear();
        closeReader();
        notifyAll();
    }

    private void closeReader() {
        if (reader == null) return;
        try { reader.close(); } catch (IOException ignored) {}
        reader = null;
    }

    void writeTo(Socket socket, OutputStream output) throws IOException {
        int next;
        int version;
        synchronized (this) {
            if (cancelled) return;
            closeReader();
            reader = socket;
            version = ++deliveryVersion;
            // A new HTTP response starts at the next decodable point, beyond already played content.
            next = playbackChunk();
            int index = next - first;
            deliveryStartMs = index < chunks.size() ? chunks.get(index).startMs : durationMs;
            sentThroughMs = deliveryStartMs;
            notifyAll();
        }
        try {
            for (;;) {
                Chunk chunk;
                synchronized (this) {
                    for (;;) {
                        if (cancelled || version != deliveryVersion) return;
                        if (next < first) next = playbackChunk();
                        int index = next - first;
                        if (index < chunks.size()) {
                            chunk = chunks.get(index);
                            next++;
                            break;
                        }
                        if (finished) return;
                        wait();
                    }
                }
                output.write(chunk.bytes);
                output.flush();
                synchronized (this) {
                    if (version != deliveryVersion) return;
                    sentThroughMs = chunk.endMs;
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (this) {
                if (reader == socket) reader = null;
            }
        }
    }
}
