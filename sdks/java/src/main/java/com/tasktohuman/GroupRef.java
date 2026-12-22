package com.tasktohuman;

/**
 * A human group of the workspace.
 *
 * @param id the group's id
 * @param name the group's name; may be null
 */
public record GroupRef(String id, String name) {}
