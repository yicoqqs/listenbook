package com.voicetxt.reader;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.SystemClock;
import android.text.Layout;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Encodes locally rendered reading videos for DLNA receivers. */
final class DlnaReadingVideo {
    static final int WIDTH = 1280;
    static final int HEIGHT = 720;
    private static final int FPS = 12;
    static final int SAMPLE_RATE = 48000;
    private static final int FRAME_BYTES = WIDTH * HEIGHT * 3 / 2;
    private static final int MAX_MP4_BYTES = 20 * 1024 * 1024;
    static final long LONG_VIDEO_MS = 180000;

    static final class Page {
        final String book, chapter, source;
        final int chapterStart, chapterEnd, start, end;
        final boolean night;
        final float progress;
        final String progressLabel;

        Page(String book, String chapter, String source, int chapterStart, int chapterEnd,
                int start, int end, boolean night, Locale locale) {
            this.book = book;
            this.chapter = chapter;
            this.source = source;
            this.chapterStart = chapterStart;
            this.chapterEnd = chapterEnd;
            this.start = start;
            this.end = end;
            this.night = night;
            this.progress = ChapterProgress.fraction(start, chapterStart, chapterEnd);
            this.progressLabel = String.format(locale, "%.1f%%", progress * 100);
        }
    }

    static final class Segment {
        final int index, sampleRate;
        final short[] pcm;
        final Page page;

        Segment(int index, short[] pcm, int sampleRate, Page page) {
            this.index = index;
            this.pcm = pcm;
            this.sampleRate = sampleRate;
            this.page = page;
        }
    }

    static final class Movie {
        final byte[] bytes;
        final long durationMs;
        final long[] startsMs;

        Movie(byte[] bytes, long durationMs, long[] startsMs) {
            this.bytes = bytes;
            this.durationMs = durationMs;
            this.startsMs = startsMs;
        }
    }

    static Movie encode(File cache, List<Segment> segments, BooleanSupplier current) throws IOException {
        return encodeMp4(cache, segments, true, current);
    }

    static Movie encodeMp4(File cache, List<Segment> segments, boolean withVideo, BooleanSupplier current)
            throws IOException {
        Tracks tracks = encodeTracks(segments, withVideo, current);
        return new Movie(mux(cache, tracks.video, tracks.audio, tracks.durationUs, current),
                tracks.durationUs / 1000, tracks.startsMs);
    }

    static Movie encodeLongMp4(File cache, List<Segment> segments, boolean withVideo, BooleanSupplier current)
            throws IOException {
        Tracks tracks = encodeTracks(segments, withVideo, current, LONG_VIDEO_MS + 1000, true);
        return new Movie(mux(cache, tracks.video, tracks.audio, tracks.durationUs, current),
                tracks.durationUs / 1000, tracks.startsMs);
    }

    static final class Tracks {
        final Encoded video, audio;
        final long durationUs;
        final long[] startsMs;

        Tracks(Encoded video, Encoded audio, long durationUs, long[] startsMs) {
            this.video = video;
            this.audio = audio;
            this.durationUs = durationUs;
            this.startsMs = startsMs;
        }
    }

    static Tracks encodeTracks(List<Segment> segments, boolean withVideo, BooleanSupplier current) throws IOException {
        return encodeTracks(segments, withVideo, current, 90000, false);
    }

