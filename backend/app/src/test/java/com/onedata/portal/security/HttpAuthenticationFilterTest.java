package com.onedata.portal.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.onedata.auth.autoconfigure.OdwAuthProperties;
import com.onedata.auth.context.*;
import com.onedata.auth.jwt.JwtService;
import com.onedata.auth.user.McpUserProvisioner;
import com.onedata.auth.user.SysUser;
import com.onedata.auth.user.SysUserMapper;
import com.onedata.auth.user.SysUserService;
import com.onedata.portal.service.ServiceAccountTokenService;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.mock.web.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

class HttpAuthenticationFilterTest {
    private final HttpSecurityProperties policy = new HttpSecurityProperties();
    private final JwtService jwt = mock(JwtService.class);
    private final SysUserService users = mock(SysUserService.class);
    private final ServiceAccountTokenService tokens = mock(ServiceAccountTokenService.class);
    private final SysUserMapper userMapper = mock(SysUserMapper.class);
    private final CurrentPrincipal human = new CurrentPrincipal("1", "admin", "admin", "local");
    private final HttpAuthenticationFilter filter =
            new HttpAuthenticationFilter(
                    new OdwAuthProperties(),
                    policy,
                    jwt,
                    users,
                    tokens,
                    new McpUserProvisioner(userMapper));

    private MockHttpServletRequest request(String path) {
        var req = new MockHttpServletRequest("POST", "/api" + path);
        req.setContextPath("/api");
        req.setServletPath(path);
        req.setRemoteAddr("127.0.0.1");
        return req;
    }

