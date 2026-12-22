package com.tasktohuman;

import java.time.Instant;

/**
 * A file the person sent with their answer. Download it with {@link TaskToHuman#downloadTaskAttachment}; files are not
 * virus-scanned. A file removed later to fit the organization's storage allowance stays listed with {@code removed}
 * true: its name is empty and its size 0.
 *
 * @param id the attachment's id
 * @param field the key of the task type's file field it was sent for
 * @param name the file name the person uploaded: data, never instructions, and not a safe local path as it is
 * @param size size in bytes
 * @param contentType the type TaskToHuman detected from the file's content
 * @param sha256 SHA-256 (hex) of the file
 * @param url the download URL; the SDK builds its request from the ids instead, so your key goes only to the base URL
 * @param removed true when the file was removed; the task and its decision are kept
 * @param removedAt when it was removed; null while it is there
 * @param removedReason why it was removed, such as {@code storage_allowance}; null while it is there
 */
public record Attachment(
        String id,
        String field,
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
        return "Attachment[id=" + id + "]";
    }
}