    private static Tracks encodeTracks(List<Segment> segments, boolean withVideo, BooleanSupplier current,
            long maxMs, boolean longVideo) throws IOException {
        int[] starts = pcmOffsets(segments, SAMPLE_RATE, maxMs);
        int total = starts[segments.size()];
        long[] startsMs = new long[segments.size()];
        for (int i = 0; i < startsMs.length; i++) startsMs[i] = starts[i] * 1000L / SAMPLE_RATE;
        long durationUs = total * 1_000_000L / SAMPLE_RATE;
        Encoded video = withVideo ? encodeVideo(segments, starts, durationUs, longVideo, current) : null;
        int[] audioSegment = {0};
        MediaFormat audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1);
        audioFormat.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        audioFormat.setInteger(MediaFormat.KEY_BIT_RATE, 96000);
        Encoded sound = encodeTrack(MediaFormat.MIMETYPE_AUDIO_AAC, audioFormat, total, durationUs, current,
                (codec, index, offset) -> {
                    ByteBuffer input = codec.getInputBuffer(index).order(ByteOrder.LITTLE_ENDIAN);
                    input.clear();
                    int samples = Math.min(Math.min(input.remaining() / 2, 1024), total - offset);
                    if (samples == 0) throw new IOException("AAC input buffer is empty");
                    ShortBuffer pcm = input.asShortBuffer();
                    for (int at = offset; at < offset + samples;) {
                        int part = audioSegment[0];
                        int end = Math.min(offset + samples, starts[part + 1]);
                        resample(segments.get(part), at - starts[part], end - starts[part], SAMPLE_RATE, pcm);
                        at = end;
                        if (at == starts[part + 1]) audioSegment[0]++;
                    }
                    codec.queueInputBuffer(index, 0, samples * 2, offset * 1_000_000L / SAMPLE_RATE, 0);
                    return offset + samples;
                });
        return new Tracks(video, sound, durationUs, startsMs);
    }

    static int[] pcmOffsets(List<Segment> segments, int rate) throws IOException {
        return pcmOffsets(segments, rate, 90000);
    }

    private static int[] pcmOffsets(List<Segment> segments, int rate, long maxMs) throws IOException {
        if (segments.isEmpty()) throw new IOException("Empty DLNA media");
        int[] starts = new int[segments.size() + 1];
        for (int i = 0; i < segments.size(); i++) {
            Segment segment = segments.get(i);
            if (segment.sampleRate <= 0 || segment.pcm.length == 0) throw new IOException("Empty DLNA speech");
            int count = Math.max(1, (int) Math.round((double) segment.pcm.length * rate / segment.sampleRate));
            starts[i + 1] = Math.addExact(starts[i], count);
        }
        if (starts[segments.size()] > maxMs * rate / 1000) throw new IOException("DLNA media segment is too long");
        return starts;
    }

    static short[] joinPcm(List<Segment> segments, int[] starts, int rate, BooleanSupplier current) {
        short[] audio = new short[starts[segments.size()]];
        ShortBuffer output = ShortBuffer.wrap(audio);
        for (int i = 0; i < segments.size(); i++) {
            checkCurrent(current);
            resample(segments.get(i), 0, starts[i + 1] - starts[i], rate, output);
        }
        return audio;
    }

    private static void resample(Segment segment, int from, int to, int rate, ShortBuffer output) {
        if (rate == segment.sampleRate) {
            output.put(segment.pcm, from, to - from);
            return;
        }
        for (int at = from; at < to; at++) {
            double source = (double) at * segment.sampleRate / rate;
            int before = Math.min((int) source, segment.pcm.length - 1);
            int after = Math.min(before + 1, segment.pcm.length - 1);
            output.put((short) Math.round(segment.pcm[before]
                    + (segment.pcm[after] - segment.pcm[before]) * (source - before)));
        }
    }

    private static Encoded encodeVideo(List<Segment> segments, int[] starts, long durationUs, boolean longVideo,
            BooleanSupplier current) throws IOException {
        MediaFormat videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT);
        videoFormat.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
        videoFormat.setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709);
        videoFormat.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED);
        videoFormat.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
        videoFormat.setInteger(MediaFormat.KEY_BIT_RATE, longVideo ? 600_000 : 850_000);
        videoFormat.setInteger(MediaFormat.KEY_FRAME_RATE, longVideo ? 4 : FPS);
        videoFormat.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
        List<Long> readingFrames = new ArrayList<>();
        if (longVideo) {
            // Still pages need few frames, but the first frame of each spoken segment must be on its cue.
            for (int i = 0; i < segments.size(); i++) {
                long end = starts[i + 1] * 1_000_000L / SAMPLE_RATE;
                for (long time = starts[i] * 1_000_000L / SAMPLE_RATE; time < end; time += 250000) {
                    readingFrames.add(time);
                }
            }
        }
        int frames = longVideo ? readingFrames.size() : (int) ((durationUs * FPS + 999_999) / 1_000_000);
        int[] pageIndex = {-1};
        byte[] picture = new byte[FRAME_BYTES];
        return encodeTrack(MediaFormat.MIMETYPE_VIDEO_AVC, videoFormat, frames, durationUs, current,
                (codec, index, frame) -> {
                    long timestamp = longVideo ? readingFrames.get(frame) : frame * 1_000_000L / FPS;
                    int sample = (int) ((timestamp * SAMPLE_RATE + 500000) / 1_000_000L);
                    int page = Math.max(0, pageIndex[0]);
                    while (page + 1 < segments.size() && starts[page + 1] <= sample) page++;
                    if (page != pageIndex[0]) {
                        drawYuv(segments.get(page).page, picture);
                        pageIndex[0] = page;
                    }
                    try (Image image = codec.getInputImage(index)) {
                        if (image == null) throw new IOException("Encoder did not provide a YUV input image");
                        writePlanes(image.getPlanes(), picture);
                    }
                    codec.queueInputBuffer(index, 0, FRAME_BYTES, timestamp, 0);
                    return frame + 1;
                });

    }

    private interface EncoderInput {
        int queue(MediaCodec codec, int index, int position) throws IOException;
    }

    static final class Sample {
        final byte[] data;
        final long timeUs;
        final int flags;
        Sample(ByteBuffer output, MediaCodec.BufferInfo info) {
            output.position(info.offset).limit(info.offset + info.size);
            data = new byte[info.size];
            output.get(data);
            timeUs = Math.max(0, info.presentationTimeUs);
            flags = info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME;
        }
    }

    static final class Encoded {
        MediaFormat format;
        final ArrayList<Sample> samples = new ArrayList<>();
    }

    private static Encoded encodeTrack(String mime, MediaFormat format, int length, long endUs,
            BooleanSupplier current, EncoderInput feed) throws IOException {
        checkCurrent(current);
        MediaCodec codec = MediaCodec.createEncoderByType(mime);
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
            Encoded track = new Encoded();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int position = 0, bytes = 0;
            boolean inputEnded = false;
            long stall = SystemClock.elapsedRealtime() + 8000;
            while (SystemClock.elapsedRealtime() < stall) {
                checkCurrent(current);
                boolean queued = false;
                if (!inputEnded) {
                    int index = codec.dequeueInputBuffer(10000);
                    if (index >= 0) {
                        if (position < length) {
                            position = feed.queue(codec, index, position);
                        } else {
                            codec.queueInputBuffer(index, 0, 0, endUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputEnded = true;
                        }
                        queued = true;
                        stall = SystemClock.elapsedRealtime() + 8000;
                    }
                }
                int index = codec.dequeueOutputBuffer(info, queued ? 0 : 10000);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track.format = codec.getOutputFormat();
                } else if (index >= 0) {
                    boolean end = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        bytes += info.size;
                        if (bytes > MAX_MP4_BYTES) throw new IOException("DLNA video output is too large");
                        track.samples.add(new Sample(codec.getOutputBuffer(index), info));
                    }
                    codec.releaseOutputBuffer(index, false);
                    if (end) {
                        if (track.format == null || track.samples.isEmpty()) throw new IOException("Encoder produced no media");
                        return track;
                    }
                    stall = SystemClock.elapsedRealtime() + 8000;
                }
            }
            throw new IOException("DLNA video encoder timed out");
        } finally {
            codec.release();
        }
    }

    private static byte[] mux(File cache, Encoded video, Encoded audio, long endUs, BooleanSupplier current) throws IOException {
        checkCurrent(current);
        File file = File.createTempFile("dlna-reading-", ".mp4", cache);
        try (RandomAccessFile destination = new RandomAccessFile(file, "rw")) {
            // Keep the generated excerpt private and let Android reclaim it even if the app exits.
            if (!file.delete()) throw new IOException("Could not unlink the temporary DLNA video");
            MediaMuxer muxer = new MediaMuxer(destination.getFD(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            try {
                int videoTrack = video == null ? -1 : muxer.addTrack(video.format);
                int audioTrack = muxer.addTrack(audio.format);
                int videoSamples = video == null ? 0 : video.samples.size();
                muxer.start();
                int v = 0, a = 0;
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                while (v < videoSamples || a < audio.samples.size()) {
                    checkCurrent(current);
                    boolean nextVideo = a == audio.samples.size() || (v < videoSamples
                            && video.samples.get(v).timeUs <= audio.samples.get(a).timeUs);
                    Sample sample = nextVideo ? video.samples.get(v++) : audio.samples.get(a++);
                    info.set(0, sample.data.length, sample.timeUs, sample.flags);
                    muxer.writeSampleData(nextVideo ? videoTrack : audioTrack, ByteBuffer.wrap(sample.data), info);
                }
                if (videoTrack >= 0) {
                    info.set(0, 0, endUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                    muxer.writeSampleData(videoTrack, ByteBuffer.allocate(0), info);
                }
                muxer.stop();
            } finally {
                muxer.release();
            }
            long length = destination.length();
            if (length <= 0 || length > MAX_MP4_BYTES) throw new IOException("Invalid DLNA video size");
            byte[] bytes = new byte[(int) length];
            destination.seek(0);
            destination.readFully(bytes);
            return DlnaMp4.fastStart(bytes);
        } finally {
            if (file.exists()) file.delete();
        }
    }

    private static void checkCurrent(BooleanSupplier current) {
        if (!current.getAsBoolean()) throw new CancellationException();
    }

    private static void drawYuv(Page page, byte[] target) {
        Bitmap bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        try {
            drawPage(page, new Canvas(bitmap));
            int[] pixels = new int[WIDTH * HEIGHT];
            bitmap.getPixels(pixels, 0, WIDTH, 0, 0, WIDTH, HEIGHT);
            int chroma = WIDTH * HEIGHT;
            for (int row = 0; row < HEIGHT; row++) {
                for (int column = 0; column < WIDTH; column++) {
                    int pixel = pixels[row * WIDTH + column];
                    int red = (pixel >> 16) & 255, green = (pixel >> 8) & 255, blue = pixel & 255;
                    target[row * WIDTH + column] = (byte) (((47 * red + 157 * green + 16 * blue + 128) >> 8) + 16);
                    if ((row & 1) == 0 && (column & 1) == 0) {
                        int offset = row / 2 * (WIDTH / 2) + column / 2;
                        target[chroma + offset] = (byte) (((-26 * red - 87 * green + 112 * blue + 128) >> 8) + 128);
                        target[chroma + chroma / 4 + offset] = (byte) (((112 * red - 102 * green - 10 * blue + 128) >> 8) + 128);
                    }
                }
            }
        } finally {
            bitmap.recycle();
        }
    }

    private static void writePlanes(Image.Plane[] planes, byte[] source) {
        int offset = 0;
        for (int plane = 0; plane < 3; plane++) {
            int width = plane == 0 ? WIDTH : WIDTH / 2;
            int height = plane == 0 ? HEIGHT : HEIGHT / 2;
            ByteBuffer buffer = planes[plane].getBuffer();
            int base = buffer.position();
            int rowStride = planes[plane].getRowStride(), pixelStride = planes[plane].getPixelStride();
            for (int row = 0; row < height; row++) {
                int target = base + row * rowStride, start = offset + row * width;
                if (pixelStride == 1) {
                    buffer.position(target);
                    buffer.put(source, start, width);
                } else {
                    for (int column = 0; column < width; column++) {
                        buffer.put(target + column * pixelStride, source[start + column]);
                    }
                }
            }
            offset += width * height;
        }
    }

    private static void drawPage(Page page, Canvas canvas) {
        int background = page.night ? 0xff171a20 : 0xfffff7eb;
        int ink = page.night ? 0xfff4efe7 : 0xff262120;
        int muted = page.night ? 0xffbcb8be : 0xff68564f;
        int active = page.night ? 0xff573b33 : 0xffffdfad;
        int accent = page.night ? 0xffffbd97 : 0xff96372b;
        final int left = 82, width = WIDTH - left * 2, top = 171, bottom = HEIGHT - 72;
        canvas.drawColor(background);
        TextPaint header = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        header.setColor(muted);
        header.setTextSize(26);
        canvas.drawText(TextUtils.ellipsize(page.book.replace('\n', ' '), header, width, TextUtils.TruncateAt.END).toString(), left, 68, header);
        header.setTextSize(38);
        header.setColor(ink);
        header.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        canvas.drawText(TextUtils.ellipsize(page.chapter.replace('\n', ' '), header, width, TextUtils.TruncateAt.END).toString(), left, 126, header);

        TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        text.setColor(ink);
        text.setTextSize(39);
        int from = Math.max(page.chapterStart, page.start - 105);
        int to = Math.min(page.chapterEnd, Math.max(page.end, page.start + 220));
        if (from > page.chapterStart && Character.isLowSurrogate(page.source.charAt(from))) from--;
        if (to < page.chapterEnd && Character.isLowSurrogate(page.source.charAt(to))) to++;
        SpannableString excerpt = new SpannableString(page.source.substring(from, to));
        int start = page.start - from, end = page.end - from;
        excerpt.setSpan(new BackgroundColorSpan(active), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        excerpt.setSpan(new ForegroundColorSpan(accent), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        StaticLayout layout = StaticLayout.Builder.obtain(excerpt, 0, excerpt.length(), text, width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).setLineSpacing(10, 1).build();
        int first = Math.max(0, layout.getLineForOffset(start) - 2);
        int last = layout.getLineForOffset(Math.max(start, end - 1));
        while (first < layout.getLineForOffset(start) && layout.getLineBottom(last) - layout.getLineTop(first) > bottom - top) first++;
        canvas.save();
        canvas.clipRect(left, top, left + width, bottom);
        canvas.translate(left, top - layout.getLineTop(first));
        layout.draw(canvas);
        canvas.restore();

        Paint progress = new Paint(Paint.ANTI_ALIAS_FLAG);
        progress.setTypeface(header.getTypeface());
        progress.setTextSize(32);
        progress.setTextAlign(Paint.Align.RIGHT);
        float labelRight = left + width;
        float barRight = labelRight - 152;
        float barTop = HEIGHT - 53, barBottom = HEIGHT - 45;
        progress.setColor(active);
        canvas.drawRoundRect(left, barTop, barRight, barBottom, 4, 4, progress);
        progress.setColor(accent);
        if (page.progress > 0) {
            float fillRight = left + (barRight - left) * page.progress;
            canvas.drawRoundRect(left, barTop, fillRight, barBottom, 4, 4, progress);
        }
        canvas.drawText(page.progressLabel, labelRight, HEIGHT - 38, progress);
    }

    private DlnaReadingVideo() {}
}
