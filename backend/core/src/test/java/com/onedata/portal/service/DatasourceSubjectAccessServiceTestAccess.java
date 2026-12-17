package com.onedata.portal.service;

/** Test-only bridge to the package-private freshness scope. */
public final class DatasourceSubjectAccessServiceTestAccess {
    private DatasourceSubjectAccessServiceTestAccess() {}

    public static Long freshnessSpace() {
        return DatasourceSubjectAccessService.freshnessSpace();
    }
}
