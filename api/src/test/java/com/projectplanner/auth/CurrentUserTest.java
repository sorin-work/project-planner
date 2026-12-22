package com.projectplanner.auth;

import com.projectplanner.common.ApiException;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CurrentUserTest {

    /** The rules for API tokens are in the filter, so a request that it did not see has nobody signed in. */
    @Test
    void anApiTokenIsNobodyUntilTheFilterHasLetItThrough() {
        ApiTokenPrincipal token = new ApiTokenPrincipal(1, 42, false);
        CurrentUser currentUser = new CurrentUser();
        currentUser.identity = QuarkusSecurityIdentity.builder().setPrincipal(token).build();

        assertThatThrownBy(currentUser::id).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(401));
        currentUser.signInWith(token);
        assertThat(currentUser.id()).isEqualTo(42);
    }
}
