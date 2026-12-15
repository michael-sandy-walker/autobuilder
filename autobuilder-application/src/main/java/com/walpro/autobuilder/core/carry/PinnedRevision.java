package com.walpro.autobuilder.core.carry;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * T4-FG rule 2: one commit of Autobuilder's own repository, read through git and never through the working tree -- a
 * carry-through starts from what the commit holds, whatever the working tree looks like while it runs.
 *
 * <p>Read-only: {@code rev-parse}, {@code show}, {@code ls-tree}. Nothing here checks out, branches or writes.
 */
public final class PinnedRevision {

    private final Path repo;
    private final String commit;
    private Set<String> paths;

    private PinnedRevision(Path repo, String commit) {
        this.repo = repo;
        this.commit = commit;
    }

    /** Resolves {@code rev} (a commit id, a tag, HEAD) to the full commit id it names now. */
    public static PinnedRevision of(Path repo, String rev) {
        String full = git(repo, "rev-parse", "--verify", rev + "^{commit}").strip();
        return new PinnedRevision(repo, full);
    }

    public String commit() {
        return commit;
    }

    public String shortCommit() {
        return commit.substring(0, Math.min(8, commit.length()));
    }

    public Path repo() {
        return repo;
    }

    /** A file as the commit holds it. */
    public String show(String path) {
        return git(repo, "show", commit + ":" + path);
    }

    /** Whether the commit holds this path as a file. */
    public boolean has(String path) {
        return paths().contains(path);
    }

    /** Every file path the commit holds. */
    public Set<String> paths() {
        if (paths == null) {
            paths = Set.copyOf(List.of(git(repo, "ls-tree", "-r", "--name-only", commit).split("\n")));
        }
        return paths;
    }

    static String git(Path repo, String... args) {
        String[] cmd = new String[args.length + 3];
        cmd[0] = "git";
        cmd[1] = "-C";
        cmd[2] = repo.toString();
        System.arraycopy(args, 0, cmd, 3, args.length);
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
            byte[] out = p.getInputStream().readAllBytes();
            byte[] err = p.getErrorStream().readAllBytes();
            if (!p.waitFor(60, TimeUnit.SECONDS) || p.exitValue() != 0) {
                throw new IllegalStateException("git " + String.join(" ", args) + " failed: "
                        + new String(err, StandardCharsets.UTF_8).strip());
            }
            return new String(out, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("git interrupted", e);
        }
    }
}
