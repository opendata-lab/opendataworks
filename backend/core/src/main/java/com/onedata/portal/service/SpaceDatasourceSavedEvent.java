package com.onedata.portal.service;

/** Published inside SpaceDatasourceService.save(); handled after commit to sync the scheduler account to Dolphin. */
public record SpaceDatasourceSavedEvent(Long spaceDatasourceId) {}
