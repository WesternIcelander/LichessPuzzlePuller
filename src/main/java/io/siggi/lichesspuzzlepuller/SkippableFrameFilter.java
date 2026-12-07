package io.siggi.lichesspuzzlepuller;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

/**
 * Removes zstd skippable frames from a zstd stream, passing regular frames through unchanged.
 * <p>
 * aircompressor's {@code ZstdInputStream} rejects skippable frames, but the Lichess file has them
 * (it's written by a parallel compressor that puts one before each frame). This stream walks the
 * frame structure (frame header, block headers, checksum) without decoding anything, so it knows
 * where each frame ends. See RFC 8878 §3.1.
 */
final class SkippableFrameFilter extends InputStream {
    static final int ZSTD_MAGIC = 0xFD2FB528;
    static final int SKIPPABLE_MAGIC = 0x184D2A50; // low 4 bits are free

    private enum State { FRAME_START, BLOCK_HEADER, CHECKSUM }

    private final InputStream in;
    private State state = State.FRAME_START;
    private boolean checksum;
    /** Header bytes read from {@code in} that still have to be returned. */
    private final byte[] pending = new byte[18];
    private int pendingPos;
    private int pendingLen;
    /** Payload bytes that can be copied straight from {@code in}. */
    private long passRemaining;
    private boolean eof;

    SkippableFrameFilter(InputStream in) {
        this.in = in;
    }

    @Override
    public int read() throws IOException {
        byte[] b = new byte[1];
        return read(b, 0, 1) < 0 ? -1 : b[0] & 0xFF;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (len == 0) return 0;
        while (pendingPos == pendingLen && passRemaining == 0) {
            if (eof || !advance()) {
                eof = true;
                return -1;
            }
        }
        if (pendingPos < pendingLen) {
            int n = Math.min(len, pendingLen - pendingPos);
            System.arraycopy(pending, pendingPos, b, off, n);
            pendingPos += n;
            return n;
        }
        int n = in.read(b, off, (int) Math.min(len, passRemaining));
        if (n < 0) throw new EOFException("Truncated zstd frame");
        passRemaining -= n;
        return n;
    }

    /** Reads the next structural element. Returns false at a clean end of stream (between frames). */
    private boolean advance() throws IOException {
        pendingPos = 0;
        pendingLen = 0;
        switch (state) {
            case FRAME_START -> {
                int first = in.read();
                if (first < 0) return false;
                pending[0] = (byte) first;
                readFully(1, 3);
                int magic = intLE(0);
                if ((magic & 0xFFFFFFF0) == SKIPPABLE_MAGIC) {
                    readFully(4, 4);
                    in.skipNBytes(Integer.toUnsignedLong(intLE(4)));
                    pendingLen = 0;
                    return true;
                }
                if (magic != ZSTD_MAGIC) {
                    throw new IOException("Not a zstd frame: magic " + Integer.toHexString(magic));
                }
                readFully(4, 1);
                int descriptor = pending[4] & 0xFF;
                int fcsFlag = descriptor >>> 6;
                boolean singleSegment = (descriptor & 0x20) != 0;
                checksum = (descriptor & 0x04) != 0;
                int dictIdSize = new int[]{0, 1, 2, 4}[descriptor & 0x03];
                int fcsSize = new int[]{singleSegment ? 1 : 0, 2, 4, 8}[fcsFlag];
                int rest = (singleSegment ? 0 : 1) + dictIdSize + fcsSize;
                readFully(5, rest);
                state = State.BLOCK_HEADER;
            }
            case BLOCK_HEADER -> {
                readFully(0, 3);
                int header = (pending[0] & 0xFF) | (pending[1] & 0xFF) << 8 | (pending[2] & 0xFF) << 16;
                boolean last = (header & 1) != 0;
                int type = (header >>> 1) & 3;
                int size = header >>> 3;
                passRemaining = switch (type) {
                    case 0, 2 -> size; // raw, compressed
                    case 1 -> 1;       // RLE: one byte, repeated
                    default -> throw new IOException("Reserved zstd block type");
                };
                state = !last ? State.BLOCK_HEADER : checksum ? State.CHECKSUM : State.FRAME_START;
            }
            case CHECKSUM -> {
                passRemaining = 4;
                state = State.FRAME_START;
            }
        }
        return true;
    }

    private void readFully(int pos, int n) throws IOException {
        if (in.readNBytes(pending, pos, n) != n) throw new EOFException("Truncated zstd frame");
        pendingLen = pos + n;
    }

    private int intLE(int pos) {
        return (pending[pos] & 0xFF) | (pending[pos + 1] & 0xFF) << 8
                | (pending[pos + 2] & 0xFF) << 16 | (pending[pos + 3] & 0xFF) << 24;
    }

    @Override
    public void close() throws IOException {
        in.close();
    }
}
