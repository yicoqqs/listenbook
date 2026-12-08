package com.voicetxt.reader;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Mono PCM produced by a voice, independent of the transport format. */
final class CastPcm {
    final short[] samples;
    final int rate;

    CastPcm(short[] samples, int rate) {
        this.samples = samples;
        this.rate = rate;
    }

    static CastPcm readWave(File path) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(path, "r")) {
            long size = file.length();
            if (size < 44 || size > 16 * 1024 * 1024 || file.readInt() != 0x52494646) throw new IOException("Invalid voice WAVE file");
            file.skipBytes(4);
            if (file.readInt() != 0x57415645) throw new IOException("Voice did not produce WAVE audio");
            int format = 0, channels = 0, rate = 0, bits = 0, stride = 0;
            int dataSize = 0;
            long dataOffset = -1;
            while (file.getFilePointer() + 8 <= size) {
                int type = file.readInt();
                int length = Integer.reverseBytes(file.readInt());
                long start = file.getFilePointer();
                if (length < 0 || start + length > size) throw new IOException("Truncated voice WAVE file");
                if (type == 0x666d7420 && length >= 16) {
                    format = Short.toUnsignedInt(Short.reverseBytes(file.readShort()));
                    channels = Short.toUnsignedInt(Short.reverseBytes(file.readShort()));
                    rate = Integer.reverseBytes(file.readInt());
                    file.skipBytes(4);
                    stride = Short.toUnsignedInt(Short.reverseBytes(file.readShort()));
                    bits = Short.toUnsignedInt(Short.reverseBytes(file.readShort()));
                    if (format == 0xfffe && length >= 40) {
                        file.seek(start + 24);
                        format = Integer.reverseBytes(file.readInt());
                    }
                } else if (type == 0x64617461) {
                    dataOffset = start;
                    dataSize = length;
                }
                if (format != 0 && dataOffset >= 0) break;
                file.seek(start + length + (length & 1));
            }
            boolean integer = format == 1 && (bits == 8 || bits == 16 || bits == 24 || bits == 32);
            boolean floating = format == 3 && bits == 32;
            if ((!integer && !floating) || channels < 1 || channels > 8 || rate < 8000 || rate > 192000 ||
                    stride != channels * (bits / 8) || dataOffset < 0 || dataSize < stride || dataSize % stride != 0) {
                throw new IOException("Unsupported voice WAVE audio format");
            }
            file.seek(dataOffset);
            byte[] data = new byte[dataSize];
            file.readFully(data);
            ByteBuffer input = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            short[] result = new short[dataSize / stride];
            for (int frame = 0; frame < result.length; frame++) {
                int sum = 0;
                for (int channel = 0; channel < channels; channel++) {
                    if (floating) {
                        float sample = input.getFloat();
                        sum += Math.round(Math.max(-1f, Math.min(1f, sample)) * 32767);
                    } else if (bits == 8) {
                        sum += (Byte.toUnsignedInt(input.get()) - 128) << 8;
                    } else if (bits == 16) {
                        sum += input.getShort();
                    } else if (bits == 24) {
                        input.get();
                        sum += Byte.toUnsignedInt(input.get()) | (input.get() << 8);
                    } else {
                        sum += input.getInt() >> 16;
                    }
                }
                result[frame] = (short)(sum / channels);
            }
            return new CastPcm(result, rate);
        }
    }
}
