package com.tasktohuman;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** A multipart/form-data body with one part, {@code file}. The file is streamed, not copied. */
final class MultipartBody implements RequestBody {
    private final RequestBody content;
    private final byte[] head;
    private final byte[] tail;
    final String contentType;

    MultipartBody(FileUpload file) {
        String boundary = "tth-" + UUID.randomUUID();
        // The escapes browsers use for a file name (WHATWG HTML, multipart/form-data).
        String name = file.name().replace("\r", "%0D").replace("\n", "%0A").replace("\"", "%22");
        content = file.content();
        contentType = "multipart/form-data; boundary=" + boundary;
        head = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + name
                        + "\"\r\nContent-Type: application/octet-stream\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8);
        tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public long contentLength() throws IOException {
        return head.length + content.contentLength() + tail.length;
    }

    @Override
    public InputStream openStream() throws IOException {
        return new SequenceInputStream(Collections.enumeration(
                List.of(new ByteArrayInputStream(head), content.openStream(), new ByteArrayInputStream(tail))));
    }
}
