package com.projectplanner.auth;

import io.quarkus.security.identity.request.BaseAuthenticationRequest;

/** What {@link ApiTokenMechanism} found in the header, for {@link ApiTokenIdentityProvider}: only the hash travels on. */
class ApiTokenRequest extends BaseAuthenticationRequest {

    private final String tokenHash;

    ApiTokenRequest(String tokenHash) {
        this.tokenHash = tokenHash;
    }

    String tokenHash() {
        return tokenHash;
    }
}