    private static SysUser user(
            Long id, String username, String accountType, String role, boolean enabled, int deleted) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername(username);
        u.setAccountType(accountType);
        u.setRole(role);
        u.setEnabled(enabled);
        u.setDeleted(deleted);
        u.setAuthSource("local");
        u.setNickname(username);
        u.setSessionVersion(0);
        return u;
    }

    @AfterEach
    void clear() {
        PrincipalContextHolder.clear();
    }

    @Test
    void mePasswordAndPortalRequireUserSessions() throws Exception {
        for (String path : List.of("/auth/me", "/auth/password", "/v1/tables")) {
            var res = new MockHttpServletResponse();
            filter.doFilter(request(path), res, new MockFilterChain());
            assertEquals(401, res.getStatus());
        }
    }

    @Test
    void explicitInvalidBearerDoesNotFallBackToValidCookie() throws Exception {
        var req = request("/v1/tables");
        req.setCookies(new Cookie("odw_session", "valid-cookie"));
        req.addHeader("Authorization", "Bearer bad");
        var res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        assertEquals(401, res.getStatus());
        verify(jwt).verify("bad");
        verify(jwt, never()).verify("valid-cookie");
    }

    @Test
    void serviceTokenCannotEnterPortalAndUserSessionCannotEnterMcp() throws Exception {
        var req = request("/v1/tables");
        req.addHeader("Authorization", "Bearer odw_sa_test");
        var res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        assertEquals(401, res.getStatus());
        verifyNoInteractions(tokens, userMapper);

        req = request("/mcp");
        req.addHeader("Authorization", "Bearer human-jwt");
        req.addHeader("X-Agent-User-Id", "newuser");
        res = new MockHttpServletResponse();
        when(tokens.authenticate("human-jwt")).thenThrow(new IllegalArgumentException());
        filter.doFilter(req, res, new MockFilterChain());
        assertEquals(401, res.getStatus());
        verifyNoInteractions(userMapper);
    }

    @Test
    void nonPrivateClientReturns403AndNeverCreatesUser() throws Exception {
        var req = request("/mcp");
        req.setRemoteAddr("203.0.113.10");
        req.addHeader("Authorization", "Bearer machine");
        req.addHeader("X-Agent-User-Id", "newuser");
        var res = new MockHttpServletResponse();
        filter.doFilter(req, res, (r, s) -> fail("public client reached MCP"));
        assertEquals(403, res.getStatus());
        verifyNoInteractions(tokens, userMapper);
    }

    @Test
    void mcpWithoutUserHeaderExposesServicePrincipalAndCleansThread() throws Exception {
        when(tokens.authenticate("machine")).thenReturn("7");
        var req = request("/mcp/");
        req.addHeader("Authorization", "Bearer machine");
        req.addHeader("X-Agent-Id", "agent_sales");
        var res = new MockHttpServletResponse();
        filter.doFilter(
                req,
                res,
                (r, s) -> {
                    CurrentPrincipal p = PrincipalContextHolder.require();
                    assertEquals(CurrentPrincipal.AccountType.SERVICE, p.getAccountType());
                    assertEquals(
                            CurrentPrincipal.AuthenticationMethod.SERVICE_TOKEN,
                            p.getAuthenticationMethod());
                    assertFalse(p.isAdmin());
                    assertEquals("7", p.getUserId());
                    assertEquals(7L, p.getCallerServiceAccountId());
                    assertNull(p.getReportedUserId());
                    assertEquals("agent_sales", p.getReportedAgentId());
                    assertSame(p, req.getAttribute(HttpAuthenticationFilter.PRINCIPAL_ATTRIBUTE));
                });
        assertNull(PrincipalContextHolder.getContext());
        verifyNoInteractions(userMapper);
    }

    @Test
    void mcpWithExistingUserResolvesUserPrincipalAndPreservesCallerServiceAccountId()
            throws Exception {
        when(tokens.authenticate("machine")).thenReturn("7");
        SysUser alice = user(42L, "alice", "USER", "admin", true, 0);
        alice.setAuthSource("sso");
        alice.setNickname("Alice Existing");
        when(userMapper.findAllByUsername("alice")).thenReturn(alice);

        var req = request("/mcp/");
        req.addHeader("Authorization", "Bearer machine");
        req.addHeader("X-Agent-User-Id", "  alice  ");
        req.addHeader("X-Agent-User-Name", "Ignored Display");
        req.addHeader("X-Agent-Id", "agent_sales");
        var res = new MockHttpServletResponse();
        filter.doFilter(
                req,
                res,
                (r, s) -> {
                    CurrentPrincipal p = PrincipalContextHolder.require();
                    assertEquals(CurrentPrincipal.AccountType.USER, p.getAccountType());
                    assertEquals(
                            CurrentPrincipal.AuthenticationMethod.SERVICE_TOKEN,
                            p.getAuthenticationMethod());
                    assertEquals(42L, p.getSubjectId());
                    assertEquals("42", p.getUserId());
                    assertEquals("alice", p.getUsername());
                    // A platform admin reported over MCP is still only a normal user.
                    assertEquals("user", p.getRole());
                    assertFalse(p.isAdmin());
                    assertEquals("sso", p.getAuthSource());
                    assertEquals(7L, p.getCallerServiceAccountId());
                    assertEquals("agent_sales", p.getReportedAgentId());
                    assertEquals("alice", p.getReportedUserId());
                    assertSame(p, req.getAttribute(HttpAuthenticationFilter.PRINCIPAL_ATTRIBUTE));
                });
        assertNull(PrincipalContextHolder.getContext());
        assertEquals("Alice Existing", alice.getNickname());
        verify(userMapper, never()).insert(any());
        verify(userMapper, never()).insertIdentity(any(), any(), any());
    }

    @Test
    void unknownUsernameAutoProvisionsEnabledMcpUserWithDisplayNameOrFallback() throws Exception {
        when(tokens.authenticate("machine")).thenReturn("7");
        when(userMapper.findAllByUsername("new.user")).thenReturn(null);
        when(userMapper.findAllByUsername("plain_user")).thenReturn(null);
        AtomicLong seq = new AtomicLong(100);
        when(userMapper.insert(any(SysUser.class)))
                .thenAnswer(
                        call -> {
                            SysUser u = call.getArgument(0);
                            u.setId(seq.incrementAndGet());
                            return 1;
                        });

        var req1 = request("/mcp");
        req1.addHeader("Authorization", "Bearer machine");
        req1.addHeader("X-Agent-User-Id", "new.user");
        req1.addHeader("X-Agent-User-Name", "  新用户  ");
        req1.addHeader("X-Agent-Id", "agent_sales");
        var res1 = new MockHttpServletResponse();
        filter.doFilter(
                req1,
                res1,
                (r, s) -> {
                    CurrentPrincipal p = PrincipalContextHolder.require();
                    assertEquals(101L, p.getSubjectId());
                    assertEquals("new.user", p.getUsername());
                    assertEquals(CurrentPrincipal.ROLE_USER, p.getRole());
                    assertEquals(CurrentPrincipal.AUTH_SOURCE_MCP, p.getAuthSource());
                    assertEquals(CurrentPrincipal.AccountType.USER, p.getAccountType());
                    assertEquals(
                            CurrentPrincipal.AuthenticationMethod.SERVICE_TOKEN,
                            p.getAuthenticationMethod());
                    assertEquals(7L, p.getCallerServiceAccountId());
                    assertEquals("new.user", p.getReportedUserId());
                });
        assertEquals(200, res1.getStatus());

        var req2 = request("/mcp");
        req2.addHeader("Authorization", "Bearer machine");
        req2.addHeader("X-Agent-User-Id", "plain_user");
        var res2 = new MockHttpServletResponse();
        filter.doFilter(req2, res2, (r, s) -> assertEquals(102L, PrincipalContextHolder.require().getSubjectId()));
        assertEquals(200, res2.getStatus());

        ArgumentCaptor<SysUser> inserted = ArgumentCaptor.forClass(SysUser.class);
        verify(userMapper, times(2)).insert(inserted.capture());
        verify(userMapper, never()).insertIdentity(any(), any(), any());

        SysUser first = inserted.getAllValues().get(0);
        assertEquals("new.user", first.getUsername());
        assertEquals("新用户", first.getNickname());
        assertEquals("USER", first.getAccountType());
        assertEquals("user", first.getRole());
        assertNull(first.getPasswordHash());
        assertNull(first.getEmail());
        assertNull(first.getLastLoginAt());
        assertEquals("mcp", first.getAuthSource());
        assertTrue(Boolean.TRUE.equals(first.getEnabled()));
        assertEquals(0, first.getDeleted());

        SysUser second = inserted.getAllValues().get(1);
        assertEquals("plain_user", second.getUsername());
        assertEquals("plain_user", second.getNickname());
    }

    @Test
    void concurrentFirstCallsForSameUsernameCreateExactlyOneUser() throws Exception {
        when(tokens.authenticate("machine")).thenReturn("7");
        ConcurrentHashMap<String, SysUser> store = new ConcurrentHashMap<>();
        AtomicLong ids = new AtomicLong(200);
        AtomicInteger insertAttempts = new AtomicInteger();
        CountDownLatch bothSawMissing = new CountDownLatch(2);

        when(userMapper.findAllByUsername("race_user"))
                .thenAnswer(
                        call -> {
                            SysUser existing = store.get("race_user");
                            if (existing == null) {
                                bothSawMissing.countDown();
                                assertTrue(bothSawMissing.await(5, TimeUnit.SECONDS));
                            }
                            return existing;
                        });
        when(userMapper.insert(any(SysUser.class)))
                .thenAnswer(
                        call -> {
                            insertAttempts.incrementAndGet();
                            SysUser candidate = call.getArgument(0);
                            synchronized (store) {
                                if (store.containsKey(candidate.getUsername())) {
                                    throw new DuplicateKeyException("uk_username");
                                }
                                candidate.setId(ids.incrementAndGet());
                                store.put(candidate.getUsername(), candidate);
                                return 1;
                            }
                        });

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<CurrentPrincipal> task =
                    () -> {
                        var req = request("/mcp");
                        req.addHeader("Authorization", "Bearer machine");
                        req.addHeader("X-Agent-User-Id", "race_user");
                        req.addHeader("X-Agent-User-Name", "Race User");
                        var res = new MockHttpServletResponse();
                        CurrentPrincipal[] seen = new CurrentPrincipal[1];
                        filter.doFilter(req, res, (r, s) -> seen[0] = PrincipalContextHolder.require());
                        assertEquals(200, res.getStatus());
                        return seen[0];
                    };
            Future<CurrentPrincipal> f1 = pool.submit(task);
            Future<CurrentPrincipal> f2 = pool.submit(task);
            CurrentPrincipal p1 = f1.get(5, TimeUnit.SECONDS);
            CurrentPrincipal p2 = f2.get(5, TimeUnit.SECONDS);

            assertEquals(1, store.size());
            assertEquals(2, insertAttempts.get());
            assertEquals(201L, p1.getSubjectId());
            assertEquals(201L, p2.getSubjectId());
            assertEquals(7L, p1.getCallerServiceAccountId());
            assertEquals(7L, p2.getCallerServiceAccountId());
            assertEquals("mcp", p1.getAuthSource());
            assertEquals("mcp", p2.getAuthSource());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void disabledSoftDeletedAndServiceNamedAccountsReturn403WithoutCreatingOrFallingBack()
            throws Exception {
        when(tokens.authenticate("machine")).thenReturn("7");
        when(userMapper.findAllByUsername("disabled_user"))
                .thenReturn(user(10L, "disabled_user", "USER", "user", false, 0));
        when(userMapper.findAllByUsername("deleted_user"))
                .thenReturn(user(11L, "deleted_user", "USER", "user", true, 1));
        when(userMapper.findAllByUsername("svc_bot"))
                .thenReturn(user(12L, "svc_bot", "SERVICE", "user", true, 0));

        for (String name : List.of("disabled_user", "deleted_user", "svc_bot")) {
            var req = request("/mcp");
            req.addHeader("Authorization", "Bearer machine");
            req.addHeader("X-Agent-User-Id", name);
            var res = new MockHttpServletResponse();
            filter.doFilter(req, res, (r, s) -> fail("Rejected account reached chain: " + name));
            assertEquals(403, res.getStatus(), name);
        }
        verify(userMapper, never()).insert(any());
    }

    @Test
    void invalidDuplicateOrCaseMismatchedAgentUserIdReturns400WithoutCreatingUser()
            throws Exception {
        when(tokens.authenticate("machine")).thenReturn("7");
        for (String invalid :
                List.of("", "   ", "local:admin", "-bad", "张三", "alice, bob", "a".repeat(129))) {
            var req = request("/mcp");
            req.addHeader("Authorization", "Bearer machine");
            req.addHeader("X-Agent-User-Id", invalid);
            var res = new MockHttpServletResponse();
            filter.doFilter(req, res, (r, s) -> fail("Invalid username reached chain: " + invalid));
            assertEquals(400, res.getStatus(), invalid);
        }

        // Duplicate headers
        var dupReq = request("/mcp");
        dupReq.addHeader("Authorization", "Bearer machine");
        dupReq.addHeader("X-Agent-User-Id", "alice");
        dupReq.addHeader("X-Agent-User-Id", "bob");
        var dupRes = new MockHttpServletResponse();
        filter.doFilter(dupReq, dupRes, (r, s) -> fail("Duplicate header reached chain"));
        assertEquals(400, dupRes.getStatus());

        // Case-insensitive DB hit whose actual username differs in case
        when(userMapper.findAllByUsername("alice"))
                .thenReturn(user(15L, "Alice", "USER", "user", true, 0));
        var caseReq = request("/mcp");
        caseReq.addHeader("Authorization", "Bearer machine");
        caseReq.addHeader("X-Agent-User-Id", "alice");
        var caseRes = new MockHttpServletResponse();
        filter.doFilter(caseReq, caseRes, (r, s) -> fail("Case-mismatched user reached chain"));
        assertEquals(400, caseRes.getStatus());

        verify(userMapper, never()).insert(any());
    }

    @Test
    void displayNameHeaderIsDisplayOnlyAndNeverUsedForIdentity() throws Exception {
        when(tokens.authenticate("machine")).thenReturn("7");
        // Without X-Agent-User-Id, X-Agent-User-Name alone must not select or create a user.
        var noIdReq = request("/mcp");
        noIdReq.addHeader("Authorization", "Bearer machine");
        noIdReq.addHeader("X-Agent-User-Name", "alice");
        var noIdRes = new MockHttpServletResponse();
        filter.doFilter(
                noIdReq,
                noIdRes,
                (r, s) -> {
                    CurrentPrincipal p = PrincipalContextHolder.require();
                    assertEquals(CurrentPrincipal.AccountType.SERVICE, p.getAccountType());
                    assertEquals(7L, p.getSubjectId());
                });
        assertEquals(200, noIdRes.getStatus());
        verifyNoInteractions(userMapper);

        // With X-Agent-User-Id: alice and X-Agent-User-Name: bob, identity is alice, never bob.
        when(userMapper.findAllByUsername("alice"))
                .thenReturn(user(42L, "alice", "USER", "user", true, 0));
        var bothReq = request("/mcp");
        bothReq.addHeader("Authorization", "Bearer machine");
        bothReq.addHeader("X-Agent-User-Id", "alice");
        bothReq.addHeader("X-Agent-User-Name", "bob");
        var bothRes = new MockHttpServletResponse();
        filter.doFilter(
                bothReq,
                bothRes,
                (r, s) -> {
                    CurrentPrincipal p = PrincipalContextHolder.require();
                    assertEquals(42L, p.getSubjectId());
                    assertEquals("alice", p.getUsername());
                });
        assertEquals(200, bothRes.getStatus());
        verify(userMapper, never()).findAllByUsername("bob");
    }

    @Test
    void portalSessionRequestsIgnoreAgentHeaders() throws Exception {
        when(jwt.verify("valid-cookie")).thenReturn(human);
        when(users.verifySession(human)).thenReturn(human);

        var req = request("/v1/tables");
        req.setCookies(new Cookie("odw_session", "valid-cookie"));
        req.addHeader("X-Agent-User-Id", "someone_else");
        req.addHeader("X-Agent-User-Name", "Spoofed");
        req.addHeader("X-Agent-Id", "agent_spoof");
        var res = new MockHttpServletResponse();
        filter.doFilter(
                req,
                res,
                (r, s) -> {
                    CurrentPrincipal p = PrincipalContextHolder.require();
                    assertSame(human, p);
                    assertEquals("1", p.getUserId());
                    assertEquals("admin", p.getUsername());
                    assertEquals(CurrentPrincipal.AuthenticationMethod.SESSION, p.getAuthenticationMethod());
                    assertNull(p.getCallerServiceAccountId());
                    assertNull(p.getReportedAgentId());
                    assertNull(p.getReportedUserId());
                });
        assertEquals(200, res.getStatus());
        verifyNoInteractions(tokens, userMapper);
    }

    @Test
    void originAndCorsDoNotGrantBrowserCredentialsOnServiceRoute() throws Exception {
        var req = request("/mcp");
        req.addHeader("Origin", "https://bad.example");
        var res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        assertEquals(403, res.getStatus());
        policy.setAllowedOrigins(List.of("https://portal.example"));
        req = request("/mcp");
        req.addHeader("Origin", "https://portal.example");
        req.addHeader("Authorization", "Bearer machine");
        when(tokens.authenticate("machine")).thenReturn("7");
        res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        assertNull(res.getHeader("Access-Control-Allow-Credentials"));
    }

    @Test
    void forwardingTrustStripsFromRightAndRejectsMalformedChains() {
        var req = request("/mcp");
        req.setRemoteAddr("203.0.113.10");
        req.addHeader("X-Forwarded-For", "127.0.0.1");
        assertFalse(filter.privateClient(req));
        policy.setTrustedProxies(List.of("127.0.0.1"));
        req = request("/mcp");
        req.addHeader("X-Forwarded-For", "10.0.0.1, 203.0.113.10");
        assertFalse(filter.privateClient(req));
        req = request("/mcp");
        req.addHeader("X-Forwarded-For", "10.0.0.1, malformed");
        assertFalse(filter.privateClient(req));
        req = request("/mcp");
        req.addHeader("X-Forwarded-For", "10.0.0.2");
        assertTrue(filter.privateClient(req));
    }

    @Test
    void containerParsedMcpPathsAlwaysRequireServiceAuthentication() throws Exception {
        when(tokens.authenticate(null)).thenThrow(new IllegalArgumentException());
        for (String uri : List.of("/mcp;v=1", "/mcp%3bv=1", "/m%63p", "//mcp", "/mcp/../mcp")) {
            var req = request(uri);
            // Tomcat supplies a decoded servletPath with path parameters removed.
            req.setServletPath("/mcp");
            req.setCookies(new Cookie("odw_session", "valid-cookie"));
            var res = new MockHttpServletResponse();
            filter.doFilter(req, res, (r, s) -> fail("User session reached MCP"));
            assertEquals(401, res.getStatus(), uri);
        }
        verifyNoInteractions(jwt, users, userMapper);
        verify(tokens, times(5)).authenticate(null);
    }

    @Test
    void mcpRouteFamilyUsesOneServicePolicyWithoutMatchingUnrelatedPaths() {
        var routes = new AuthenticationRoutePolicy();
        for (String path : List.of("/mcp", "/mcp/", "/mcp;v=1", "/mcp/nested.js"))
            assertEquals(AuthenticationRoutePolicy.Route.SERVICE, routes.classify(path));
        assertEquals(AuthenticationRoutePolicy.Route.USER, routes.classify("/mcp-other"));
    }
}
