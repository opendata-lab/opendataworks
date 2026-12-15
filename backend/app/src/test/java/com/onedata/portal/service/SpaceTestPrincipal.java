package com.onedata.portal.service;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/** Direct service integration tests bypass the HTTP authentication filter. */
interface SpaceTestPrincipal {
    @BeforeEach
    default void authenticate() {
        PrincipalContextHolder.setContext(new CurrentPrincipal("1", "admin", "admin", "local"));
    }

    @AfterEach
    default void clearAuthentication() {
        PrincipalContextHolder.clear();
    }
}
