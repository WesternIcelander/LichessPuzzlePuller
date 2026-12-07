package io.siggi.lichesspuzzlepuller;

import io.airlift.compress.zstd.ZstdOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class DecompressorTest {
    @TempDir
    Path dir;

    static final String CSV = """
            PuzzleId,FEN,Moves,Rating,RatingDeviation,Popularity,NbPlays,Themes,GameUrl,OpeningTags,DailyDate
            00008,r6k/pp2r2p/4Rp1Q/3p4/8/1N1P2R1/PqP2bPP/7K b - - 0 24,f2g3 e6e7 b2b1 b3c1 b1c1 h6c1,1866,76,94,7037,crushing hangingPiece long middlegame,https://lichess.org/787zsVup/black#47,,
            """;
    static final Instant ZST_TIME = Instant.parse("2026-12-01T10:15:30Z");

    private Path zst() {
        return dir.resolve(SourceDownloader.FILE_NAME);
    }

    private Path csv() {
        return dir.resolve(Decompressor.FILE_NAME);
    }

    private void writeZst(String content, Instant mtime) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (OutputStream out = new ZstdOutputStream(bytes)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
        Files.write(zst(), bytes.toByteArray());
        Files.setLastModifiedTime(zst(), FileTime.from(mtime));
    }

    @Test
    void decompressesWhenCsvMissing() throws IOException {
        writeZst(CSV, ZST_TIME);
        Decompressor.Result r = Decompressor.ensure(dir, zst());
        assertTrue(r.decompressed());
        assertEquals(csv(), r.file());
        assertEquals(CSV, Files.readString(csv()));
        assertEquals(Files.size(csv()), r.size());
        assertEquals(ZST_TIME, Files.getLastModifiedTime(csv()).toInstant());
        assertFalse(Files.exists(dir.resolve(Decompressor.PART_FILE_NAME)));
    }

    @Test
    void largeInputRoundTrips() throws IOException {
        String big = CSV.repeat(20_000); // a few MB: several zstd blocks
        writeZst(big, ZST_TIME);
        assertTrue(Decompressor.ensure(dir, zst()).decompressed());
        assertEquals(big, Files.readString(csv()));
    }

    @Test
    void handlesSkippableFramesLikeTheLichessFile() throws IOException {
        byte[] a = SkippableFrameFilterTest.compress(CSV);
        byte[] b = SkippableFrameFilterTest.compress("tail\n");
        Files.write(zst(), SkippableFrameFilterTest.concat(
                SkippableFrameFilterTest.skippable(0, new byte[]{1, 2, 3, 4}), a,
                SkippableFrameFilterTest.skippable(0, new byte[]{5, 6, 7, 8}), b));
        Files.setLastModifiedTime(zst(), FileTime.from(ZST_TIME));
        assertTrue(Decompressor.ensure(dir, zst()).decompressed());
        assertEquals(CSV + "tail\n", Files.readString(csv()));
    }

    @Test
    void secondRunSkips() throws IOException {
        writeZst(CSV, ZST_TIME);
        Decompressor.ensure(dir, zst());
        Files.writeString(csv(), "marker");
        Files.setLastModifiedTime(csv(), FileTime.from(ZST_TIME));
        Decompressor.Result r = Decompressor.ensure(dir, zst());
        assertFalse(r.decompressed());
        assertEquals("marker", Files.readString(csv()));
    }

    @Test
    void redecompressesWhenZstIsNewer() throws IOException {
        writeZst(CSV, ZST_TIME);
        Decompressor.ensure(dir, zst());
        String next = CSV + "0000D,fen,e2e4 e7e5,1500,80,90,1000,opening,url,,\n";
        Instant nextTime = Instant.parse("2027-01-01T09:00:00Z");
        writeZst(next, nextTime);
        assertTrue(Decompressor.ensure(dir, zst()).decompressed());
        assertEquals(next, Files.readString(csv()));
        assertEquals(nextTime, Files.getLastModifiedTime(csv()).toInstant());
    }

    @Test
    void redecompressesWhenCsvIsOlder() throws IOException {
        writeZst(CSV, ZST_TIME);
        Files.writeString(csv(), "stale");
        Files.setLastModifiedTime(csv(), FileTime.from(ZST_TIME.minusSeconds(3600)));
        assertTrue(Decompressor.ensure(dir, zst()).decompressed());
        assertEquals(CSV, Files.readString(csv()));
    }

    @Test
    void skipsWhenCsvIsNewer() throws IOException {
        writeZst(CSV, ZST_TIME);
        Files.writeString(csv(), "newer than the zst");
        Files.setLastModifiedTime(csv(), FileTime.from(ZST_TIME.plusSeconds(86_400)));
        Decompressor.Result r = Decompressor.ensure(dir, zst());
        assertFalse(r.decompressed());
        assertEquals("newer than the zst", Files.readString(csv()));
    }

    @Test
    void subSecondDifferenceCountsAsEqual() throws IOException {
        writeZst(CSV, ZST_TIME.plusMillis(900));
        Files.writeString(csv(), "same second");
        Files.setLastModifiedTime(csv(), FileTime.from(ZST_TIME));
        assertFalse(Decompressor.ensure(dir, zst()).decompressed());
        assertEquals("same second", Files.readString(csv()));
    }

    @Test
    void stalePartFileIsReplaced() throws IOException {
        writeZst(CSV, ZST_TIME);
        Files.writeString(dir.resolve(Decompressor.PART_FILE_NAME), "garbage from an interrupted run, much longer than needed");
        assertTrue(Decompressor.ensure(dir, zst()).decompressed());
        assertEquals(CSV, Files.readString(csv()));
        assertFalse(Files.exists(dir.resolve(Decompressor.PART_FILE_NAME)));
    }

    @Test
    void corruptZstFailsAndKeepsOldCsv() throws IOException {
        Files.writeString(zst(), "this is not zstd data at all");
        Files.setLastModifiedTime(zst(), FileTime.from(ZST_TIME));
        Files.writeString(csv(), "old");
        Files.setLastModifiedTime(csv(), FileTime.from(ZST_TIME.minusSeconds(60)));
        IOException e = assertThrows(IOException.class, () -> Decompressor.ensure(dir, zst()));
        assertTrue(e.getMessage().contains("Decompressing"), e.getMessage());
        assertEquals("old", Files.readString(csv()));
        assertFalse(Files.exists(dir.resolve(Decompressor.PART_FILE_NAME)));
    }

    @Test
    void truncatedZstFailsAndLeavesNoCsv() throws IOException {
        writeZst(CSV.repeat(1000), ZST_TIME);
        byte[] all = Files.readAllBytes(zst());
        Files.write(zst(), java.util.Arrays.copyOf(all, all.length / 2));
        assertThrows(IOException.class, () -> Decompressor.ensure(dir, zst()));
        assertFalse(Files.exists(csv()));
        assertFalse(Files.exists(dir.resolve(Decompressor.PART_FILE_NAME)));
    }

    @Test
    void missingZstFails() {
        assertThrows(IOException.class, () -> Decompressor.ensure(dir, zst()));
        assertFalse(Files.exists(csv()));
    }
}
