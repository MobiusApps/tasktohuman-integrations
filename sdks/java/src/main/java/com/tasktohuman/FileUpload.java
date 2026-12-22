package com.tasktohuman;

import java.nio.file.Path;
import java.util.Objects;

/**
 * A file to upload: its name (the type is checked by name and content) and its bytes.
 *
 * @param name the file name
 * @param content the bytes; read again when a request is retried
 */
public record FileUpload(String name, RequestBody content) {
    /** Checks that both are given. */
    public FileUpload {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("FileUpload: name is required.");
        }
        Objects.requireNonNull(content, "FileUpload: content is required.");
    }

    /**
     * A file held in memory.
     *
     * @param name the file name
     * @param content the bytes; do not change the array afterwards
     * @return the file
     */
    public static FileUpload of(String name, byte[] content) {
        return new FileUpload(name, RequestBody.of(content));
    }

    /**
     * A file on disk, sent under its own name and streamed: it is not loaded into memory.
     *
     * @param path the file
     * @return the file
     */
    public static FileUpload of(Path path) {
        return new FileUpload(path.getFileName().toString(), RequestBody.of(path));
    }

    /** Leaves out what can be personal. */
    @Override
    public String toString() {
        return "FileUpload[]";
    }
}
