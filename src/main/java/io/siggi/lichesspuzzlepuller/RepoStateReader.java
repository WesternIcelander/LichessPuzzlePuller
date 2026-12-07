package io.siggi.lichesspuzzlepuller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the published state from a repository directory: {@code m.txt} and the {@code d/NNNNN.txt}
 * files of its rating bands (PLAN.md §4.2), and the {@code daily/YYYY.txt} files (§3 Daily puzzles).
 * No {@code m.txt} means an empty repo.
 * <p>
 * Slots listed by other manifest keys are not read (their format is not ours to know). Slot files in
 * {@code d/} that the manifest doesn't list are reported as orphans. Anything inconsistent (a bad
 * manifest, a missing or unparsable band slot, a duplicate puzzle id) is an {@link IOException}:
 * the tool must not build on top of a state it doesn't understand.
 */
public final class RepoStateReader {
    public static final String DATA_DIR = "d";
    private static final Pattern SLOT_FILE = Pattern.compile("(\\d{5})\\.txt");
    static final Pattern DAILY_FILE = Pattern.compile("(\\d{4})\\.txt");

    private RepoStateReader() {
    }

    public static RepoState read(Path repoDir, int slotLimit) throws IOException {
        Manifest manifest = readManifest(repoDir, slotLimit);

        SortedMap<Integer, SlotFile> files = new TreeMap<>();
        for (Band band : manifest.bands()) {
            for (int slot : band.slots()) {
                Path file = repoDir.resolve(SlotFile.fileName(slot));
                if (!Files.isRegularFile(file)) {
                    throw new IOException("band " + band.lo() + "-" + band.hi() + ": "
                            + SlotFile.fileName(slot) + " is missing");
                }
                try {
                    files.put(slot, SlotFile.parse(slot, Files.readString(file, StandardCharsets.UTF_8)));
                } catch (IllegalArgumentException e) {
                    throw new IOException(e.getMessage(), e);
                }
            }
        }

        SortedSet<Integer> used = manifest.usedSlots();
        SortedSet<Integer> orphans = new TreeSet<>();
        Path dataDir = repoDir.resolve(DATA_DIR);
        if (Files.isDirectory(dataDir)) {
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(dataDir)) {
                for (Path p : ds) {
                    Matcher m = SLOT_FILE.matcher(p.getFileName().toString());
                    if (m.matches() && Files.isRegularFile(p)) {
                        int slot = Integer.parseInt(m.group(1));
                        if (!used.contains(slot)) orphans.add(slot);
                    }
                }
            }
        }

        SortedMap<Integer, DailyFile> daily = readDaily(repoDir);

        try {
            return new RepoState(manifest, files, orphans, daily);
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    /**
     * Reads every {@code daily/YYYY.txt} file, whatever the manifest's {@code daily} line says (the validator
     * compares the two). Other names in {@code daily/} are ignored.
     */
    /** Only {@code m.txt}, parsed; {@link Manifest#empty()} if it doesn't exist. No data file is opened. */
    public static Manifest readManifest(Path repoDir, int slotLimit) throws IOException {
        Path manifestFile = repoDir.resolve(Manifest.FILE_NAME);
        if (!Files.exists(manifestFile)) return Manifest.empty();
        try {
            return Manifest.parse(Files.readString(manifestFile, StandardCharsets.UTF_8), slotLimit);
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    static SortedMap<Integer, DailyFile> readDaily(Path repoDir) throws IOException {
        SortedMap<Integer, DailyFile> daily = new TreeMap<>();
        Path dir = repoDir.resolve(DailyFile.DIR);
        if (!Files.isDirectory(dir)) return daily;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                Matcher m = DAILY_FILE.matcher(p.getFileName().toString());
                if (!m.matches() || !Files.isRegularFile(p)) continue;
                int year = Integer.parseInt(m.group(1));
                try {
                    daily.put(year, DailyFile.parse(year, Files.readString(p, StandardCharsets.UTF_8)));
                } catch (IllegalArgumentException e) {
                    throw new IOException(e.getMessage(), e);
                }
            }
        }
        return daily;
    }
}
