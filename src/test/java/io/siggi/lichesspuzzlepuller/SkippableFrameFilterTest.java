package io.siggi.lichesspuzzlepuller;

import io.airlift.compress.zstd.ZstdInputStream;
import io.airlift.compress.zstd.ZstdOutputStream;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class SkippableFrameFilterTest {
    static byte[] compress(String s) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (OutputStream out = new ZstdOutputStream(bytes)) {
            out.write(s.getBytes(StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }

    static byte[] skippable(int magicLowBits, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeIntLE(out, SkippableFrameFilter.SKIPPABLE_MAGIC | magicLowBits);
        writeIntLE(out, content.length);
        out.writeBytes(content);
        return out.toByteArray();
    }

    static void writeIntLE(ByteArrayOutputStream out, int v) {
        out.write(v);
        out.write(v >>> 8);
        out.write(v >>> 16);
        out.write(v >>> 24);
    }

    static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.writeBytes(p);
        return out.toByteArray();
    }

    static byte[] filter(byte[] in) throws IOException {
        try (InputStream f = new SkippableFrameFilter(new ByteArrayInputStream(in))) {
            return f.readAllBytes();
        }
    }

    static String decode(byte[] zst) throws IOException {
        try (InputStream in = new ZstdInputStream(new SkippableFrameFilter(new ByteArrayInputStream(zst)))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void passesPlainFramesUnchanged() throws IOException {
        byte[] a = compress("hello ".repeat(50_000));
        byte[] b = compress("world");
        byte[] both = concat(a, b);
        assertArrayEquals(both, filter(both));
        assertEquals("hello ".repeat(50_000) + "world", decode(both));
    }

    @Test
    void dropsSkippableFramesAnywhere() throws IOException {
        // Like pzstd: a skippable frame (holding the next frame's size) before every frame, plus one at the end.
        byte[] a = compress("first frame,");
        byte[] b = compress("second frame");
        byte[] stream = concat(
                skippable(0, new byte[]{1, 2, 3, 4}), a,
                skippable(0xF, new byte[0]), b,
                skippable(5, "trailing seek table".getBytes(StandardCharsets.UTF_8)));
        assertArrayEquals(concat(a, b), filter(stream));
        assertEquals("first frame,second frame", decode(stream));
    }

    @Test
    void handlesHandBuiltRawAndRleBlocksWithChecksumFlagAndDictId() throws IOException {
        // Frame header: descriptor with FCS flag 0, not single-segment, checksum on, dict-id 1 byte.
        ByteArrayOutputStream f = new ByteArrayOutputStream();
        writeIntLE(f, SkippableFrameFilter.ZSTD_MAGIC);
        f.write(0b0000_0101);       // descriptor
        f.write(0x00);              // window descriptor
        f.write(0x07);              // dictionary id
        int raw = (3 << 3) | (0 << 1);       // raw block, 3 bytes, not last
        f.write(raw); f.write(raw >>> 8); f.write(raw >>> 16);
        f.writeBytes("abc".getBytes(StandardCharsets.UTF_8));
        int rle = (10 << 3) | (1 << 1) | 1;  // RLE block, 10 bytes, last
        f.write(rle); f.write(rle >>> 8); f.write(rle >>> 16);
        f.write('x');
        f.writeBytes(new byte[]{9, 9, 9, 9}); // checksum
        byte[] frame = f.toByteArray();
        byte[] after = compress("next");
        byte[] stream = concat(frame, skippable(0, new byte[8]), after);
        assertArrayEquals(concat(frame, after), filter(stream));
    }

    @Test
    void truncatedFrameFails() throws IOException {
        byte[] a = compress("some data ".repeat(10_000));
        assertThrows(IOException.class, () -> filter(Arrays.copyOf(a, a.length / 2)));
        assertThrows(IOException.class, () -> filter(Arrays.copyOf(a, 6)));
    }

    @Test
    void truncatedSkippableFrameFails() {
        byte[] s = skippable(0, new byte[100]);
        assertThrows(IOException.class, () -> filter(Arrays.copyOf(s, 50)));
    }

    @Test
    void garbageFails() {
        IOException e = assertThrows(IOException.class,
                () -> filter("not zstd".getBytes(StandardCharsets.UTF_8)));
        assertTrue(e.getMessage().contains("magic"), e.getMessage());
    }

    @Test
    void emptyStreamIsEmpty() throws IOException {
        assertEquals(0, filter(new byte[0]).length);
    }

    @Test
    void singleByteReads() throws IOException {
        byte[] a = compress("byte by byte");
        byte[] stream = concat(skippable(0, new byte[]{1}), a);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = new SkippableFrameFilter(new ByteArrayInputStream(stream))) {
            int c;
            while ((c = in.read()) >= 0) out.write(c);
        }
        assertArrayEquals(a, out.toByteArray());
    }
}
