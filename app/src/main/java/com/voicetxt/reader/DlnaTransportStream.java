package com.voicetxt.reader;

import android.media.MediaCodec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Packetizes the reading encoder's H.264/AAC output across successive batches. */
final class DlnaTransportStream {
    static final class Fragment {
        final byte[] bytes;
        final long endMs;

        Fragment(byte[] bytes, long endMs) {
            this.bytes = bytes;
            this.endMs = endMs;
        }
    }

    private static final int VIDEO_PID = 0x100, AUDIO_PID = 0x101, PMT_PID = 0x1000;
    private static final byte[] PAT = table(0x00, 0x00, 0x01, 0xc1, 0x00, 0x00, 0x00, 0x01, 0xf0, 0x00);
    private static final byte[] PMT = table(0x02, 0x00, 0x01, 0xc1, 0x00, 0x00, 0xe1, 0x00, 0xf0, 0x00,
            0x1b, 0xe1, 0x00, 0xf0, 0x00, 0x0f, 0xe1, 0x01, 0xf0, 0x00);
    private static final byte[] AUDIO_PMT = table(0x02, 0x00, 0x01, 0xc1, 0x00, 0x00, 0xe1, 0x01, 0xf0, 0x00,
            0x0f, 0xe1, 0x01, 0xf0, 0x00);
    private final boolean transport;
    private final int[] counters = new int[PMT_PID + 1];
    private long clockUs;

    DlnaTransportStream(boolean transport) {
        this.transport = transport;
    }

