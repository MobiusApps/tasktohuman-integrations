package com.tasktohuman;

import java.time.Instant;

/**
 * A file uploaded by {@link TaskToHuman#uploadAttachment}: send its id with {@link CreateTaskRequest.Builder#fileId}
 * before {@code expiresAt}.
 *
 * @param id the id to send
 * @param name the file name as stored (sanitized)
 * @param size size in bytes
 * @param contentType the type TaskToHuman detected from the file's content
 * @param sha256 SHA-256 (hex) of the file
 * @param expiresAt until when a task may take it (24 hours after the upload); unused, it is deleted then
 */
public record StagedFile(
        String id, String name, long size, String contentType, String sha256, Instant expiresAt) {
    /** Leaves out what can be personal. */
    @Override
    public String toString() {
        return "StagedFile[id=" + id + "]";
    }
}
