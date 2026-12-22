package com.tasktohuman;

/**
 * Which humans to list. Whatever is null is left out of the query.
 *
 * @param group only the members of this human group (a group id from a task type's step)
 * @param limit 1 to 100, default 50
 * @param cursor the {@code nextCursor} of the page before; null for the first page
 */
public record ListHumansRequest(String group, Integer limit, String cursor) {}
