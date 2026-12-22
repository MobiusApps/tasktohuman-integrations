package com.tasktohuman;

import java.time.Instant;

/**
 * A file the task was created with, for the people answering to download. Download it with
 * {@link TaskToHuman#downloadTaskAttachment}, like a decision's attachment.
 *
 * @param id the file's id
 * @param name the file name as uploaded (sanitized); empty once removed
 * @param size size in bytes; 0 once removed
 * @param contentType the type TaskToHuman detected from the file's content
 * @param sha256 SHA-256 (hex) of the file
 * @param url the download URL; the SDK builds its request from the ids instead
 * @param removed true when the file was removed to fit the organization's storage allowance
 * @param removedAt when it was removed; null while it is there
 * @param removedReason why it was removed, such as {@code storage_allowance}; null while it is there
 */
public record TaskFile(
        String id,
        String name,
        long size,
        String contentType,
        String sha256,
        String url,
        boolean removed,
        Instant removedAt,
        String removedReason) {
    /** Leaves out what can be personal. */
    @Override
    public String toString() {
        return "TaskFile[id=" + id + "]";
    }
}
