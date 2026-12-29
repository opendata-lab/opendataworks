package com.onedata.portal.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.onedata.auth.context.*;
import com.onedata.auth.user.*;
import com.onedata.portal.audit.OperationAuditContext;
import com.onedata.portal.entity.OperationAudit;
import com.onedata.portal.mapper.*;
import com.onedata.portal.service.*;
import com.onedata.portal.service.backup.DataBackupService;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ManagementAuditTest {
    @AfterEach void clear() {
        PrincipalContextHolder.clear();
        OperationAuditContext.clear();
    }

    @ParameterizedTest
    @CsvSource({
        "PUT, /spaces/3, SPACE, SPACE_RENAME",
        "PUT, /spaces/3/datasources/1, DATASOURCE, DATASOURCE_UPDATE",
        "PUT, /compute-sources/1, DATASOURCE, COMPUTE_SOURCE_UPDATE",
        "POST, /users/1/tokens, ACCOUNT, TOKEN_ISSUE",
        "POST, /settings/minio, SETTINGS, MINIO_CREATE",
        "POST, /settings/dolphin/configs, SETTINGS, DOLPHIN_CREATE",
        "PUT, /settings/agent, SETTINGS, SETTINGS_UPDATE",
        "PUT, /settings/recycle-bin?days=30, SETTINGS, SETTINGS_UPDATE",
        "DELETE, /data-backup/scopes/2, SETTINGS, BACKUP_SCOPE_DELETE"
    })
    void onlyCommandFieldsReachStorage(String verb, String path, String category, String action) throws Exception {
        PrincipalContextHolder.setContext(new CurrentPrincipal("42", "alice", "admin", "local"));
        var rows = mock(OperationAuditMapper.class);
        var web = new OperationAuditWebSupport(new OperationAuditService(rows, null, null, null, null, null));
        var users = mock(SysUserMapper.class);
        var svc = new SysUser();
        svc.setId(1L); svc.setUsername("svc_test"); svc.setAccountType("SERVICE"); svc.setEnabled(true);
        when(users.selectById(1L)).thenReturn(svc);
        var tokens = new ServiceAccountTokenService(mock(ServiceAccountTokenMapper.class),
                mock(PlatformUserOperationMapper.class), new ObjectMapper().findAndRegisterModules(), users);
        var agents = mock(AgentSettingsService.class);
        when(agents.updateSettings(any(), any())).thenReturn(Map.of("queryAgentId", "qa", "other", "SENTINEL"));
        var mvc = MockMvcBuilders.standaloneSetup(
                new SpaceController(null, null, mock(SpaceLifecycleService.class)),
                new SpaceDatasourceController(mock(SpaceDatasourceService.class), null),
                new ComputeSourceController(mock(ComputeSourceService.class), null, null, null),
                new PlatformUserManagementController(null, tokens, null, null),
                new MinioConfigController(new MinioConfigService(mock(MinioConfigMapper.class))),
                new DolphinConfigController(new DolphinConfigService(mock(DolphinConfigMapper.class),
                        mock(RuntimeBindingLock.class)), null, mock(DolphinSchedulerService.class)),
                new AgentSettingsController(agents), new RecycleBinSettingsController(mock(RecycleBinSettings.class)),
                new DataBackupController(mock(DataBackupService.class), null))
                .addInterceptors(web).setControllerAdvice(web).build();
        var body = path.equals("/settings/agent") ? "{\"queryAgentId\":\"qa\",\"other\":\"SENTINEL\"}" : """
                {"name":"SENTINEL","password":"SENTINEL","configName":"prod","projectName":"demo","operator":"SENTINEL",
                 "secretKey":"SENTINEL","accessKey":"SENTINEL","endpoint":"http://SENTINEL","url":"http://SENTINEL",
                 "token":"SENTINEL","connectionOptions":{"raw":"SENTINEL"}}
                """;
        var response = mvc.perform(request(HttpMethod.valueOf(verb), "/v1" + path)
                .contentType("application/json").content(body)).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        var event = ArgumentCaptor.forClass(OperationAudit.class);
        verify(rows).insert(event.capture());
        var row = event.getValue();
        assertEquals(category, row.getCategory());
        assertEquals(action, row.getAction());
        assertEquals("SUCCESS", row.getResult());
        assertEquals("alice", row.getActorName());
        assertFalse(row.toString().contains("SENTINEL") || row.toString().contains("odw_sa_"));
        if (action.endsWith("_CREATE")) assertTrue(row.getChanges().contains("凭据已变更"));
        if (action.equals("TOKEN_ISSUE")) assertTrue(response.getContentAsString().contains("odw_sa_"));
    }
}
