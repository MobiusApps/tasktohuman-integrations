package com.tasktohuman;

/**
 * A downloaded file.
 *
 * @param content the file's bytes
 * @param filename the name from the answer's header, or null; written by a person, so never use it as a path as it is
 */
public record AttachmentFile(byte[] content, String filename) {
    /** Leaves out what can be personal. */
    @Override
    public String toString() {
        return "AttachmentFile[" + content.length + " bytes]";
    }
}
