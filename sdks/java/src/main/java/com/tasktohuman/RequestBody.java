package com.tasktohuman;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** The bytes of a request body or an uploaded file. It can be read more than once, so a request can be retried. */
public interface RequestBody {
    /**
     * How many bytes {@link #openStream()} gives.
     *
     * @return the exact length
     * @throws IOException when it cannot be read
     */
    long contentLength() throws IOException;

    /**
     * Opens the bytes from the start. Each call gives a new stream; whoever opens it closes it.
     *
     * @return the bytes
     * @throws IOException when they cannot be read
     */
    InputStream openStream() throws IOException;

    /**
     * Reads everything into memory, for an HTTP client that takes an array.
     *
     * @return the bytes
     * @throws IOException when they cannot be read
     */
    default byte[] toBytes() throws IOException {
        try (InputStream in = openStream()) {
            return in.readAllBytes();
        }
    }

    /**
     * Bytes in memory.
     *
     * @param bytes the bytes; do not change the array afterwards
     * @return the body
     */
    static RequestBody of(byte[] bytes) {
        java.util.Objects.requireNonNull(bytes, "bytes");
        return new RequestBody() {
            @Override
            public long contentLength() {
                return bytes.length;
            }

            @Override
            public InputStream openStream() {
                return new ByteArrayInputStream(bytes);
            }
        };
    }

    /**
     * A file on disk, read while it is sent.
     *
     * @param path the file
     * @return the body
     */
    static RequestBody of(Path path) {
        java.util.Objects.requireNonNull(path, "path");
        return new RequestBody() {
            @Override
            public long contentLength() throws IOException {
                return Files.size(path);
            }

            @Override
            public InputStream openStream() throws IOException {
                return Files.newInputStream(path);
            }
        };
    }
}
