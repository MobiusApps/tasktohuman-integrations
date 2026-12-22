package com.tasktohuman;

/**
 * An organization or a workspace.
 *
 * @param id its id
 * @param name its name
 */
public record NamedRef(String id, String name) {
    /** Leaves out what can be personal. */
    @Override
    public String toString() {
        return "NamedRef[id=" + id + "]";
    }
}
