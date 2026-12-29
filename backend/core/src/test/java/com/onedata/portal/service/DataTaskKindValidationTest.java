package com.onedata.portal.service;

import static org.junit.jupiter.api.Assertions.*;

import com.onedata.portal.entity.DataTask;
import org.junit.jupiter.api.Test;

class DataTaskKindValidationTest {

    private static DataTask task(String taskType, String engine, String nodeType) {
        DataTask t = new DataTask();
        t.setTaskType(taskType);
        t.setEngine(engine);
        t.setDolphinNodeType(nodeType);
        return t;
    }

    @Test
    void nodeTypeSentAsTaskTypeGetsAFieldLevelMessage() {
        var ex = assertThrows(IllegalArgumentException.class,
                () -> DataTaskService.validateTaskKind(task("SQL", null, null)));
        assertTrue(ex.getMessage().startsWith("taskType 只能是 batch 或 stream"), ex.getMessage());
        assertThrows(IllegalArgumentException.class, () -> DataTaskService.validateTaskKind(task(null, "spark", null)));
        assertThrows(IllegalArgumentException.class, () -> DataTaskService.validateTaskKind(task(null, null, "HIVE")));
    }

    @Test
    void validAndOmittedValuesPass() {
        assertDoesNotThrow(() -> DataTaskService.validateTaskKind(task("batch", "dolphin", "SQL")));
        assertDoesNotThrow(() -> DataTaskService.validateTaskKind(task(null, null, "seatunnel")));
        assertDoesNotThrow(() -> DataTaskService.validateTaskKind(task(null, null, null)));
    }
}
