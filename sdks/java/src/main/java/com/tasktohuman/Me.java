package com.tasktohuman;

/**
 * Which organization, workspace and mode the credentials belong to.
 *
 * @param organization the organization
 * @param workspace the workspace
 * @param key the API key and its mode
 */
public record Me(NamedRef organization, NamedRef workspace, ApiKeyRef key) {}
