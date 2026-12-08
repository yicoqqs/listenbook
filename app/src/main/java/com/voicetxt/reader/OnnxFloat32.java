package com.voicetxt.reader;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/** Expands FP16 tensors in a self-contained VITS graph for CPU inference. */
final class OnnxFloat32 {
    private static final int FLOAT = 1, FLOAT16 = 10;
    private static final int VARINT = 0, FIXED64 = 1, SIZED = 2, FIXED32 = 5;
    private static final int MAX_DEPTH = 32;

    private enum Message {
        MODEL, GRAPH, NODE, ATTRIBUTE, TENSOR, SPARSE, VALUE, TYPE, ELEMENT, WRAPPED, MAP
    }

    private final RandomAccessFile input, output;
    private final VoiceArchive.Cancel cancel;
    private final byte[] bytes = new byte[32768], floats = new byte[65536];
    private boolean changed;

    private OnnxFloat32(RandomAccessFile input, RandomAccessFile output, VoiceArchive.Cancel cancel) {
        this.input = input;
        this.output = output;
        this.cancel = cancel;
    }

    static boolean convert(File source, File destination, VoiceArchive.Cancel cancel) throws IOException {
        try (RandomAccessFile input = new RandomAccessFile(source, "r");
                RandomAccessFile output = new RandomAccessFile(destination, "rw")) {
            output.setLength(0);
            OnnxFloat32 conversion = new OnnxFloat32(input, output, cancel);
            conversion.rewrite(Message.MODEL, input.length(), 0, "");
            if (conversion.changed) output.getFD().sync();
            return conversion.changed;
        }
    }

