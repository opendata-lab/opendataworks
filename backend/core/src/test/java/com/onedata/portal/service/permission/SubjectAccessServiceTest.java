package com.onedata.portal.service.permission;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.onedata.auth.user.SysUser;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.PlatformUserManagementService;
import java.util.List;
import org.junit.jupiter.api.Test;

class SubjectAccessServiceTest {
    @Test void explicitFilterAndPublicCountAreIndependent() {
        var users = mock(PlatformUserManagementService.class);
        var members = mock(SpaceMemberMapper.class);
        var service = new SubjectAccessService(users, members, mock(ServiceAccountTokenMapper.class), null);
        var human = new SysUser();
        human.setId(2L);
        human.setAuthSource("oidc");
        var token = new SysUser();
        token.setId(3L);
        token.setAccountType("SERVICE");
        when(users.list(null, null, null)).thenReturn(List.of(human, token));
        when(members.memberships(2L, "USER")).thenReturn(List.of(
                new SubjectAccessService.Access(7L, "A", "ADMIN", "MEMBER"),
                new SubjectAccessService.Access(8L, "B", "VIEWER", "ALL")));
        var row = service.listUsers(null, null, null, "7").get(0);
        assertEquals(1, row.getSpaces().size());
        assertEquals("SSO", row.getSource());
        assertEquals(1, row.getPublicSpaceCount());
        assertTrue(service.listUsers(null, null, null, "8").isEmpty());
        var other = service.listUsers(null, null, null, "none");
        assertEquals(1, other.size());
        assertEquals(token, other.get(0).getUser());
        assertEquals(0, other.get(0).getPublicSpaceCount());
    }
}
