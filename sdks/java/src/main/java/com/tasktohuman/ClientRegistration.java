package com.tasktohuman;

import java.util.List;

/**
 * A registered OAuth client. Store the id and use it for every person. A client nobody uses for 30 days is deleted,
 * unless a connection made with it can still be renewed.
 *
 * @param clientId the client's id
 * @param clientName the name people see when they sign in
 * @param redirectUris where the sign-in may come back to
 * @param clientIdIssuedAt when it was registered, in Unix seconds; may be null
 */
public record ClientRegistration(String clientId, String clientName, List<String> redirectUris, Long clientIdIssuedAt) {
    /** Copies the list. */
    public ClientRegistration {
        redirectUris = Json.listOf(redirectUris);
    }
}
