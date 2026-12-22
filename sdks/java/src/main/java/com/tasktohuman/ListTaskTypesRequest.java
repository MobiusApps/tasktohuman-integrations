package com.tasktohuman;

/**
 * Which page of task types to list. Whatever is null is left out of the query.
 *
 * @param limit 1 to 100, default 50
 * @param cursor the {@code nextCursor} of the page before; null for the first page
 */
public record ListTaskTypesRequest(Integer limit, String cursor) {}