    List<Fragment> append(DlnaReadingVideo.Tracks tracks) throws IOException {
        List<Fragment> fragments = new ArrayList<>();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int v = 0, a = 0;
        int videoCount = tracks.video == null ? 0 : tracks.video.samples.size();
        // Keep the encoder's tail so speech at the end of a batch is not cut off.
        int audioCount = tracks.audio.samples.size();
        if (audioCount == 0) throw new IOException("Missing encoded speech");
        while (v < videoCount || a < audioCount) {
            if (v < videoCount && (a >= audioCount || tracks.video.samples.get(v).timeUs <= audioTime(a))) {
                DlnaReadingVideo.Sample sample = tracks.video.samples.get(v++);
                long pts = ticks(sample.timeUs);
                boolean key = (sample.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                ByteArrayOutputStream payload = new ByteArrayOutputStream();
                byte[] delimiter = {0, 0, 0, 1, 9, (byte)0xf0};
                payload.write(delimiter, 0, delimiter.length);
                if (key) {
                    split(fragments, out, sample.timeUs);
                    packetize(out, 0, PAT, -1, false);
                    packetize(out, PMT_PID, PMT, -1, false);
                    annexB(payload, tracks.video.format.getByteBuffer("csd-0"));
                    annexB(payload, tracks.video.format.getByteBuffer("csd-1"));
                }
                annexB(payload, ByteBuffer.wrap(sample.data));
                packetize(out, VIDEO_PID, pes(0xe0, pts, payload.toByteArray()), pts - 9000, key);
            } else {
                byte[] frame = adts(tracks.audio.samples.get(a).data);
                boolean audioOnly = tracks.video == null;
                if (audioOnly && a % 16 == 0) split(fragments, out, audioTime(a));
                if (transport) {
                    long pts = ticks(audioTime(a));
                    if (audioOnly && a % 4 == 0) {
                        packetize(out, 0, PAT, -1, false);
                        packetize(out, PMT_PID, AUDIO_PMT, -1, false);
                    }
                    packetize(out, AUDIO_PID, pes(0xc0, pts, frame), audioOnly ? pts - 9000 : -1, false);
                } else {
                    out.write(frame, 0, frame.length);
                }
                a++;
            }
        }
        long durationUs = Math.max(tracks.durationUs, audioTime(audioCount));
        split(fragments, out, durationUs);
        clockUs += durationUs;
        return fragments;
    }

    private void split(List<Fragment> fragments, ByteArrayOutputStream out, long atUs) {
        if (out.size() == 0) return;
        fragments.add(new Fragment(out.toByteArray(), (clockUs + atUs) / 1000));
        out.reset();
    }

    private long ticks(long offsetUs) { return 9000 + (clockUs + offsetUs) * 90 / 1000; }

    private static long audioTime(int frame) { return frame * 1_024_000_000L / DlnaReadingVideo.SAMPLE_RATE; }

    private static byte[] adts(byte[] raw) throws IOException {
        int length = raw.length + 7;
        if (length > 0x1fff) throw new IOException("Invalid AAC frame size");
        byte[] packet = new byte[length];
        packet[0] = (byte)0xff;
        packet[1] = (byte)0xf1;
        packet[2] = 0x4c; // AAC-LC, 48 kHz
        packet[3] = (byte)(0x40 | length >> 11); // Mono
        packet[4] = (byte)(length >> 3);
        packet[5] = (byte)((length << 5) | 0x1f);
        packet[6] = (byte)0xfc;
        System.arraycopy(raw, 0, packet, 7, raw.length);
        return packet;
    }

    private static void annexB(ByteArrayOutputStream out, ByteBuffer encoded) throws IOException {
        if (encoded == null || !encoded.hasRemaining()) return;
        ByteBuffer bytes = encoded.duplicate();
        byte[] data = new byte[bytes.remaining()];
        bytes.get(data);
        if (data.length > 3 && data[0] == 0 && data[1] == 0 &&
                (data[2] == 1 || data[2] == 0 && data[3] == 1)) {
            out.write(data, 0, data.length);
            return;
        }
        bytes = ByteBuffer.wrap(data);
        while (bytes.hasRemaining()) {
            if (bytes.remaining() < 4) throw new IOException("Truncated AVC sample");
            int length = bytes.getInt();
            if (length <= 0 || length > bytes.remaining()) throw new IOException("Invalid AVC NAL length");
            out.write(0);
            out.write(0);
            out.write(0);
            out.write(1);
            out.write(data, bytes.position(), length);
            bytes.position(bytes.position() + length);
        }
    }

    private static byte[] table(int id, int... body) {
        byte[] bytes = new byte[1 + 3 + body.length + 4]; // PSI payload starts with a zero pointer.
        bytes[1] = (byte)id;
        bytes[2] = (byte)0xb0;
        bytes[3] = (byte)(body.length + 4);
        for (int i = 0; i < body.length; i++) bytes[i + 4] = (byte)body[i];
        int crc = -1;
        for (int i = 1; i < bytes.length - 4; i++) {
            crc ^= Byte.toUnsignedInt(bytes[i]) << 24;
            for (int bit = 0; bit < 8; bit++) crc = (crc << 1) ^ (crc < 0 ? 0x04c11db7 : 0);
        }
        ByteBuffer.wrap(bytes).putInt(bytes.length - 4, crc);
        return bytes;
    }

    private static byte[] pes(int id, long stamp, byte[] data) {
        int length = id == 0xe0 ? 0 : data.length + 8;
        ByteBuffer block = ByteBuffer.allocate(14 + data.length);
        block.putInt(0x100 | id).putShort((short)length).put((byte)0x80).put((byte)0x80).put((byte)5);
        block.put((byte)(0x21 | ((stamp >> 29) & 0x0e))).put((byte)(stamp >> 22));
        block.put((byte)(1 | ((stamp >> 14) & 0xfe))).put((byte)(stamp >> 7));
        block.put((byte)(1 | ((stamp << 1) & 0xfe))).put(data);
        return block.array();
    }

    private void packetize(ByteArrayOutputStream out, int pid, byte[] data, long pcr, boolean key) {
        byte[] packet = new byte[188];
        for (int offset = 0; offset < data.length;) {
            Arrays.fill(packet, (byte)0xff);
            boolean first = offset == 0;
            boolean clock = first && pcr >= 0;
            int count = Math.min(data.length - offset, clock ? 176 : 184);
            int adaptation = 184 - count;
            packet[0] = 0x47;
            packet[1] = (byte)((pid >> 8) | (first ? 0x40 : 0));
            packet[2] = (byte)pid;
            packet[3] = (byte)((adaptation == 0 ? 0x10 : 0x30) | (counters[pid]++ & 0xf));
            if (adaptation > 0) {
                packet[4] = (byte)(adaptation - 1);
                if (adaptation > 1) packet[5] = (byte)((clock ? 0x10 : 0) | (first && key ? 0x40 : 0));
                if (clock) {
                    packet[6] = (byte)(pcr >> 25);
                    packet[7] = (byte)(pcr >> 17);
                    packet[8] = (byte)(pcr >> 9);
                    packet[9] = (byte)(pcr >> 1);
                    packet[10] = (byte)((pcr << 7) | 0x7e);
                    packet[11] = 0;
                }
            }
            System.arraycopy(data, offset, packet, 4 + adaptation, count);
            out.write(packet, 0, packet.length);
            offset += count;
        }
    }
}
