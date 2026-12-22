package com.projectplanner.auth;

import java.security.Principal;

/** Who a request with a personal API token acts as, and whether the token may change anything. */
record ApiTokenPrincipal(long tokenId, long userId, boolean readOnly) implements Principal {

    @Override
    public String getName() {
        return String.valueOf(userId);
    }
}
