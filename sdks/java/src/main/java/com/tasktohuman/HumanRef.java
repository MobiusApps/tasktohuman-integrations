package com.tasktohuman;

/**
 * A human of the workspace.
 *
 * @param id the human's id
 * @param name the human's name; may be null
 */
public record HumanRef(String id, String name) {
    /** Leaves out what can be personal. */
    @Override
    public String toString() {
        return "HumanRef[id=" + id + "]";
    }
}
