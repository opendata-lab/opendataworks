package com.onedata.portal.dto.task;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import lombok.Data;

/**
 * 批同步任务对外定义模型（表单与 YAML / JSON 视图共享）。
 *
 * <p>仅携带数据源名称和两段表名，不暴露内部表 ID 或持久化 JSON。
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class BatchSyncConfig {

    private Source source;

    private Target target;

    private List<ColumnMapping> columns;

    private Settings settings;

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Source {
        private String datasource;
        private String table;
        private String where;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Target {
        private String datasource;
        private String table;
        private String writeMode;
        private String partitionColumn;
        private List<String> primaryKeys;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ColumnMapping {
        private String source;
        private String target;

        public ColumnMapping() {
        }

        public ColumnMapping(String source, String target) {
            this.source = source;
            this.target = target;
        }
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Settings {
        private Integer parallelism;
        private Integer batchSize;
    }
}
