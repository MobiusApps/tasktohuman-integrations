package com.tasktohuman;

/**
 * The API key a request was made with.
 *
 * @param id its id
 * @param prefix the first characters of the key, as the app shows them
 * @param mode {@code live} or {@code test}
 */
public record ApiKeyRef(String id, String prefix, String mode) {}
