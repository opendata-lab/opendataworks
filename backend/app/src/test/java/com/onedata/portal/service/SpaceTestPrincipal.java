package com.onedata.portal.service;

import com.onedata.auth.context.CurrentPrincipal;
import com.onedata.auth.context.PrincipalContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** Direct service integration tests bypass the HTTP authentication filter. */
interface SpaceTestPrincipal {
    // Use a test-only subject so non-transactional lifecycle tests never change a real member.
    long SUBJECT = java.util.concurrent.ThreadLocalRandom.current().nextLong(1L << 50, 1L << 51);

    static void login(JdbcTemplate jdbc) {
        jdbc.update("INSERT INTO space_member_rel(space_id,subject_type,subject_id,role) "
                + "SELECT id,'USER',?,'ADMIN' FROM space WHERE is_default=1", SUBJECT);
        PrincipalContextHolder.setContext(new CurrentPrincipal(Long.toString(SUBJECT), "admin", "admin", "local"));
    }

    @BeforeEach
    default void authenticate(@Autowired JdbcTemplate jdbc) {
        login(jdbc);
    }

    @AfterEach
    default void clearAuthentication(@Autowired JdbcTemplate jdbc) {
        PrincipalContextHolder.clear();
        jdbc.update("DELETE FROM space_member_rel WHERE subject_type='USER' AND subject_id=?", SUBJECT);
    }
}
