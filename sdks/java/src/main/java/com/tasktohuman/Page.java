package com.tasktohuman;

import java.util.List;

/**
 * One page of a list.
 *
 * @param <T> what the list holds
 * @param data the entries of this page
 * @param nextCursor send it as the cursor, with the same filters, for the next page; null on the last page
 */
public record Page<T>(List<T> data, String nextCursor) {
    /** Copies the list. */
    public Page {
        data = Json.listOf(data);
    }
}
