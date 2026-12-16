package com.onedata.portal.controller;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.onedata.portal.dto.DolphinEnvironmentOption;
import com.onedata.portal.entity.DolphinConfig;
import com.onedata.portal.exception.GlobalExceptionHandler;
import com.onedata.portal.mapper.DolphinConfigMapper;
import com.onedata.portal.service.DolphinConfigService;
import com.onedata.portal.service.DolphinSchedulerService;
import com.onedata.portal.service.RuntimeBindingLock;
import com.onedata.portal.service.dolphin.DolphinOpenApiClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.BeanUtils;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class DolphinConfigControllerTest {

    // Exceeds JavaScript Number.MAX_SAFE_INTEGER (9007199254740991)
    private static final String LARGE_ENV_CODE_A = "9223372036854775807";
    private static final String LARGE_ENV_CODE_B = "9007199254740999";

    @Mock
    private DolphinConfigMapper dolphinConfigMapper;

    @Mock
    private RuntimeBindingLock runtimeBindingLock;

    @Mock
    private DolphinOpenApiClient dolphinOpenApiClient;

    @Mock
    private DolphinSchedulerService dolphinSchedulerService;

    private final Map<Long, DolphinConfig> store = new LinkedHashMap<>();
    private final AtomicLong idGenerator = new AtomicLong(0L);

    private MockMvc mockMvc;
    private final com.onedata.portal.service.SpaceAccessService spaces =
            org.mockito.Mockito.mock(com.onedata.portal.service.SpaceAccessService.class);

    @BeforeEach
    void setUp() {
        store.clear();
        idGenerator.set(0L);
        stubInMemoryMapper();

        DolphinConfigService configService = new DolphinConfigService(dolphinConfigMapper, runtimeBindingLock);
        DolphinConfigController configController =
                new DolphinConfigController(configService, dolphinOpenApiClient, dolphinSchedulerService);
        DolphinMetaController metaController = new DolphinMetaController(spaces, dolphinSchedulerService);

        mockMvc = MockMvcBuilders.standaloneSetup(configController, metaController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void roundTripsTwoConfigsWithLargeCodesOmittedFieldExplicitClearAndPreservedToken() throws Exception {
        // 1. Create two Dolphin configs with distinct large (> JS MAX_SAFE_INTEGER) environment codes
        mockMvc.perform(post("/v1/settings/dolphin/configs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "configName": "Prod Dolphin",
                                  "url": "http://prod-ds:12345/dolphinscheduler",
                                  "token": "prod-secret-token",
                                  "projectName": "prod_proj",
                                  "seatunnelEnvironmentCode": "%s",
                                  "isDefault": 1
                                }
                                """.formatted(LARGE_ENV_CODE_A)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(1))
                .andExpect(jsonPath("$.data.seatunnelEnvironmentCode").value(LARGE_ENV_CODE_A))
                .andExpect(jsonPath("$.data.seatunnelEnvironmentCode").isString())
                .andExpect(jsonPath("$.data.token").doesNotExist())
                .andExpect(jsonPath("$.data.seatunnelEnvironmentCodeSpecified").doesNotExist());

        mockMvc.perform(post("/v1/settings/dolphin/configs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "configName": "Staging Dolphin",
                                  "url": "http://stage-ds:12345/dolphinscheduler",
                                  "token": "stage-secret-token",
                                  "projectName": "stage_proj",
                                  "seatunnelEnvironmentCode": "%s",
                                  "isDefault": 0
                                }
                                """.formatted(LARGE_ENV_CODE_B)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(2))
                .andExpect(jsonPath("$.data.seatunnelEnvironmentCode").value(LARGE_ENV_CODE_B))
                .andExpect(jsonPath("$.data.seatunnelEnvironmentCode").isString());

        // 2. Listing both configs returns each config's exact decimal-string environment code
        mockMvc.perform(get("/v1/settings/dolphin/configs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].id").value(1))
                .andExpect(jsonPath("$.data[0].seatunnelEnvironmentCode").value(LARGE_ENV_CODE_A))
                .andExpect(jsonPath("$.data[1].id").value(2))
                .andExpect(jsonPath("$.data[1].seatunnelEnvironmentCode").value(LARGE_ENV_CODE_B));

        // 3. Legacy update omitting seatunnelEnvironmentCode and token preserves both
        mockMvc.perform(put("/v1/settings/dolphin/configs/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "configName": "Prod Dolphin Updated",
                                  "url": "http://prod-ds:12345/dolphinscheduler",
                                  "projectName": "prod_proj",
                                  "description": "legacy client payload"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.configName").value("Prod Dolphin Updated"))
                .andExpect(jsonPath("$.data.seatunnelEnvironmentCode").value(LARGE_ENV_CODE_A))
                .andExpect(jsonPath("$.data.token").doesNotExist());

        assertEquals("prod-secret-token", store.get(1L).getToken());
        assertEquals(Long.parseLong(LARGE_ENV_CODE_A), store.get(1L).getSeatunnelEnvironmentCode());

        // 4. Explicit null clears seatunnelEnvironmentCode (even when updateById skips nulls)
        //    and still keeps the existing token when token is omitted
        mockMvc.perform(put("/v1/settings/dolphin/configs/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "configName": "Prod Dolphin Cleared",
                                  "url": "http://prod-ds:12345/dolphinscheduler",
                                  "projectName": "prod_proj",
                                  "seatunnelEnvironmentCode": null
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.configName").value("Prod Dolphin Cleared"))
                .andExpect(jsonPath("$.data.seatunnelEnvironmentCode").value(nullValue()));

        assertNull(store.get(1L).getSeatunnelEnvironmentCode());
        assertEquals("prod-secret-token", store.get(1L).getToken());
        // Config 2 remains untouched
        assertEquals(Long.parseLong(LARGE_ENV_CODE_B), store.get(2L).getSeatunnelEnvironmentCode());
        assertEquals("stage-secret-token", store.get(2L).getToken());

        // 5. Re-setting config 1 with a numeric JSON positive code also round-trips losslessly
        mockMvc.perform(put("/v1/settings/dolphin/configs/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "configName": "Prod Dolphin Restored",
                                  "url": "http://prod-ds:12345/dolphinscheduler",
                                  "projectName": "prod_proj",
                                  "seatunnelEnvironmentCode": 9223372036854775807
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.seatunnelEnvironmentCode").value(LARGE_ENV_CODE_A))
                .andExpect(jsonPath("$.data.seatunnelEnvironmentCode").isString());

        mockMvc.perform(get("/v1/settings/dolphin/configs/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.seatunnelEnvironmentCode").value(LARGE_ENV_CODE_A))
                .andExpect(jsonPath("$.data.seatunnelEnvironmentCode").isString());
    }

    @Test
    void rejectsNonPositiveSeatunnelEnvironmentCode() throws Exception {
        mockMvc.perform(post("/v1/settings/dolphin/configs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "configName": "Bad Env",
                                  "url": "http://ds:12345/dolphinscheduler",
                                  "token": "secret",
                                  "projectName": "proj",
                                  "seatunnelEnvironmentCode": -1
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(500));
    }

    @Test
    void listEnvironmentsByConfigIdPreservesNumericCodeAndExposesLosslessCodeStr() throws Exception {
        DolphinEnvironmentOption envA = new DolphinEnvironmentOption();
        envA.setCode(Long.parseLong(LARGE_ENV_CODE_A));
        envA.setName("seatunnel-prod");
        envA.setWorkerGroups(Collections.singletonList("default"));

        DolphinEnvironmentOption envB = new DolphinEnvironmentOption();
        envB.setCode(15368923819200L);
        envB.setName("seatunnel-stage");
        envB.setWorkerGroups(Collections.singletonList("default"));

        var configA = new DolphinConfig();
        var configB = new DolphinConfig();
        configB.setId(2L);
        when(spaces.optionTarget(dolphinSchedulerService, null, null, 1L)).thenReturn(configA);
        when(spaces.optionTarget(dolphinSchedulerService, null, null, 2L)).thenReturn(configB);
        when(dolphinSchedulerService.listEnvironmentsAtTarget(configA)).thenReturn(Collections.singletonList(envA));
        when(dolphinSchedulerService.listEnvironmentsAtTarget(configB)).thenReturn(Collections.singletonList(envB));

        mockMvc.perform(get("/v1/dolphin/environments").param("dolphinConfigId", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].code").isNumber())
                .andExpect(jsonPath("$.data[0].codeStr").value(LARGE_ENV_CODE_A))
                .andExpect(jsonPath("$.data[0].name").value("seatunnel-prod"));

        mockMvc.perform(get("/v1/dolphin/environments").param("dolphinConfigId", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].code").value(15368923819200L))
                .andExpect(jsonPath("$.data[0].codeStr").value("15368923819200"))
                .andExpect(jsonPath("$.data[0].name").value("seatunnel-stage"));

        verify(dolphinSchedulerService).listEnvironmentsAtTarget(configA);
        verify(dolphinSchedulerService).listEnvironmentsAtTarget(configB);
    }

    @SuppressWarnings("unchecked")
    private void stubInMemoryMapper() {
        lenient().when(dolphinConfigMapper.insert(any(DolphinConfig.class))).thenAnswer(inv -> {
            DolphinConfig input = inv.getArgument(0);
            if (input.getId() == null) {
                input.setId(idGenerator.incrementAndGet());
            }
            store.put(input.getId(), copyOf(input));
            return 1;
        });

        lenient().when(dolphinConfigMapper.selectById(any(Serializable.class))).thenAnswer(inv -> {
            Long id = (Long) inv.getArgument(0);
            DolphinConfig found = store.get(id);
            return found == null ? null : copyOf(found);
        });

        lenient().when(dolphinConfigMapper.selectList(any())).thenAnswer(inv -> {
            List<DolphinConfig> list = new ArrayList<>();
            for (DolphinConfig cfg : store.values()) {
                list.add(copyOf(cfg));
            }
            list.sort(Comparator.comparingInt((DolphinConfig c) -> Integer.valueOf(1).equals(c.getIsDefault()) ? 0 : 1)
                    .thenComparing(DolphinConfig::getId));
            return list;
        });

        lenient().when(dolphinConfigMapper.selectOne(any())).thenAnswer(inv -> store.values().stream()
                .filter(c -> Boolean.TRUE.equals(c.getIsActive()))
                .findFirst()
                .map(this::copyOf)
                .orElse(null));

        lenient().when(dolphinConfigMapper.countRuntimeBoundWorkflows(any())).thenReturn(0L);
        lenient().when(dolphinConfigMapper.countRuntimeBoundWorkflowsWithoutConfig()).thenReturn(0L);
        lenient().when(dolphinConfigMapper.pinRuntimeBoundWorkflowsWithoutConfig(any())).thenReturn(0);

        // Simulate MyBatis-Plus default FieldStrategy.NOT_NULL: updateById ignores null fields!
        lenient().when(dolphinConfigMapper.updateById(any(DolphinConfig.class))).thenAnswer(inv -> {
            DolphinConfig incoming = inv.getArgument(0);
            DolphinConfig current = store.get(incoming.getId());
            if (current == null) {
                return 0;
            }
            if (incoming.getConfigName() != null) current.setConfigName(incoming.getConfigName());
            if (incoming.getUrl() != null) current.setUrl(incoming.getUrl());
            if (incoming.getToken() != null) current.setToken(incoming.getToken());
            if (incoming.getProjectName() != null) current.setProjectName(incoming.getProjectName());
            if (incoming.getProjectCode() != null) current.setProjectCode(incoming.getProjectCode());
            if (incoming.getTenantCode() != null) current.setTenantCode(incoming.getTenantCode());
            if (incoming.getWorkerGroup() != null) current.setWorkerGroup(incoming.getWorkerGroup());
            if (incoming.getSeatunnelEnvironmentCode() != null) {
                current.setSeatunnelEnvironmentCode(incoming.getSeatunnelEnvironmentCode());
            }
            if (incoming.getExecutionType() != null) current.setExecutionType(incoming.getExecutionType());
            if (incoming.getDescription() != null) current.setDescription(incoming.getDescription());
            if (incoming.getIsActive() != null) current.setIsActive(incoming.getIsActive());
            if (incoming.getIsDefault() != null) current.setIsDefault(incoming.getIsDefault());
            if (incoming.getDeleted() != null) current.setDeleted(incoming.getDeleted());
            return 1;
        });

        lenient().when(dolphinConfigMapper.update(any(), any(UpdateWrapper.class))).thenAnswer(inv -> {
            UpdateWrapper<DolphinConfig> wrapper = inv.getArgument(1);
            String sqlSet = wrapper.getSqlSet();
            wrapper.getSqlSegment(); // Materialize WHERE clause params into paramNameValuePairs
            if (sqlSet != null && sqlSet.contains("is_default")) {
                Long excludeId = wrapper.getParamNameValuePairs().values().stream()
                        .filter(Long.class::isInstance)
                        .map(Long.class::cast)
                        .findFirst()
                        .orElse(null);
                for (DolphinConfig cfg : store.values()) {
                    if (excludeId == null || !excludeId.equals(cfg.getId())) {
                        cfg.setIsDefault(0);
                    }
                }
            }
            if (sqlSet != null && sqlSet.contains("seatunnel_environment_code")) {
                Long targetId = wrapper.getParamNameValuePairs().values().stream()
                        .filter(Long.class::isInstance)
                        .map(Long.class::cast)
                        .findFirst()
                        .orElse(null);
                if (targetId != null && store.containsKey(targetId)) {
                    store.get(targetId).setSeatunnelEnvironmentCode(null);
                }
            }
            return 1;
        });
    }

    private DolphinConfig copyOf(DolphinConfig src) {
        DolphinConfig copy = new DolphinConfig();
        BeanUtils.copyProperties(src, copy);
        return copy;
    }
}
