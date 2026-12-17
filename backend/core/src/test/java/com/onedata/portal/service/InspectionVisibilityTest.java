package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.onedata.portal.entity.InspectionIssue;
import java.util.List;
import org.junit.jupiter.api.Test;

class InspectionVisibilityTest {

    private InspectionIssue query(String resourceName) {
        var issue = new InspectionIssue();
        issue.setResourceType("query");
        issue.setClusterId(3L);
        issue.setResourceName(resourceName);
        return issue;
    }

    @Test
    void slowQueriesShowOnlyInTheSpaceWhoseAccountRanThem() {
        var access = mock(DatasourceSubjectAccessService.class);
        when(access.usesCluster(3L)).thenReturn(true);
        when(access.ownsLogin(3L, "odw_a17c_ro")).thenReturn(true);
        var service = new InspectionService(null, null, null, null, null, null, null, null, null, null, access);
        var own = query("odw_a17c_ro@sales");
        var other = query("odw_b29d_rw@finance");
        var platform = query("odw_platform@sales");
        assertEquals(List.of(own), service.visibleIssues(List.of(own, other, platform)));
    }
}