    private void rewrite(Message message, long end, int depth, String typeAttribute) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("ONNX graph nesting is too deep");
        long begin = input.getFilePointer();
        boolean half = message == Message.TENSOR && scalar(begin, end, 2) == FLOAT16;
        if (half && (scalar(begin, end, 14) != 0 || find(begin, end, 13, SIZED) != null)) {
            throw new IOException("ONNX tensor uses external data");
        }
        boolean convertAttribute = message == Message.ATTRIBUTE && !typeAttribute.isEmpty() &&
                typeAttribute.equals(string(begin, end, 1));
        String nodeAttribute = message == Message.NODE ? dtypeAttribute(begin, end) : "";
        input.seek(begin);
        while (input.getFilePointer() < end) {
            cancel.check();
            Field field = field(end);
            if (field.wire == VARINT && field.value == FLOAT16 &&
                    (half && field.id == 2 || message == Message.ELEMENT && field.id == 1 ||
                            convertAttribute && field.id == 3)) {
                putVar(field.tag);
                putVar(FLOAT);
                changed = true;
            } else if (half && field.id == 9 && field.wire == SIZED) {
                rawTensor(field);
            } else if (half && field.id == 5 && (field.wire == SIZED || field.wire == VARINT)) {
                integerTensor(field);
            } else {
                Message child = field.wire == SIZED ? child(message, field.id) : null;
                if (child == null) {
                    copy(field.start, field.end);
                } else {
                    putVar(field.tag);
                    long lengthAt = reserveLength();
                    input.seek(field.content);
                    rewrite(child, field.end, depth + 1, nodeAttribute);
                    finishLength(lengthAt);
                }
            }
            input.seek(field.end);
        }
    }

    private String dtypeAttribute(long start, long end) throws IOException {
        String op = string(start, end, 4);
        if (op.equals("Cast")) return standardDomain(start, end) ? "to" : "";
        switch (op) {
            case "RandomNormal": case "RandomNormalLike": case "RandomUniform": case "RandomUniformLike":
            case "EyeLike": case "Bernoulli": case "Multinomial":
                return standardDomain(start, end) ? "dtype" : "";
            default: return "";
        }
    }

    private boolean standardDomain(long start, long end) throws IOException {
        String domain = string(start, end, 7);
        return domain.isEmpty() || domain.equals("ai.onnx");
    }

    private static Message child(Message message, int id) {
        switch (message) {
            case MODEL: return id == 7 ? Message.GRAPH : null;
            case GRAPH:
                if (id == 1) return Message.NODE;
                if (id == 5) return Message.TENSOR;
                if (id >= 11 && id <= 13) return Message.VALUE;
                return id == 15 ? Message.SPARSE : null;
            case NODE: return id == 5 ? Message.ATTRIBUTE : null;
            case ATTRIBUTE:
                if (id == 5 || id == 10) return Message.TENSOR;
                if (id == 6 || id == 11) return Message.GRAPH;
                if (id == 14 || id == 15) return Message.TYPE;
                return id == 22 || id == 23 ? Message.SPARSE : null;
            case SPARSE: return id == 1 || id == 2 ? Message.TENSOR : null;
            case VALUE: return id == 2 ? Message.TYPE : null;
            case TYPE:
                if (id == 1 || id == 8) return Message.ELEMENT;
                if (id == 4 || id == 9) return Message.WRAPPED;
                return id == 5 ? Message.MAP : null;
            case WRAPPED: return id == 1 ? Message.TYPE : null;
            case MAP: return id == 2 ? Message.TYPE : null;
            default: return null;
        }
    }

    private void rawTensor(Field field) throws IOException {
        long size = field.end - field.content;
        if ((size & 1) != 0 || size > Integer.MAX_VALUE / 2) throw new IOException("Invalid ONNX FP16 data");
        putVar(field.tag);
        putVar(size * 2);
        input.seek(field.content);
        while (size > 0) {
            cancel.check();
            int count = (int)Math.min(size, bytes.length);
            input.readFully(bytes, 0, count);
            for (int i = 0; i < count; i += 2) {
                floatBytes(halfToFloat((bytes[i] & 0xff) | ((bytes[i + 1] & 0xff) << 8)), i * 2);
            }
            output.write(floats, 0, count * 2);
            size -= count;
        }
    }

    private void integerTensor(Field field) throws IOException {
        if (field.wire == VARINT) {
            putVar((4 << 3) | FIXED32);
            floatBytes(halfToFloat((int)field.value & 0xffff), 0);
            output.write(floats, 0, 4);
            return;
        }
        putVar((4 << 3) | SIZED);
        long lengthAt = reserveLength();
        input.seek(field.content);
        int count = 0;
        while (input.getFilePointer() < field.end) {
            floatBytes(halfToFloat((int)OnnxMetadata.var(input) & 0xffff), count);
            count += 4;
            if (count == floats.length) {
                cancel.check();
                output.write(floats);
                count = 0;
            }
        }
        if (input.getFilePointer() != field.end) throw new IOException("Truncated ONNX FP16 tensor");
        output.write(floats, 0, count);
        finishLength(lengthAt);
    }

    private static int halfToFloat(int half) {
        int sign = (half & 0x8000) << 16;
        int exponent = (half >>> 10) & 31;
        int fraction = half & 1023;
        if (exponent == 0) {
            if (fraction == 0) return sign;
            int shift = Integer.numberOfLeadingZeros(fraction) - 21;
            return sign | ((113 - shift) << 23) | (((fraction << shift) & 1023) << 13);
        }
        int biased = exponent == 31 ? 255 : exponent + 112;
        return sign | (biased << 23) | (fraction << 13);
    }

    private void floatBytes(int bits, int at) {
        floats[at] = (byte)bits;
        floats[at + 1] = (byte)(bits >>> 8);
        floats[at + 2] = (byte)(bits >>> 16);
        floats[at + 3] = (byte)(bits >>> 24);
    }

    private long scalar(long start, long end, int id) throws IOException {
        Field match = find(start, end, id, VARINT);
        return match == null ? 0 : match.value;
    }

    private String string(long start, long end, int id) throws IOException {
        Field match = find(start, end, id, SIZED);
        if (match == null) return "";
        if (match.end - match.content > 64) return "(long field)";
        byte[] value = new byte[(int)(match.end - match.content)];
        input.readFully(value);
        return new String(value, StandardCharsets.UTF_8);
    }

    private Field find(long start, long end, int id, int wire) throws IOException {
        input.seek(start);
        while (input.getFilePointer() < end) {
            cancel.check();
            Field field = field(end);
            if (field.id == id && field.wire == wire) return field;
            input.seek(field.end);
        }
        return null;
    }

    private static final class Field {
        final long start, tag, content, end, value;
        final int id, wire;
        Field(long start, long tag, long content, long end, long value) {
            this.start = start;
            this.tag = tag;
            this.content = content;
            this.end = end;
            this.value = value;
            id = (int)(tag >>> 3);
            wire = (int)(tag & 7);
        }
    }

    private Field field(long limit) throws IOException {
        long start = input.getFilePointer(), tag = OnnxMetadata.var(input);
        if (tag < 8 || tag > 0xffffffffL) throw new IOException("Invalid ONNX field tag");
        int wire = (int)(tag & 7);
        long value = 0, size = 0;
        if (wire == SIZED) size = OnnxMetadata.var(input);
        else if (wire == VARINT) value = OnnxMetadata.var(input);
        else if (wire == FIXED32) size = 4;
        else if (wire == FIXED64) size = 8;
        else throw new IOException("Unsupported ONNX wire type");
        long content = input.getFilePointer();
        if (size < 0 || size > limit - content) throw new IOException("Truncated ONNX field");
        return new Field(start, tag, content, content + size, value);
    }

    private void copy(long start, long end) throws IOException {
        input.seek(start);
        while (start < end) {
            cancel.check();
            int count = (int)Math.min(end - start, bytes.length);
            input.readFully(bytes, 0, count);
            output.write(bytes, 0, count);
            start += count;
        }
    }

    private void putVar(long value) throws IOException {
        while (value > 127) {
            output.write((int)value | 0x80);
            value >>>= 7;
        }
        output.write((int)value);
    }

    // Keep a fixed five-byte protobuf varint so large tensors can be streamed and backpatched.
    private long reserveLength() throws IOException {
        long at = output.getFilePointer();
        output.write(new byte[5]);
        return at;
    }

    private void finishLength(long at) throws IOException {
        long end = output.getFilePointer(), size = end - at - 5;
        if (size > Integer.MAX_VALUE) throw new IOException("ONNX graph is too large");
        output.seek(at);
        for (int i = 0; i < 4; i++) {
            output.write((int)size | 0x80);
            size >>>= 7;
        }
        output.write((int)size);
        output.seek(end);
    }
}
