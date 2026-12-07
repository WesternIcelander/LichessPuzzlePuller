package io.siggi.lichesspuzzlepuller;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs the {@code git} executable in a fixed working tree via {@link ProcessBuilder}.
 */
public final class Git {
    private final Path workTree;

    public Git(Path workTree) {
        this.workTree = workTree;
    }

    public Path workTree() {
        return workTree;
    }

    /** Result of a git invocation. */
    public record Result(int exitCode, String stdout, String stderr) {
        public boolean ok() {
            return exitCode == 0;
        }
    }

    /**
     * Runs {@code git -C <workTree> args…} and returns its result, whatever the exit code.
     */
    public Result runUnchecked(String... args) throws IOException {
        return runUnchecked(null, args);
    }

    /**
     * Runs {@code git -C <workTree> args…} with {@code stdin} as its standard input ({@code null}: none),
     * and returns its result, whatever the exit code.
     */
    public Result runUnchecked(byte[] stdin, String... args) throws IOException {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.add("-C");
        command.add(workTree.toString());
        command.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(command);
        if (stdin == null) pb.redirectInput(ProcessBuilder.Redirect.from(nullDevice()));
        Process process = pb.start();
        // Feed stdin on its own thread too, so a large input can't deadlock against git's output.
        Thread inWriter = stdin == null ? null : Thread.ofVirtual().start(() -> {
            try (var out = process.getOutputStream()) {
                out.write(stdin);
            } catch (IOException e) {
                // git exited early; its exit code reports the problem.
            }
        });
        // Drain stderr on its own thread so neither pipe can fill up and block git.
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Thread errReader = Thread.ofVirtual().start(() -> copy(process.getErrorStream(), err));
        String stdout;
        try (InputStream in = process.getInputStream()) {
            stdout = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        try {
            int exit = process.waitFor();
            errReader.join();
            if (inWriter != null) inWriter.join();
            return new Result(exit, stdout, err.toString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            process.destroy();
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while running git " + String.join(" ", args), e);
        }
    }

    /**
     * Runs {@code git -C <workTree> args…} and returns its stdout.
     *
     * @throws IOException if git can't be started or exits with a non-zero code
     */
    public String run(String... args) throws IOException {
        return run(null, args);
    }

    /**
     * Runs {@code git -C <workTree> args…} with {@code stdin} as its standard input and returns its stdout.
     *
     * @throws IOException if git can't be started or exits with a non-zero code
     */
    public String run(byte[] stdin, String... args) throws IOException {
        Result r = runUnchecked(stdin, args);
        if (!r.ok()) {
            throw new IOException("git " + String.join(" ", args) + " failed with exit code "
                    + r.exitCode() + ": " + r.stderr().strip());
        }
        return r.stdout();
    }

    private static void copy(InputStream in, ByteArrayOutputStream out) {
        try (in) {
            in.transferTo(out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static java.io.File nullDevice() {
        return new java.io.File(System.getProperty("os.name").startsWith("Windows") ? "NUL" : "/dev/null");
    }
}
