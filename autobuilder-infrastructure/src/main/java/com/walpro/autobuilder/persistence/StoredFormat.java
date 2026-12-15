package com.walpro.autobuilder.persistence;

/**
 * T4-MJ: the format version a stored project file declares, and the one rule for reading it. A file without a version
 * was written before formats were versioned (2026-12-10) and reads as before; a file from a newer build is refused,
 * not guessed at -- as the journal refuses an event schema it does not read.
 */
public final class StoredFormat {

    /** The field each versioned file carries. */
    public static final String FIELD = "formatVersion";

    private StoredFormat() {}

    /** A stored file this build cannot read, because a newer build wrote it. */
    public static final class NewerFormatException extends IllegalStateException {
        public NewerFormatException(String file, int version, int current) {
            super(file + " is format version " + version + ", written by a newer build; this build reads up to "
                    + current);
        }
    }

    /** Refuses {@code version} when it is newer than {@code current}; {@code null} (unversioned) is readable. */
    public static void requireReadable(String file, Integer version, int current) {
        if (version != null && version > current) throw new NewerFormatException(file, version, current);
    }
}
