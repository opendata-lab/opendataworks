const DEMO_CLUSTER_ID = 1
const DEMO_DATABASE = 'opendataworks'

const createCapability = (supported, reason = '') => ({ supported, reason })

const dorisTypeDefinition = {
  schemaVersion: 1,
  type: 'DORIS',
  label: 'Doris',
  defaultPort: 9030,
  namespaceLabel: '数据库',
  identifierQuote: '`',
  editorDialect: 'mysql',
  iconUrl: '/datasource-icons/doris.svg',
  connectionFields: [
    { key: 'feHost', label: '地址', control: 'text', required: true, defaultValue: '', help: '' },
    { key: 'fePort', label: '端口', control: 'number', required: true, defaultValue: 9030, help: '' },
    { key: 'databaseName', label: '连接数据库', control: 'text', required: false, defaultValue: '', help: '可选' },
    { key: 'username', label: '用户名', control: 'text', required: true, defaultValue: '', help: '' },
    { key: 'password', label: '密码', control: 'password', required: false, defaultValue: '', help: '编辑时留空表示不修改' }
  ],
  capabilities: {
    catalog: createCapability(true),
    query: createCapability(true),
    preview: createCapability(true),
    statistics: createCapability(true),
    freshnessColumn: createCapability(true),
    freshnessCustomSql: createCapability(true),
    ddlExport: createCapability(true),
    structureEdit: createCapability(true),
    partitions: createCapability(true),
    distribution: createCapability(true),
    replication: createCapability(true),
    backup: createCapability(true),
    engineProperties: createCapability(true),
    freshnessMetadata: createCapability(true),
    existingPrimaryKeyEdit: createCapability(false, '暂不支持在线修改已有字段的主键'),
    newPrimaryKeyEdit: createCapability(false, '此引擎不支持在线修改主键列'),
    tabletInspection: createCapability(true),
    auditAccess: createCapability(true)
  },
  driverClass: 'com.mysql.cj.jdbc.Driver',
  agentEngine: 'doris',
  driverStatus: 'AVAILABLE'
}

const buildDemoCluster = () => ({
  id: DEMO_CLUSTER_ID,
  clusterName: '演示 Doris 连接',
  sourceType: 'DORIS',
  feHost: 'demo-doris.local',
  fePort: 9030,
  isDefault: 1,
  status: 'active',
  typeDefinition: clone(dorisTypeDefinition)
})

const quoteIdentifier = (identifier) => `\`${String(identifier).replace(/`/g, '``')}\``

const baseTableFields = {
  1232: [
    { id: 21001, fieldName: 'member_id', fieldType: 'BIGINT', fieldComment: '会员 ID', isNullable: 0, isPrimary: 1, fieldOrder: 1, defaultValue: '' },
    { id: 21002, fieldName: 'member_name', fieldType: 'VARCHAR(50)', fieldComment: '会员姓名', isNullable: 1, isPrimary: 0, fieldOrder: 2, defaultValue: '' },
    { id: 21003, fieldName: 'member_level', fieldType: 'VARCHAR(20)', fieldComment: '会员等级', isNullable: 1, isPrimary: 0, fieldOrder: 3, defaultValue: '' },
    { id: 21004, fieldName: 'city_name', fieldType: 'VARCHAR(50)', fieldComment: '城市', isNullable: 1, isPrimary: 0, fieldOrder: 4, defaultValue: '' },
    { id: 21005, fieldName: 'last_active_at', fieldType: 'DATETIME', fieldComment: '最近活跃时间', isNullable: 1, isPrimary: 0, fieldOrder: 5, defaultValue: '' }
  ],
  1233: [
    { id: 22001, fieldName: 'order_id', fieldType: 'BIGINT', fieldComment: '订单 ID', isNullable: 0, isPrimary: 1, fieldOrder: 1, defaultValue: '' },
    { id: 22002, fieldName: 'member_id', fieldType: 'BIGINT', fieldComment: '会员 ID', isNullable: 0, isPrimary: 0, fieldOrder: 2, defaultValue: '' },
    { id: 22003, fieldName: 'store_id', fieldType: 'BIGINT', fieldComment: '门店 ID', isNullable: 0, isPrimary: 0, fieldOrder: 3, defaultValue: '' },
    { id: 22004, fieldName: 'order_amount', fieldType: 'DECIMAL(10,2)', fieldComment: '订单金额', isNullable: 1, isPrimary: 0, fieldOrder: 4, defaultValue: '' },
    { id: 22005, fieldName: 'created_at', fieldType: 'DATETIME', fieldComment: '事件时间', isNullable: 1, isPrimary: 0, fieldOrder: 5, defaultValue: '' },
    { id: 22006, fieldName: 'pay_status', fieldType: 'VARCHAR(20)', fieldComment: '支付状态', isNullable: 1, isPrimary: 0, fieldOrder: 6, defaultValue: '' }
  ],
  1234: [
    { id: 23001, fieldName: 'order_id', fieldType: 'BIGINT', fieldComment: '订单 ID', isNullable: 0, isPrimary: 1, fieldOrder: 1, defaultValue: '' },
    { id: 23002, fieldName: 'member_id', fieldType: 'BIGINT', fieldComment: '会员 ID', isNullable: 0, isPrimary: 0, fieldOrder: 2, defaultValue: '' },
    { id: 23003, fieldName: 'store_id', fieldType: 'BIGINT', fieldComment: '门店 ID', isNullable: 0, isPrimary: 0, fieldOrder: 3, defaultValue: '' },
    { id: 23004, fieldName: 'city_name', fieldType: 'VARCHAR(50)', fieldComment: '城市', isNullable: 1, isPrimary: 0, fieldOrder: 4, defaultValue: '' },
    { id: 23005, fieldName: 'member_level', fieldType: 'VARCHAR(20)', fieldComment: '会员等级', isNullable: 1, isPrimary: 0, fieldOrder: 5, defaultValue: '' },
    { id: 23006, fieldName: 'order_amount', fieldType: 'DECIMAL(10,2)', fieldComment: '订单金额', isNullable: 1, isPrimary: 0, fieldOrder: 6, defaultValue: '' },
    { id: 23007, fieldName: 'order_date', fieldType: 'DATE', fieldComment: '订单日期', isNullable: 1, isPrimary: 0, fieldOrder: 7, defaultValue: '' },
    { id: 23008, fieldName: 'pay_status', fieldType: 'VARCHAR(20)', fieldComment: '支付状态', isNullable: 1, isPrimary: 0, fieldOrder: 8, defaultValue: '' }
  ],
  1235: [
    { id: 24001, fieldName: 'stat_date', fieldType: 'DATE', fieldComment: '统计日期', isNullable: 0, isPrimary: 1, fieldOrder: 1, defaultValue: '' },
    { id: 24002, fieldName: 'store_id', fieldType: 'BIGINT', fieldComment: '门店 ID', isNullable: 0, isPrimary: 1, fieldOrder: 2, defaultValue: '' },
    { id: 24003, fieldName: 'paid_order_cnt', fieldType: 'BIGINT', fieldComment: '支付订单数', isNullable: 1, isPrimary: 0, fieldOrder: 3, defaultValue: '' },
    { id: 24004, fieldName: 'paid_order_amount', fieldType: 'DECIMAL(12,2)', fieldComment: '支付订单金额', isNullable: 1, isPrimary: 0, fieldOrder: 4, defaultValue: '' }
  ],
  1236: [
    { id: 25001, fieldName: 'order_id', fieldType: 'BIGINT', fieldComment: '订单 ID', isNullable: 0, isPrimary: 1, fieldOrder: 1, defaultValue: '' },
    { id: 25002, fieldName: 'risk_level', fieldType: 'VARCHAR(20)', fieldComment: '风险等级', isNullable: 1, isPrimary: 0, fieldOrder: 2, defaultValue: '' },
    { id: 25003, fieldName: 'risk_reason', fieldType: 'VARCHAR(100)', fieldComment: '风险原因', isNullable: 1, isPrimary: 0, fieldOrder: 3, defaultValue: '' },
    { id: 25004, fieldName: 'detected_at', fieldType: 'DATETIME', fieldComment: '识别时间', isNullable: 1, isPrimary: 0, fieldOrder: 4, defaultValue: '' }
  ]
}

const baseTables = [
  {
    id: 1232,
    clusterId: DEMO_CLUSTER_ID,
    tableName: 'demo_member_profile',
    tableType: 'BASE TABLE',
    originTableName: 'demo_member_profile',
    tableComment: '用户画像原始表',
    layer: 'ODS',
    businessDomain: 'tech',
    dataDomain: 'dev',
    customIdentifier: 'demo_member_profile_tbl',
    statisticsCycle: '5m',
    updateType: 'di',
    tableModel: 'DUPLICATE',
    bucketNum: 4,
    replicaNum: 1,
    dbName: DEMO_DATABASE,
    owner: 'readme',
    status: 'active',
    lifecycleDays: 365,
    partitionColumn: 'last_active_at',
    distributionColumn: 'member_id',
    keyColumns: 'member_id',
    dorisDdl: `CREATE TABLE \`demo_member_profile\` (
  \`member_id\` BIGINT NOT NULL,
  \`member_name\` VARCHAR(50),
  \`member_level\` VARCHAR(20),
  \`city_name\` VARCHAR(50),
  \`last_active_at\` DATETIME
) ENGINE=OLAP
DUPLICATE KEY(\`member_id\`)
COMMENT '用户画像原始表';`,
    isSynced: 1,
    syncTime: '2026-03-11T04:51:14',
    storageSize: 8192,
    dorisCreateTime: '2026-03-11T04:51:14',
    rowCount: 4,
    dorisUpdateTime: '2026-03-11T04:51:14',
    createdAt: '2026-03-11T04:51:14',
    updatedAt: '2026-03-11T04:51:14',
    deleted: 0
  },
  {
    id: 1233,
    clusterId: DEMO_CLUSTER_ID,
    tableName: 'demo_order_event_raw',
    tableType: 'BASE TABLE',
    originTableName: 'demo_order_event_raw',
    tableComment: '订单事件原始表',
    layer: 'ODS',
    businessDomain: 'tech',
    dataDomain: 'ops',
    customIdentifier: 'demo_order_event_raw_tbl',
    statisticsCycle: '5m',
    updateType: 'di',
    tableModel: 'DUPLICATE',
    bucketNum: 8,
    replicaNum: 1,
    dbName: DEMO_DATABASE,
    owner: 'readme',
    status: 'active',
    lifecycleDays: 365,
    partitionColumn: 'created_at',
    distributionColumn: 'order_id',
    keyColumns: 'order_id',
    dorisDdl: `CREATE TABLE \`demo_order_event_raw\` (
  \`order_id\` BIGINT NOT NULL,
  \`member_id\` BIGINT NOT NULL,
  \`store_id\` BIGINT NOT NULL,
  \`order_amount\` DECIMAL(10,2),
  \`created_at\` DATETIME,
  \`pay_status\` VARCHAR(20)
) ENGINE=OLAP
DUPLICATE KEY(\`order_id\`)
COMMENT '订单事件原始表';`,
    isSynced: 1,
    syncTime: '2026-03-11T04:51:14',
    storageSize: 12288,
    dorisCreateTime: '2026-03-11T04:51:14',
    rowCount: 5,
    dorisUpdateTime: '2026-03-11T04:51:14',
    createdAt: '2026-03-11T04:51:14',
    updatedAt: '2026-03-11T04:51:14',
    deleted: 0
  },
  {
    id: 1234,
    clusterId: DEMO_CLUSTER_ID,
    tableName: 'demo_order_detail',
    tableType: 'BASE TABLE',
    originTableName: 'demo_order_detail',
    tableComment: '订单明细宽表',
    layer: 'DWD',
    businessDomain: 'tech',
    dataDomain: 'ops',
    customIdentifier: 'demo_order_detail_tbl',
    statisticsCycle: '30m',
    updateType: 'df',
    tableModel: 'UNIQUE',
    bucketNum: 8,
    replicaNum: 1,
    dbName: DEMO_DATABASE,
    owner: 'readme',
    status: 'active',
    lifecycleDays: 365,
    partitionColumn: 'order_date',
    distributionColumn: 'store_id',
    keyColumns: 'order_id',
    dorisDdl: `CREATE TABLE \`demo_order_detail\` (
  \`order_id\` BIGINT NOT NULL,
  \`member_id\` BIGINT NOT NULL,
  \`store_id\` BIGINT NOT NULL,
  \`city_name\` VARCHAR(50),
  \`member_level\` VARCHAR(20),
  \`order_amount\` DECIMAL(10,2),
  \`order_date\` DATE,
  \`pay_status\` VARCHAR(20)
) ENGINE=OLAP
UNIQUE KEY(\`order_id\`)
COMMENT '订单明细宽表';`,
    isSynced: 1,
    syncTime: '2026-03-11T04:51:14',
    storageSize: 16384,
    dorisCreateTime: '2026-03-11T04:51:14',
    rowCount: 5,
    dorisUpdateTime: '2026-03-11T04:51:14',
    createdAt: '2026-03-11T04:51:14',
    updatedAt: '2026-03-11T04:51:14',
    deleted: 0
  },
  {
    id: 1235,
    clusterId: DEMO_CLUSTER_ID,
    tableName: 'demo_store_sales_daily',
    tableType: 'BASE TABLE',
    originTableName: 'demo_store_sales_daily',
    tableComment: '门店日销售汇总表',
    layer: 'DWS',
    businessDomain: 'tech',
    dataDomain: 'ops',
    customIdentifier: 'demo_store_sales_daily_tbl',
    statisticsCycle: '1d',
    updateType: 'di',
    tableModel: 'AGGREGATE',
    bucketNum: 4,
    replicaNum: 1,
    dbName: DEMO_DATABASE,
    owner: 'readme',
    status: 'active',
    lifecycleDays: 365,
    partitionColumn: 'stat_date',
    distributionColumn: 'store_id',
    keyColumns: 'stat_date,store_id',
    dorisDdl: `CREATE TABLE \`demo_store_sales_daily\` (
  \`stat_date\` DATE NOT NULL,
  \`store_id\` BIGINT NOT NULL,
  \`paid_order_cnt\` BIGINT SUM,
  \`paid_order_amount\` DECIMAL(12,2) SUM
) ENGINE=OLAP
AGGREGATE KEY(\`stat_date\`, \`store_id\`)
COMMENT '门店日销售汇总表';`,
    isSynced: 1,
    syncTime: '2026-03-11T04:51:14',
    storageSize: 8192,
    dorisCreateTime: '2026-03-11T04:51:14',
    rowCount: 3,
    dorisUpdateTime: '2026-03-11T04:51:14',
    createdAt: '2026-03-11T04:51:14',
    updatedAt: '2026-03-11T04:51:14',
    deleted: 0
  },
  {
    id: 1236,
    clusterId: DEMO_CLUSTER_ID,
    tableName: 'demo_order_risk_alert',
    tableType: 'BASE TABLE',
    originTableName: 'demo_order_risk_alert',
    tableComment: '订单风险预警表',
    layer: 'ADS',
    businessDomain: 'tech',
    dataDomain: 'ops',
    customIdentifier: 'demo_order_risk_alert_tbl',
    statisticsCycle: '30m',
    updateType: 'mi',
    tableModel: 'UNIQUE',
    bucketNum: 4,
    replicaNum: 1,
    dbName: DEMO_DATABASE,
    owner: 'readme',
    status: 'active',
    lifecycleDays: 365,
    partitionColumn: 'detected_at',
    distributionColumn: 'order_id',
    keyColumns: 'order_id',
    dorisDdl: `CREATE TABLE \`demo_order_risk_alert\` (
  \`order_id\` BIGINT NOT NULL,
  \`risk_level\` VARCHAR(20),
  \`risk_reason\` VARCHAR(100),
  \`detected_at\` DATETIME
) ENGINE=OLAP
UNIQUE KEY(\`order_id\`)
COMMENT '订单风险预警表';`,
    isSynced: 1,
    syncTime: '2026-03-11T04:51:14',
    storageSize: 4096,
    dorisCreateTime: '2026-03-11T04:51:14',
    rowCount: 2,
    dorisUpdateTime: '2026-03-11T04:51:14',
    createdAt: '2026-03-11T04:51:14',
    updatedAt: '2026-03-11T04:51:14',
    deleted: 0
  }
]

const tableRows = {
  demo_member_profile: [
    { member_id: 1001, member_name: '林青', member_level: 'gold', city_name: '上海', last_active_at: '2026-03-10 19:12:00' },
    { member_id: 1002, member_name: '周舟', member_level: 'silver', city_name: '杭州', last_active_at: '2026-03-10 18:40:00' },
    { member_id: 1003, member_name: '沈野', member_level: 'gold', city_name: '苏州', last_active_at: '2026-03-10 18:05:00' },
    { member_id: 1004, member_name: '魏宁', member_level: 'new', city_name: '南京', last_active_at: '2026-03-10 17:20:00' }
  ],
  demo_order_event_raw: [
    { order_id: 9001001, member_id: 1001, store_id: 201, order_amount: 188.0, created_at: '2026-03-10 09:30:12', pay_status: 'paid' },
    { order_id: 9001002, member_id: 1002, store_id: 202, order_amount: 326.5, created_at: '2026-03-10 09:40:56', pay_status: 'paid' },
    { order_id: 9001003, member_id: 1003, store_id: 201, order_amount: 88.0, created_at: '2026-03-10 10:11:02', pay_status: 'paid' },
    { order_id: 9001004, member_id: 1004, store_id: 203, order_amount: 699.0, created_at: '2026-03-10 10:54:40', pay_status: 'pending_review' },
    { order_id: 9001005, member_id: 1001, store_id: 201, order_amount: 59.9, created_at: '2026-03-10 11:20:28', pay_status: 'paid' }
  ],
  demo_order_detail: [
    { order_id: 9001001, member_id: 1001, store_id: 201, city_name: '上海', member_level: 'gold', order_amount: 188.0, order_date: '2026-03-10', pay_status: 'paid' },
    { order_id: 9001002, member_id: 1002, store_id: 202, city_name: '杭州', member_level: 'silver', order_amount: 326.5, order_date: '2026-03-10', pay_status: 'paid' },
    { order_id: 9001003, member_id: 1003, store_id: 201, city_name: '苏州', member_level: 'gold', order_amount: 88.0, order_date: '2026-03-10', pay_status: 'paid' },
    { order_id: 9001004, member_id: 1004, store_id: 203, city_name: '南京', member_level: 'new', order_amount: 699.0, order_date: '2026-03-10', pay_status: 'pending_review' },
    { order_id: 9001005, member_id: 1001, store_id: 201, city_name: '上海', member_level: 'gold', order_amount: 59.9, order_date: '2026-03-10', pay_status: 'paid' }
  ],
  demo_store_sales_daily: [
    { stat_date: '2026-03-10', store_id: 201, paid_order_cnt: 3, paid_order_amount: 335.9 },
    { stat_date: '2026-03-10', store_id: 202, paid_order_cnt: 1, paid_order_amount: 326.5 },
    { stat_date: '2026-03-10', store_id: 203, paid_order_cnt: 0, paid_order_amount: 0.0 }
  ],
  demo_order_risk_alert: [
    { order_id: 9001004, risk_level: 'high', risk_reason: '待人工复核', detected_at: '2026-03-11 10:10:05' },
    { order_id: 9001010, risk_level: 'medium', risk_reason: '地址异常', detected_at: '2026-03-11 09:58:14' }
  ]
}

const baseWorkflows = [
  {
    id: 2,
    workflowCode: null,
    projectCode: 20002,
    workflowName: 'README 演示 - 风险识别链路',
    status: 'offline',
    publishStatus: 'published',
    currentVersionId: 2,
    lastPublishedVersionId: 2,
    description: '基于订单明细识别高风险订单，供风控值班同学复核。',
    createdBy: 'readme',
    updatedBy: 'readme',
    taskGroupName: 'demo_realtime',
    dolphinScheduleId: 920002,
    scheduleState: 'OFFLINE',
    scheduleCron: '0 */10 * * * ?',
    scheduleTimezone: 'Asia/Shanghai',
    scheduleStartTime: '2026-03-01T00:00:00',
    scheduleEndTime: '2026-12-31T23:59:59',
    syncSource: 'manual',
    runtimeSyncStatus: 'success',
    runtimeSyncMessage: '演示数据已同步到本地工作流快照。',
    runtimeSyncAt: '2026-03-11T10:15:00',
    createdAt: '2026-03-10T10:10:00',
    updatedAt: '2026-03-11T04:51:14',
    deleted: 0,
    latestInstanceId: 820014,
    latestInstanceState: 'FAILED',
    latestInstanceStartTime: '2026-03-11T10:10:00',
    latestInstanceEndTime: '2026-03-11T10:12:00',
    currentVersionNo: 1
  },
  {
    id: 1,
    workflowCode: null,
    projectCode: 20001,
    workflowName: 'README 演示 - 订单主题加工链路',
    status: 'online',
    publishStatus: 'published',
    currentVersionId: 1,
    lastPublishedVersionId: 1,
    description: '从订单事件和会员画像生成订单主题宽表，并汇总门店日销售指标。',
    createdBy: 'readme',
    updatedBy: 'readme',
    taskGroupName: 'demo_etl',
    dolphinScheduleId: 920001,
    scheduleState: 'ONLINE',
    scheduleCron: '0 5 2 * * ?',
    scheduleTimezone: 'Asia/Shanghai',
    scheduleStartTime: '2026-03-01T00:00:00',
    scheduleEndTime: '2026-12-31T23:59:59',
    syncSource: 'manual',
    runtimeSyncStatus: 'success',
    runtimeSyncMessage: '演示数据已同步到本地工作流快照。',
    runtimeSyncAt: '2026-03-11T10:08:00',
    createdAt: '2026-03-10T09:15:00',
    updatedAt: '2026-03-11T04:51:14',
    deleted: 0,
    latestInstanceId: 810001,
    latestInstanceState: 'SUCCESS',
    latestInstanceStartTime: '2026-03-11T09:30:00',
    latestInstanceEndTime: '2026-03-11T09:36:00',
    currentVersionNo: 1
  }
]

const baseTasks = [
  {
    id: 3,
    taskName: 'README 演示 - 风险订单识别',
    taskCode: 'readme_demo_build_order_risk_alert',
    taskType: 'stream',
    engine: 'dolphin',
    dolphinNodeType: 'FLINK',
    datasourceName: '演示 Doris 连接',
    datasourceType: 'MYSQL',
    taskGroupName: 'demo_realtime',
    taskSql: 'INSERT INTO demo_order_risk_alert SELECT ... FROM demo_order_detail WHERE pay_status <> \'paid\'',
    taskDesc: '从订单明细中识别需要人工复核的风险订单。',
    scheduleCron: '0 */10 * * * ?',
    priority: 7,
    timeoutSeconds: 1200,
    retryTimes: 2,
    retryInterval: 30,
    owner: 'readme',
    status: 'failed',
    dolphinTaskVersion: 1,
    createdAt: '2026-03-10T10:00:00',
    updatedAt: '2026-03-11T10:12:00',
    deleted: 0,
    workflowId: 2,
    workflowName: 'README 演示 - 风险识别链路',
    upstreamTaskCount: 0,
    downstreamTaskCount: 0,
    executionStatus: {
      taskId: 3,
      executionId: 'local-demo-820014-01',
      status: 'failed',
      startTime: '2026-03-11T10:10:00',
      endTime: '2026-03-11T10:12:10',
      durationSeconds: 130,
      errorMessage: '命中风控规则配置校验，已阻断自动发送。',
      logUrl: null,
      triggerType: 'schedule',
      dolphinWorkflowCode: null,
      dolphinTaskCode: null,
      dolphinWorkflowUrl: null,
      dolphinTaskUrl: null,
      dolphinProjectName: 'README 演示 - 风险识别链路'
    }
  },
  {
    id: 2,
    taskName: 'README 演示 - 门店日销售汇总',
    taskCode: 'readme_demo_build_store_sales_daily',
    taskType: 'batch',
    engine: 'dolphin',
    dolphinNodeType: 'SQL',
    datasourceName: '演示 Doris 连接',
    datasourceType: 'MYSQL',
    taskGroupName: 'demo_etl',
    taskSql: 'INSERT INTO demo_store_sales_daily SELECT ... FROM demo_order_detail GROUP BY stat_date, store_id',
    taskDesc: '按门店与日期汇总支付订单数和金额。',
    scheduleCron: '0 5 2 * * ?',
    priority: 5,
    timeoutSeconds: 1800,
    retryTimes: 1,
    retryInterval: 60,
    owner: 'readme',
    status: 'running',
    dolphinTaskVersion: 1,
    createdAt: '2026-03-10T09:40:00',
    updatedAt: '2026-03-11T10:06:00',
    deleted: 0,
    workflowId: 1,
    workflowName: 'README 演示 - 订单主题加工链路',
    upstreamTaskCount: 1,
    downstreamTaskCount: 0,
    executionStatus: {
      taskId: 2,
      executionId: 'local-demo-810001-02',
      status: 'running',
      startTime: '2026-03-11T10:05:00',
      endTime: null,
      durationSeconds: null,
      errorMessage: null,
      logUrl: null,
      triggerType: 'manual',
      dolphinWorkflowCode: null,
      dolphinTaskCode: null,
      dolphinWorkflowUrl: null,
      dolphinTaskUrl: null,
      dolphinProjectName: 'README 演示 - 订单主题加工链路'
    }
  },
  {
    id: 1,
    taskName: 'README 演示 - 订单明细加工',
    taskCode: 'readme_demo_build_order_detail',
    taskType: 'batch',
    engine: 'dolphin',
    dolphinNodeType: 'SQL',
    datasourceName: '演示 Doris 连接',
    datasourceType: 'MYSQL',
    taskGroupName: 'demo_etl',
    taskSql: 'INSERT INTO demo_order_detail SELECT ... FROM demo_order_event_raw JOIN demo_member_profile ...',
    taskDesc: '将订单事件与会员画像汇总成订单明细宽表。',
    scheduleCron: '0 */30 * * * ?',
    priority: 6,
    timeoutSeconds: 1800,
    retryTimes: 1,
    retryInterval: 60,
    owner: 'readme',
    status: 'published',
    dolphinTaskVersion: 1,
    createdAt: '2026-03-10T09:20:00',
    updatedAt: '2026-03-11T09:32:00',
    deleted: 0,
    workflowId: 1,
    workflowName: 'README 演示 - 订单主题加工链路',
    upstreamTaskCount: 0,
    downstreamTaskCount: 1,
    executionStatus: {
      taskId: 1,
      executionId: 'local-demo-810001-01',
      status: 'success',
      startTime: '2026-03-11T09:30:00',
      endTime: '2026-03-11T09:32:40',
      durationSeconds: 160,
      errorMessage: null,
      logUrl: null,
      triggerType: 'schedule',
      dolphinWorkflowCode: null,
      dolphinTaskCode: null,
      dolphinWorkflowUrl: null,
      dolphinTaskUrl: null,
      dolphinProjectName: 'README 演示 - 订单主题加工链路'
    }
  }
]

const baseExecutions = [
  {
    id: 6,
    taskId: 1,
    executionId: 'local-demo-810001-03',
    status: 'success',
    startTime: '2026-03-11T07:30:00',
    endTime: '2026-03-11T07:32:02',
    durationSeconds: 122,
    rowsOutput: 5,
    errorMessage: null,
    logUrl: null,
    triggerType: 'schedule',
    createdAt: '2026-03-11T07:32:02',
    updatedAt: '2026-03-11T07:32:02',
    workflowCode: null,
    workflowName: 'README 演示 - 订单主题加工链路',
    taskCode: 'readme_demo_build_order_detail',
    workflowInstanceUrl: null,
    taskDefinitionUrl: null,
    dolphinInstanceId: null,
    dolphinState: null,
    dolphinStartTime: null,
    dolphinEndTime: null,
    dolphinDuration: null,
    runTimes: 1,
    host: 'demo-worker-01',
    commandType: 'SCHEDULER'
  },
  {
    id: 5,
    taskId: 3,
    executionId: 'local-demo-820014-01',
    status: 'failed',
    startTime: '2026-03-11T10:10:00',
    endTime: '2026-03-11T10:12:10',
    durationSeconds: 130,
    rowsOutput: 2,
    errorMessage: '命中风控规则配置校验，已阻断自动发送。',
    logUrl: null,
    triggerType: 'schedule',
    createdAt: '2026-03-11T10:12:10',
    updatedAt: '2026-03-11T10:12:10',
    workflowCode: null,
    workflowName: 'README 演示 - 风险识别链路',
    taskCode: 'readme_demo_build_order_risk_alert',
    workflowInstanceUrl: null,
    taskDefinitionUrl: null,
    dolphinInstanceId: null,
    dolphinState: null,
    dolphinStartTime: null,
    dolphinEndTime: null,
    dolphinDuration: null,
    runTimes: 1,
    host: 'demo-worker-02',
    commandType: 'SCHEDULER'
  },
  {
    id: 4,
    taskId: 3,
    executionId: 'local-demo-820014-00',
    status: 'success',
    startTime: '2026-03-11T09:50:00',
    endTime: '2026-03-11T09:51:28',
    durationSeconds: 88,
    rowsOutput: 1,
    errorMessage: null,
    logUrl: null,
    triggerType: 'schedule',
    createdAt: '2026-03-11T09:51:28',
    updatedAt: '2026-03-11T09:51:28',
    workflowCode: null,
    workflowName: 'README 演示 - 风险识别链路',
    taskCode: 'readme_demo_build_order_risk_alert',
    workflowInstanceUrl: null,
    taskDefinitionUrl: null,
    dolphinInstanceId: null,
    dolphinState: null,
    dolphinStartTime: null,
    dolphinEndTime: null,
    dolphinDuration: null,
    runTimes: 1,
    host: 'demo-worker-02',
    commandType: 'SCHEDULER'
  },
  {
    id: 3,
    taskId: 2,
    executionId: 'local-demo-810001-02',
    status: 'running',
    startTime: '2026-03-11T10:05:00',
    endTime: null,
    durationSeconds: null,
    rowsOutput: 0,
    errorMessage: null,
    logUrl: null,
    triggerType: 'manual',
    createdAt: '2026-03-11T10:05:00',
    updatedAt: '2026-03-11T10:05:00',
    workflowCode: null,
    workflowName: 'README 演示 - 订单主题加工链路',
    taskCode: 'readme_demo_build_store_sales_daily',
    workflowInstanceUrl: null,
    taskDefinitionUrl: null,
    dolphinInstanceId: null,
    dolphinState: null,
    dolphinStartTime: null,
    dolphinEndTime: null,
    dolphinDuration: null,
    runTimes: 1,
    host: 'demo-worker-01',
    commandType: 'COMPLEMENT_DATA'
  },
  {
    id: 2,
    taskId: 2,
    executionId: 'local-demo-810001-00',
    status: 'success',
    startTime: '2026-03-10T10:05:00',
    endTime: '2026-03-10T10:07:20',
    durationSeconds: 140,
    rowsOutput: 3,
    errorMessage: null,
    logUrl: null,
    triggerType: 'schedule',
    createdAt: '2026-03-10T10:07:20',
    updatedAt: '2026-03-10T10:07:20',
    workflowCode: null,
    workflowName: 'README 演示 - 订单主题加工链路',
    taskCode: 'readme_demo_build_store_sales_daily',
    workflowInstanceUrl: null,
    taskDefinitionUrl: null,
    dolphinInstanceId: null,
    dolphinState: null,
    dolphinStartTime: null,
    dolphinEndTime: null,
    dolphinDuration: null,
    runTimes: 1,
    host: 'demo-worker-01',
    commandType: 'SCHEDULER'
  },
  {
    id: 1,
    taskId: 1,
    executionId: 'local-demo-810001-01',
    status: 'success',
    startTime: '2026-03-11T09:30:00',
    endTime: '2026-03-11T09:32:40',
    durationSeconds: 160,
    rowsOutput: 5,
    errorMessage: null,
    logUrl: null,
    triggerType: 'schedule',
    createdAt: '2026-03-11T09:32:40',
    updatedAt: '2026-03-11T09:32:40',
    workflowCode: null,
    workflowName: 'README 演示 - 订单主题加工链路',
    taskCode: 'readme_demo_build_order_detail',
    workflowInstanceUrl: null,
    taskDefinitionUrl: null,
    dolphinInstanceId: null,
    dolphinState: null,
    dolphinStartTime: null,
    dolphinEndTime: null,
    dolphinDuration: null,
    runTimes: 1,
    host: 'demo-worker-01',
    commandType: 'SCHEDULER'
  }
]

const businessDomainOptions = [
  {
    id: 1,
    domainCode: 'tech',
    domainName: '技术域',
    description: 'README 演示业务域'
  }
]

const dataDomainOptions = [
  { id: 1, domainCode: 'dev', domainName: '研发域', businessDomain: 'tech', description: '研发相关元数据' },
  { id: 2, domainCode: 'ops', domainName: '运维域', businessDomain: 'tech', description: '任务调度与治理相关数据' },
  { id: 3, domainCode: 'public', domainName: '公共域', businessDomain: 'tech', description: '公共维度与字典数据' }
]
const baseQueryHistory = [
  {
    id: 90003,
    clusterId: DEMO_CLUSTER_ID,
    clusterName: '演示 Doris 连接',
    databaseName: DEMO_DATABASE,
    sqlText: 'SELECT city_name, SUM(order_amount) AS total_amount\nFROM `opendataworks`.`demo_order_detail`\nGROUP BY city_name\nORDER BY total_amount DESC;',
    previewRowCount: 4,
    durationMs: 24,
    hasMore: 0,
    resultPreview: JSON.stringify({
      columns: ['city_name', 'total_amount'],
      rows: [
        { city_name: '南京', total_amount: 699.0 },
        { city_name: '杭州', total_amount: 326.5 },
        { city_name: '上海', total_amount: 247.9 },
        { city_name: '苏州', total_amount: 88.0 }
      ]
    }),
    executedBy: 'demo',
    executedAt: '2026-03-11T14:10:00'
  },
  {
    id: 90002,
    clusterId: DEMO_CLUSTER_ID,
    clusterName: '演示 Doris 连接',
    databaseName: DEMO_DATABASE,
    sqlText: 'SELECT *\nFROM `opendataworks`.`demo_store_sales_daily`\nLIMIT 200;',
    previewRowCount: 3,
    durationMs: 18,
    hasMore: 0,
    resultPreview: JSON.stringify({
      columns: ['stat_date', 'store_id', 'paid_order_cnt', 'paid_order_amount'],
      rows: tableRows.demo_store_sales_daily
    }),
    executedBy: 'demo',
    executedAt: '2026-03-11T14:06:00'
  },
  {
    id: 90001,
    clusterId: DEMO_CLUSTER_ID,
    clusterName: '演示 Doris 连接',
    databaseName: DEMO_DATABASE,
    sqlText: 'SELECT *\nFROM `opendataworks`.`demo_order_detail`\nLIMIT 200;',
    previewRowCount: 5,
    durationMs: 8,
    hasMore: 0,
    resultPreview: JSON.stringify({
      columns: ['order_id', 'member_id', 'store_id', 'city_name', 'member_level', 'order_amount', 'order_date', 'pay_status'],
      rows: tableRows.demo_order_detail
    }),
    executedBy: 'demo',
    executedAt: '2026-03-11T14:02:00'
  }
]

const tableTaskMap = {
  1232: { writeTasks: [], readTasks: [baseTasks[2]] },
  1233: { writeTasks: [], readTasks: [baseTasks[2]] },
  1234: { writeTasks: [baseTasks[2]], readTasks: [baseTasks[0], baseTasks[1]] },
  1235: { writeTasks: [baseTasks[1]], readTasks: [] },
  1236: { writeTasks: [baseTasks[0]], readTasks: [] }
}

const lineageEdges = [
  { source: 1232, target: 1234, taskId: 1 },
  { source: 1233, target: 1234, taskId: 1 },
  { source: 1234, target: 1235, taskId: 2 },
  { source: 1234, target: 1236, taskId: 3 }
]

const accessStatsMap = {
  1232: {
    tableId: 1232,
    clusterId: DEMO_CLUSTER_ID,
    databaseName: DEMO_DATABASE,
    tableName: 'demo_member_profile',
    totalAccessCount: 17,
    recentAccessCount: 5,
    accessCount7d: 12,
    accessCount30d: 17,
    lastAccessTime: '2026-03-11T14:08:00',
    firstAccessTime: '2026-03-10T09:30:00',
    distinctUserCount: 3,
    averageDurationMs: 19,
    recentDays: 30,
    trendDays: 14,
    trend: [
      { date: '2026-03-08', accessCount: 2 },
      { date: '2026-03-09', accessCount: 4 },
      { date: '2026-03-10', accessCount: 6 },
      { date: '2026-03-11', accessCount: 5 }
    ],
    topUsers: [
      { userId: 'readme', accessCount: 8, lastAccessTime: '2026-03-11T14:08:00' },
      { userId: 'analyst', accessCount: 5, lastAccessTime: '2026-03-11T11:32:00' },
      { userId: 'demo', accessCount: 4, lastAccessTime: '2026-03-10T17:10:00' }
    ],
    dorisAuditEnabled: true,
    dorisAuditSource: 'demo',
    note: ''
  },
  1234: {
    tableId: 1234,
    clusterId: DEMO_CLUSTER_ID,
    databaseName: DEMO_DATABASE,
    tableName: 'demo_order_detail',
    totalAccessCount: 36,
    recentAccessCount: 11,
    accessCount7d: 25,
    accessCount30d: 36,
    lastAccessTime: '2026-03-11T14:25:10',
    firstAccessTime: '2026-03-10T09:30:00',
    distinctUserCount: 4,
    averageDurationMs: 27,
    recentDays: 30,
    trendDays: 14,
    trend: [
      { date: '2026-03-08', accessCount: 4 },
      { date: '2026-03-09', accessCount: 5 },
      { date: '2026-03-10', accessCount: 9 },
      { date: '2026-03-11', accessCount: 11 }
    ],
    topUsers: [
      { userId: 'demo', accessCount: 12, lastAccessTime: '2026-03-11T14:25:10' },
      { userId: 'analyst', accessCount: 9, lastAccessTime: '2026-03-11T13:04:22' },
      { userId: 'readme', accessCount: 8, lastAccessTime: '2026-03-11T10:18:00' },
      { userId: 'bi', accessCount: 7, lastAccessTime: '2026-03-11T09:36:15' }
    ],
    dorisAuditEnabled: true,
    dorisAuditSource: 'demo',
    note: ''
  }
}

accessStatsMap[1235] = {
  tableId: 1235, clusterId: DEMO_CLUSTER_ID, databaseName: DEMO_DATABASE, tableName: 'demo_store_sales_daily',
  totalAccessCount: 24, recentAccessCount: 24, accessCount7d: 24, accessCount30d: 24,
  distinctUserCount: 3, averageDurationMs: 56, recentDays: 30, trendDays: 14,
  lastAccessTime: '2026-03-11T14:25:10', firstAccessTime: '2026-03-08T09:30:00',
  trend: [{ date:'2026-03-08', accessCount:3 }, { date:'2026-03-09', accessCount:5 }, { date:'2026-03-10', accessCount:7 }, { date:'2026-03-11', accessCount:9 }],
  topUsers: [{ userId:'analyst', accessCount:12, lastAccessTime:'2026-03-11T14:25:10' }, { userId:'readme', accessCount:8, lastAccessTime:'2026-03-11T11:32:00' }, { userId:'bi', accessCount:4, lastAccessTime:'2026-03-10T17:10:00' }],
  dorisAuditEnabled:true, dorisAuditSource:'demo', tableAccessSyncStatus:'READY', tableAccessLastSyncedAt:'2026-03-11T14:30:00', tableAccessCoverageComplete:true, note:''
}

const statisticsHistoryMap = {
  1232: [
    { statisticsTime: '2026-03-08T00:00:00', rowCount: 4, dataSize: 8192 },
    { statisticsTime: '2026-03-09T00:00:00', rowCount: 4, dataSize: 8192 },
    { statisticsTime: '2026-03-10T00:00:00', rowCount: 4, dataSize: 8192 },
    { statisticsTime: '2026-03-11T00:00:00', rowCount: 4, dataSize: 8192 }
  ],
  1233: [
    { statisticsTime: '2026-03-08T00:00:00', rowCount: 5, dataSize: 12288 },
    { statisticsTime: '2026-03-09T00:00:00', rowCount: 5, dataSize: 12288 },
    { statisticsTime: '2026-03-10T00:00:00', rowCount: 5, dataSize: 12288 },
    { statisticsTime: '2026-03-11T00:00:00', rowCount: 5, dataSize: 12288 }
  ],
  1234: [
    { statisticsTime: '2026-03-08T00:00:00', rowCount: 5, dataSize: 12288 },
    { statisticsTime: '2026-03-09T00:00:00', rowCount: 5, dataSize: 14336 },
    { statisticsTime: '2026-03-10T00:00:00', rowCount: 5, dataSize: 16384 },
    { statisticsTime: '2026-03-11T00:00:00', rowCount: 5, dataSize: 16384 }
  ],
  1235: [
    { statisticsTime: '2026-03-08T00:00:00', rowCount: 3, dataSize: 6144 },
    { statisticsTime: '2026-03-09T00:00:00', rowCount: 3, dataSize: 7168 },
    { statisticsTime: '2026-03-10T00:00:00', rowCount: 3, dataSize: 8192 },
    { statisticsTime: '2026-03-11T00:00:00', rowCount: 3, dataSize: 8192 }
  ],
  1236: [
    { statisticsTime: '2026-03-08T00:00:00', rowCount: 1, dataSize: 2048 },
    { statisticsTime: '2026-03-09T00:00:00', rowCount: 1, dataSize: 2048 },
    { statisticsTime: '2026-03-10T00:00:00', rowCount: 2, dataSize: 4096 },
    { statisticsTime: '2026-03-11T00:00:00', rowCount: 2, dataSize: 4096 }
  ]
}

const clone = (value) => JSON.parse(JSON.stringify(value))

let queryHistoryState = clone(baseQueryHistory)
let queryHistorySeed = 91000

const getTables = () => clone(baseTables)
const getWorkflows = () => clone(baseWorkflows)
const getTasks = () => clone(baseTasks)
const getExecutions = () => clone(baseExecutions)

const getTableById = (id) => baseTables.find((item) => Number(item.id) === Number(id)) || null
const getTableByName = (tableName) => baseTables.find((item) => item.tableName === tableName) || null

const getTableRows = (tableName) => clone(tableRows[tableName] || [])
const getTableFields = (tableId) => clone(baseTableFields[Number(tableId)] || [])
const getTableTasks = (tableId) => clone(tableTaskMap[Number(tableId)] || { writeTasks: [], readTasks: [] })

const getLineageForTable = (tableId) => {
  const upstreamIds = lineageEdges.filter((item) => Number(item.target) === Number(tableId)).map((item) => item.source)
  const downstreamIds = lineageEdges.filter((item) => Number(item.source) === Number(tableId)).map((item) => item.target)
  return {
    upstreamTables: baseTables.filter((item) => upstreamIds.includes(item.id)).map((item) => ({ ...item })),
    downstreamTables: baseTables.filter((item) => downstreamIds.includes(item.id)).map((item) => ({ ...item }))
  }
}

const buildLineageGraph = (params = {}) => {
  const centerTableId = Number(params.tableId || 0)
  if (centerTableId) {
    const center = getTableById(centerTableId)
    if (!center) {
      return { nodes: [], edges: [] }
    }
    const relatedTableIds = new Set([center.id])
    lineageEdges.forEach((edge) => {
      if (edge.source === center.id || edge.target === center.id) {
        relatedTableIds.add(edge.source)
        relatedTableIds.add(edge.target)
      }
    })
    const nodes = baseTables
      .filter((item) => relatedTableIds.has(item.id))
      .map((item) => ({
        id: item.id,
        tableId: item.id,
        clusterId: item.clusterId,
        dbName: item.dbName,
        tableName: item.tableName,
        name: item.tableName,
        comment: item.tableComment,
        tableComment: item.tableComment,
        layer: item.layer,
        businessDomain: item.businessDomain,
        dataDomain: item.dataDomain,
        inDegree: lineageEdges.filter((edge) => edge.target === item.id).length,
        outDegree: lineageEdges.filter((edge) => edge.source === item.id).length
      }))
    const edges = lineageEdges.filter((item) => relatedTableIds.has(item.source) && relatedTableIds.has(item.target))
    return { nodes, edges }
  }

  let nodes = baseTables.filter((item) => {
    if (params.clusterId && Number(params.clusterId) !== item.clusterId) return false
    if (params.dbName && params.dbName !== item.dbName) return false
    if (params.layer && params.layer !== item.layer) return false
    if (params.businessDomain && params.businessDomain !== item.businessDomain) return false
    if (params.dataDomain && params.dataDomain !== item.dataDomain) return false
    if (params.keyword) {
      const keyword = String(params.keyword).toLowerCase()
      const haystacks = [item.tableName, item.tableComment, item.businessDomain, item.dataDomain]
      if (!haystacks.some((value) => String(value || '').toLowerCase().includes(keyword))) {
        return false
      }
    }
    return true
  })

  const nodeIds = new Set(nodes.map((item) => item.id))
  const edges = lineageEdges.filter((item) => nodeIds.has(item.source) && nodeIds.has(item.target))

  nodes = nodes.map((item) => ({
    id: item.id,
    tableId: item.id,
    clusterId: item.clusterId,
    dbName: item.dbName,
    tableName: item.tableName,
    name: item.tableName,
    comment: item.tableComment,
    tableComment: item.tableComment,
    layer: item.layer,
    businessDomain: item.businessDomain,
    dataDomain: item.dataDomain,
    inDegree: edges.filter((edge) => edge.target === item.id).length,
    outDegree: edges.filter((edge) => edge.source === item.id).length
  }))
  return { nodes, edges }
}

const toPaged = (records, pageNum = 1, pageSize = 10) => {
  const currentPage = Math.max(1, Number(pageNum) || 1)
  const currentSize = Math.max(1, Number(pageSize) || 10)
  const start = (currentPage - 1) * currentSize
  return {
    total: records.length,
    records: records.slice(start, start + currentSize)
  }
}

const parseData = (value) => {
  if (!value) return {}
  if (typeof value === 'string') {
    try {
      return JSON.parse(value)
    } catch (_) {
      return {}
    }
  }
  return value
}

const createResponse = (config, data, status = 200, statusText = 'OK') => Promise.resolve({
  data: {
    code: 200,
    message: 'success',
    data
  },
  status,
  statusText,
  headers: {},
  config,
  request: {}
})

const createRejectedResponse = (config, message, status = 400) => {
  const error = new Error(message)
  error.config = config
  error.response = {
    status,
    data: {
      code: status,
      message
    },
    config,
    headers: {}
  }
  return Promise.reject(error)
}

const createCanceledResponse = (config) => {
  const error = new Error('canceled')
  error.code = 'ERR_CANCELED'
  error.name = 'CanceledError'
  error.config = config
  return Promise.reject(error)
}

const parseRequestUrl = (config) => {
  const rawUrl = String(config.url || '/')
  const rawBaseUrl = String(config.baseURL || '')
  const urlAlreadyIncludesBase = rawBaseUrl && rawUrl.startsWith(rawBaseUrl)
  const urlAlreadyIncludesApiPrefix = rawBaseUrl !== '/api' && rawUrl.startsWith('/api/')
  const combinedUrl = rawBaseUrl
    && !/^[a-z][a-z\d+.-]*:\/\//i.test(rawUrl)
    && !urlAlreadyIncludesBase
    && !urlAlreadyIncludesApiPrefix
    ? `${rawBaseUrl.replace(/\/+$/, '')}/${rawUrl.replace(/^\/+/, '')}`
    : rawUrl
  const url = new URL(combinedUrl || '/', 'https://demo.local')
  const pathname = url.pathname.startsWith('/api/')
    ? url.pathname.slice(4)
    : url.pathname
  const params = new URLSearchParams(url.search)
  Object.entries(config.params || {}).forEach(([key, value]) => {
    if (value === undefined || value === null || value === '') {
      return
    }
    params.set(key, String(value))
  })
  const paramObject = {}
  params.forEach((value, key) => {
    paramObject[key] = value
  })
  return {
    method: String(config.method || 'get').toLowerCase(),
    pathname,
    params: paramObject,
    body: parseData(config.data)
  }
}

const inferDemoTypeName = (columnName, rows = []) => {
  for (const row of rows) {
    const val = row?.[columnName]
    if (val === null || val === undefined) continue
    if (typeof val === 'number') return Number.isInteger(val) ? 'BIGINT' : 'DECIMAL'
    if (typeof val === 'object') return 'JSON'
    return 'VARCHAR'
  }
  return 'VARCHAR'
}

const buildDemoColumnMeta = (columns = [], rows = [], fields = []) => {
  const fieldTypeMap = new Map(
    (fields || []).map((item) => [item.fieldName, item.fieldType || 'VARCHAR'])
  )
  return columns.map((key) => ({
    key,
    label: key,
    typeName: fieldTypeMap.get(key) || inferDemoTypeName(key, rows)
  }))
}

const getPreviewPayload = (tableName, limit = 200) => {
  const rows = getTableRows(tableName).slice(0, Math.max(1, Number(limit) || 200))
  const fields = getTableFields(getTableByName(tableName)?.id || 0)
  const columns = rows.length ? Object.keys(rows[0]) : fields.map((item) => item.fieldName)
  return {
    columns,
    columnMeta: buildDemoColumnMeta(columns, rows, fields),
    rows
  }
}

const abbreviateSql = (sql) => String(sql || '').trim().replace(/\s+/g, ' ').slice(0, 120)

const splitStatements = (sql) => {
  return String(sql || '')
    .split(';')
    .map((item) => item.trim())
    .filter(Boolean)
}

const inferSqlType = (sql) => {
  const normalized = String(sql || '').trim().toUpperCase()
  if (normalized.startsWith('EXPLAIN')) return 'EXPLAIN'
  if (normalized.startsWith('SELECT')) return 'SELECT'
  if (normalized.startsWith('INSERT')) return 'INSERT'
  if (normalized.startsWith('UPDATE')) return 'UPDATE'
  if (normalized.startsWith('DELETE')) return 'DELETE'
  if (normalized.startsWith('CREATE')) return 'CREATE'
  if (normalized.startsWith('DROP')) return 'DROP'
  return 'UNKNOWN'
}

const extractTableNameFromSql = (sql) => {
  const text = String(sql || '')
  const explicitMatch = text.match(/from\s+`([^`]+)`\.`([^`]+)`/i)
  if (explicitMatch) {
    return explicitMatch[2]
  }
  const simpleMatch = text.match(/from\s+([a-zA-Z0-9_]+)/i)
  if (simpleMatch) {
    return simpleMatch[1]
  }
  return ''
}

const demoProviderSettings = {
  provider_id: 'demo-provider',
  model: 'demo-nl2sql',
  providers: [
    {
      provider_id: 'demo-provider',
      display_name: 'Demo 模型',
      provider_group: '演示',
      provider_enabled: true,
      enabled: true,
      models: ['demo-nl2sql'],
      supported_models: ['demo-nl2sql'],
      custom_models: [],
      default_model: 'demo-nl2sql',
      base_url: 'https://demo.local',
      auth_token_set: true,
      supports_partial_messages: true,
      validation_status: 'verified',
      validation_message: '演示模式使用前端模拟响应。',
      model_detections: {
        'demo-nl2sql': {
          status: 'verified',
          message: '演示模型可用',
          checked_at: '2026-05-22T00:00:00+08:00'
        }
      }
    }
  ],
  widget_allowed_sites: [
    {
      website_id: 'mall-portal',
      project_name: '商城官网',
      project_color: '#4A90A4',
      allowed_origins: ['https://mall.demo.example.com']
    },
    {
      website_id: 'ops-console',
      project_name: '运营后台',
      project_color: '#7C5CFC',
      allowed_origins: ['https://ops.demo.example.com']
    }
  ]
}

const demoWidgetMessage = (seq, sender, content, ts) => ({
  message_id: `demo-widget-msg-${seq}`,
  topic_id: '',
  task_id: sender === 'assistant' ? `demo-widget-task-${seq}` : '',
  sender_type: sender,
  type: sender === 'user' ? 'chat' : 'assistant',
  status: 'success',
  content,
  event: '',
  seq_id: seq,
  feedback: '',
  show_in_ui: 1,
  created_at: ts,
  updated_at: ts
})

const demoWidgetTopics = [
  {
    topic_id: 'demo-widget-topic-1',
    title: '最近 7 天的下单转化率',
    chat_topic_id: 'demo-widget-chat-1',
    chat_conversation_id: 'demo-widget-conv-1',
    agent_id: 'agent_default',
    current_task_id: null,
    current_task_status: null,
    message_count: 4,
    last_message_preview: '最近 7 天整体下单转化率为 18.6%，较上周提升 1.2 个百分点。',
    source: 'widget',
    website_id: 'mall-portal',
    external_user_id: 'u_10086',
    visitor_id: '',
    created_at: '2026-06-01T09:12:00+08:00',
    updated_at: '2026-06-01T09:15:33+08:00',
    messages: [
      demoWidgetMessage(1, 'user', '最近 7 天的下单转化率是多少？', '2026-06-01T09:12:00+08:00'),
      demoWidgetMessage(2, 'assistant', '正在查询最近 7 天的访问与下单数据……', '2026-06-01T09:12:08+08:00'),
      demoWidgetMessage(3, 'user', '和上一周对比怎么样？', '2026-06-01T09:14:20+08:00'),
      demoWidgetMessage(4, 'assistant', '最近 7 天整体下单转化率为 18.6%，较上周提升 1.2 个百分点，其中移动端贡献了主要增量。', '2026-06-01T09:15:33+08:00')
    ]
  },
  {
    topic_id: 'demo-widget-topic-2',
    title: '华东区门店销售排行',
    chat_topic_id: 'demo-widget-chat-2',
    chat_conversation_id: 'demo-widget-conv-2',
    agent_id: 'agent_default',
    current_task_id: null,
    current_task_status: null,
    message_count: 2,
    last_message_preview: '华东区销售额 Top3 门店为：上海徐汇店、杭州西湖店、南京新街口店。',
    source: 'widget',
    website_id: 'mall-portal',
    external_user_id: '',
    visitor_id: 'visitor-7f3a2b',
    created_at: '2026-05-31T20:01:10+08:00',
    updated_at: '2026-05-31T20:02:45+08:00',
    messages: [
      demoWidgetMessage(1, 'user', '帮我看看华东区门店销售排行', '2026-05-31T20:01:10+08:00'),
      demoWidgetMessage(2, 'assistant', '华东区销售额 Top3 门店为：上海徐汇店（¥182.4 万）、杭州西湖店（¥156.7 万）、南京新街口店（¥141.2 万）。', '2026-05-31T20:02:45+08:00')
    ]
  },
  {
    topic_id: 'demo-widget-topic-3',
    title: '昨日风控拦截订单明细',
    chat_topic_id: 'demo-widget-chat-3',
    chat_conversation_id: 'demo-widget-conv-3',
    agent_id: 'agent_default',
    current_task_id: null,
    current_task_status: null,
    message_count: 3,
    last_message_preview: '昨日共拦截 23 笔高风险订单，主要风险原因为「异常收货地址」。',
    source: 'widget',
    website_id: 'ops-console',
    external_user_id: 'ops_zhang',
    visitor_id: '',
    created_at: '2026-05-31T08:30:00+08:00',
    updated_at: '2026-05-31T08:33:12+08:00',
    messages: [
      demoWidgetMessage(1, 'user', '昨天风控拦截了多少订单？', '2026-05-31T08:30:00+08:00'),
      demoWidgetMessage(2, 'assistant', '昨日共拦截 23 笔高风险订单。', '2026-05-31T08:31:40+08:00'),
      demoWidgetMessage(3, 'assistant', '主要风险原因分布：异常收货地址 11 笔、高频下单 7 笔、设备指纹异常 5 笔。', '2026-05-31T08:33:12+08:00')
    ]
  },
  {
    topic_id: 'demo-widget-topic-4',
    title: '会员等级分布',
    chat_topic_id: 'demo-widget-chat-4',
    chat_conversation_id: 'demo-widget-conv-4',
    agent_id: 'agent_default',
    current_task_id: null,
    current_task_status: null,
    message_count: 2,
    last_message_preview: '当前注册会员共 12.8 万人，其中黄金及以上等级占比 21%。',
    source: 'widget',
    website_id: 'ops-console',
    external_user_id: '',
    visitor_id: 'visitor-aa19c0',
    created_at: '2026-05-30T15:48:00+08:00',
    updated_at: '2026-05-30T15:49:05+08:00',
    messages: [
      demoWidgetMessage(1, 'user', '现在各等级会员分别有多少？', '2026-05-30T15:48:00+08:00'),
      demoWidgetMessage(2, 'assistant', '当前注册会员共 12.8 万人，其中普通 79%、白银 0%、黄金 15%、铂金 6%，黄金及以上等级占比 21%。', '2026-05-30T15:49:05+08:00')
    ]
  }
]

const handleDemoWidgetTopics = (params = {}) => {
  const page = Math.max(1, Number(params.page) || 1)
  const pageSize = Math.max(1, Number(params.page_size) || 20)
  const keyword = String(params.keyword || '').trim().toLowerCase()
  const filtered = demoWidgetTopics.filter((topic) => {
    if (params.website_id && topic.website_id !== params.website_id) return false
    if (params.external_user_id && topic.external_user_id !== params.external_user_id) return false
    if (params.visitor_id && topic.visitor_id !== params.visitor_id) return false
    if (params.agent_id && topic.agent_id !== params.agent_id) return false
    if (keyword && !String(topic.title || '').toLowerCase().includes(keyword)) return false
    return true
  })
  const start = (page - 1) * pageSize
  const items = filtered.slice(start, start + pageSize).map((topic) => {
    const { messages, ...summary } = topic
    return clone(summary)
  })
  return { items, total: filtered.length, page, page_size: pageSize }
}

const handleDemoWidgetUsers = (params = {}) => {
  const keyword = String(params.keyword || '').trim().toLowerCase()
  const limit = Math.max(1, Math.min(500, Number(params.limit) || 100))
  const byUser = new Map()
  for (const topic of demoWidgetTopics) {
    if (params.website_id && topic.website_id !== params.website_id) continue
    const ext = String(topic.external_user_id || '').trim()
    const vis = String(topic.visitor_id || '').trim()
    const kind = ext ? 'ext' : (vis ? 'vis' : '')
    const userId = ext || vis
    if (!kind || !userId) continue
    if (keyword && !userId.toLowerCase().includes(keyword)) continue
    const key = `${kind}:${userId}`
    const entry = byUser.get(key) || { kind, user_id: userId, topic_count: 0, last_active_at: '' }
    entry.topic_count += 1
    if (String(topic.updated_at || '') > entry.last_active_at) entry.last_active_at = String(topic.updated_at || '')
    byUser.set(key, entry)
  }
  const items = Array.from(byUser.values())
    .sort((a, b) => (b.last_active_at > a.last_active_at ? 1 : b.last_active_at < a.last_active_at ? -1 : b.topic_count - a.topic_count))
    .slice(0, limit)
    .map(({ kind, user_id, topic_count }) => ({ kind, user_id, topic_count }))
  return { items }
}

const handleDemoWidgetTopicMessages = (topicId, params = {}) => {
  const page = Math.max(1, Number(params.page) || 1)
  const pageSize = Math.max(1, Number(params.page_size) || 200)
  const order = String(params.order || 'asc').toLowerCase() === 'desc' ? 'desc' : 'asc'
  const topic = demoWidgetTopics.find((item) => item.topic_id === topicId)
  if (!topic) return null
  const all = (topic.messages || []).map((msg) => clone({ ...msg, topic_id: topicId }))
  if (order === 'desc') all.reverse()
  const start = (page - 1) * pageSize
  return {
    topic_id: topicId,
    page,
    page_size: pageSize,
    order,
    total: all.length,
    items: all.slice(start, start + pageSize)
  }
}

const demoAgents = [
  {
    agent_id: 'agent_default',
    name: '通用数据问答',
    description: '面向 OpenDataWorks 演示数据的智能问数助手。',
    system_prompt: '你是 OpenDataWorks 演示数据助手。',
    permission_mode: 'inherit',
    allowed_tools: ['Skill', 'Read', 'Grep'],
    mcp_server_ids: [],
    skill_folders: ['dataagent-nl2sql'],
    max_turns: 0,
    env_vars: {},
    is_default: true,
    is_builtin: true
  }
]

const demoSkillDocuments = [
  {
    id: 'skill-doc-1',
    folder: 'dataagent-nl2sql',
    file_name: 'SKILL.md',
    relative_path: 'SKILL.md',
    category: 'root',
    content_type: 'markdown',
    source: 'bundled',
    enabled: true,
    editable: false,
    content: '# dataagent-nl2sql\n\n演示模式下使用前端内置数据回答样例问题。',
    current_content: '# dataagent-nl2sql\n\n演示模式下使用前端内置数据回答样例问题。\n\n## 可回答范围\n\n- 样例表结构、DDL 与预览数据\n- demo_order_detail 的上下游血缘\n- 最近订单、门店销售等演示问数场景',
    updated_at: '2026-05-22T00:00:00+08:00',
    version_count: 1,
    versions: [
      {
        id: 'skill-doc-1-v1',
        version_no: 1,
        is_current: true,
        change_source: 'demo',
        change_summary: '初始化演示 Skill',
        created_at: '2026-05-22T00:00:00+08:00'
      }
    ]
  },
  {
    id: 'skill-doc-2',
    folder: 'dataagent-nl2sql',
    file_name: 'question-routing.md',
    relative_path: 'reference/question-routing.md',
    category: 'reference',
    content_type: 'markdown',
    source: 'bundled',
    enabled: true,
    editable: false,
    content: '优先识别血缘、趋势、表结构和查询类问题。',
    current_content: '# 问题路由\n\n优先识别血缘、趋势、表结构和查询类问题；演示模式下只返回前端内置样例数据。',
    updated_at: '2026-05-22T00:00:00+08:00',
    version_count: 1,
    versions: [
      {
        id: 'skill-doc-2-v1',
        version_no: 1,
        is_current: true,
        change_source: 'demo',
        change_summary: '初始化演示路由说明',
        created_at: '2026-05-22T00:00:00+08:00'
      }
    ]
  }
]

let demoTopicSeq = 1
let demoTaskSeq = 1
const demoTopics = [
  {
    topic_id: 'demo-topic-chart',
    title: '最近 7 天工作流执行成功率趋势',
    agent_id: 'agent_default',
    message_count: 2,
    current_task_id: '',
    current_task_status: 'finished',
    last_message_preview: '成功率稳定在 96% 以上，6/23 达到峰值 99.1%',
    created_at: '2026-05-24T14:20:00+08:00',
    updated_at: '2026-05-24T14:20:32+08:00',
    messages: [
      {
        message_id: 'demo-chart-user-1',
        sender_type: 'user',
        role: 'user',
        content: '最近 7 天工作流执行成功率趋势',
        created_at: '2026-05-24T14:20:00+08:00'
      },
      {
        message_id: 'demo-chart-assistant-1',
        sender_type: 'assistant',
        role: 'assistant',
        content: '最近 7 天工作流执行成功率稳定在 96% 以上，5 月 23 日达到峰值 99.1%；5 月 20 日略低（95.8%），主要受当天批量重跑影响。整体执行质量健康。',
        status: 'finished',
        feedback: 'like',
        task_id: 'demo-task-chart',
        blocks: [
          {
            block_id: 'chart-think',
            type: 'thinking',
            status: 'success',
            text: '问题类型：趋势分析。指标为工作流执行成功率（成功实例数 / 总实例数），按天聚合，时间范围最近 7 天。命中 task_instance 的只读快路径，直接生成 SQL 并执行。'
          },
          {
            block_id: 'chart-sql',
            type: 'tool_use',
            kind: 'tool_use',
            status: 'success',
            is_error: false,
            tool_id: 'demo-tool-chart-sql',
            tool_name: 'run_sql.py',
            input: {
              sql: 'SELECT stat_day, total_cnt, success_rate FROM wf_exec_daily_stat WHERE stat_day >= DATE_SUB(CURDATE(), INTERVAL 7 DAY) ORDER BY stat_day'
            },
            output: {
              kind: 'sql_execution',
              sql: 'SELECT stat_day, total_cnt, success_rate FROM wf_exec_daily_stat WHERE stat_day >= DATE_SUB(CURDATE(), INTERVAL 7 DAY) ORDER BY stat_day',
              columns: ['stat_day', 'total_cnt', 'success_rate'],
              rows: [
                { stat_day: '2026-05-18', total_cnt: 120, success_rate: 96.2 },
                { stat_day: '2026-05-19', total_cnt: 134, success_rate: 97.1 },
                { stat_day: '2026-05-20', total_cnt: 128, success_rate: 95.8 },
                { stat_day: '2026-05-21', total_cnt: 142, success_rate: 98.0 },
                { stat_day: '2026-05-22', total_cnt: 138, success_rate: 97.6 },
                { stat_day: '2026-05-23', total_cnt: 151, success_rate: 99.1 },
                { stat_day: '2026-05-24', total_cnt: 147, success_rate: 98.4 }
              ],
              row_count: 7,
              duration_ms: 23,
              error: null
            }
          },
          {
            block_id: 'chart-spec',
            type: 'tool_use',
            kind: 'tool_use',
            status: 'success',
            is_error: false,
            tool_id: 'demo-tool-chart-spec',
            tool_name: 'build_chart_spec.py',
            output: {
              kind: 'chart_spec',
              version: 1,
              chart_type: 'line',
              title: '最近 7 天工作流执行成功率趋势',
              description: '单位：%',
              x_field: 'stat_day',
              unit: '%',
              series: [{ name: '成功率', field: 'success_rate', type: 'line' }],
              dataset: [
                { stat_day: '2026-05-18', success_rate: 96.2 },
                { stat_day: '2026-05-19', success_rate: 97.1 },
                { stat_day: '2026-05-20', success_rate: 95.8 },
                { stat_day: '2026-05-21', success_rate: 98.0 },
                { stat_day: '2026-05-22', success_rate: 97.6 },
                { stat_day: '2026-05-23', success_rate: 99.1 },
                { stat_day: '2026-05-24', success_rate: 98.4 }
              ],
              error: null
            }
          },
          {
            block_id: 'chart-main',
            type: 'main_text',
            status: 'success',
            text: '最近 7 天工作流执行成功率稳定在 96% 以上，5 月 23 日达到峰值 99.1%；5 月 20 日略低（95.8%），主要受当天批量重跑影响。整体执行质量健康。'
          }
        ],
        created_at: '2026-05-24T14:20:32+08:00'
      }
    ]
  },
  {
    topic_id: 'demo-topic-running',
    title: '最近 30 天工作流发布次数趋势',
    agent_id: 'agent_default',
    message_count: 2,
    current_task_id: 'demo-task-running',
    current_task_status: 'running',
    last_message_preview: '正在生成只读 SQL 并执行……',
    created_at: '2026-05-24T09:30:00+08:00',
    updated_at: '2026-05-24T09:31:12+08:00',
    messages: [
      {
        message_id: 'demo-running-user-1',
        sender_type: 'user',
        role: 'user',
        content: '最近 30 天工作流发布次数趋势',
        created_at: '2026-05-24T09:30:00+08:00'
      },
      {
        message_id: 'demo-running-assistant-1',
        sender_type: 'assistant',
        role: 'assistant',
        content: '',
        status: 'running',
        feedback: '',
        task_id: 'demo-task-running',
        blocks: [
          {
            block_id: 'running-think',
            type: 'thinking',
            status: 'streaming',
            text: '问题类型：趋势分析。指标为 workflow_publish_record 的发布次数，按天聚合，时间范围最近 30 天。正在生成只读 SQL 并执行……'
          },
          {
            block_id: 'running-tool',
            type: 'tool_use',
            status: 'streaming',
            tool_id: 'demo-tool-running',
            tool_name: 'run_sql',
            input: { question: '最近 30 天工作流发布次数趋势' },
            output: ''
          }
        ],
        created_at: '2026-05-24T09:31:12+08:00'
      }
    ]
  },
  {
    topic_id: 'demo-topic-error',
    title: '各数据层表数量对比',
    agent_id: 'agent_default',
    message_count: 2,
    current_task_id: 'demo-task-error',
    current_task_status: 'error',
    last_message_preview: 'SQL 执行失败：字段 layer_name 不存在',
    created_at: '2026-05-23T16:10:00+08:00',
    updated_at: '2026-05-23T16:10:48+08:00',
    messages: [
      {
        message_id: 'demo-error-user-1',
        sender_type: 'user',
        role: 'user',
        content: '各数据层表数量对比',
        created_at: '2026-05-23T16:10:00+08:00'
      },
      {
        message_id: 'demo-error-assistant-1',
        sender_type: 'assistant',
        role: 'assistant',
        content: '',
        status: 'error',
        feedback: '',
        task_id: 'demo-task-error',
        error: {
          code: 'sql_execution_error',
          message: 'SQL 执行失败：字段 layer_name 在表 dim_data_layer 中不存在，请确认口径后重试。'
        },
        blocks: [
          {
            block_id: 'error-think',
            type: 'thinking',
            status: 'success',
            text: '问题类型：分布对比。需要按数据层统计表数量，候选维度表为 dim_data_layer，事实表为 meta_table_catalog。'
          },
          {
            block_id: 'error-tool',
            type: 'tool_use',
            status: 'failed',
            is_error: true,
            tool_id: 'demo-tool-error',
            tool_name: 'run_sql',
            input: { sql: 'SELECT layer_name, COUNT(*) FROM dim_data_layer GROUP BY layer_name' },
            output: 'ERROR 1054 (42S22): Unknown column \'layer_name\' in \'field list\''
          }
        ],
        created_at: '2026-05-23T16:10:48+08:00'
      }
    ]
  },
  {
    topic_id: 'demo-topic-suspended',
    title: '有哪些失败的任务实例',
    agent_id: 'agent_default',
    message_count: 2,
    current_task_id: 'demo-task-suspended',
    current_task_status: 'suspended',
    last_message_preview: '任务已被用户取消',
    created_at: '2026-05-23T11:05:00+08:00',
    updated_at: '2026-05-23T11:05:26+08:00',
    messages: [
      {
        message_id: 'demo-suspended-user-1',
        sender_type: 'user',
        role: 'user',
        content: '有哪些失败的任务实例',
        created_at: '2026-05-23T11:05:00+08:00'
      },
      {
        message_id: 'demo-suspended-assistant-1',
        sender_type: 'assistant',
        role: 'assistant',
        content: '正在统计最近失败的任务实例……（已被用户取消）',
        status: 'suspended',
        feedback: '',
        task_id: 'demo-task-suspended',
        error: { code: 'task_cancelled', message: '任务已取消' },
        blocks: [
          {
            block_id: 'suspended-think',
            type: 'thinking',
            status: 'success',
            text: '问题类型：明细筛选。需要从 task_instance 中筛选 status = failed 的记录，按结束时间倒序返回。'
          },
          {
            block_id: 'suspended-text',
            type: 'main_text',
            status: 'streaming',
            text: '正在统计最近失败的任务实例……（已被用户取消）'
          }
        ],
        created_at: '2026-05-23T11:05:26+08:00'
      }
    ]
  },
  {
    topic_id: 'demo-topic-1',
    title: '演示问数会话',
    agent_id: 'agent_default',
    message_count: 2,
    current_task_id: '',
    current_task_status: 'finished',
    last_message_preview: 'demo_order_detail 的上下游血缘',
    created_at: '2026-05-22T10:00:00+08:00',
    updated_at: '2026-05-22T10:02:00+08:00',
    messages: [
      {
        message_id: 'demo-user-1',
        sender_type: 'user',
        role: 'user',
        content: '查看 demo_order_detail 的上下游血缘',
        created_at: '2026-05-22T10:00:00+08:00'
      },
      {
        message_id: 'demo-assistant-1',
        sender_type: 'assistant',
        role: 'assistant',
        content: 'demo_order_detail 上游来自 demo_order_event_raw 与 demo_member_profile，下游产出 demo_store_sales_daily 和 demo_order_risk_alert。',
        status: 'finished',
        feedback: '',
        blocks: [
          {
            block_id: 'main-text',
            type: 'main_text',
            status: 'success',
            text: 'demo_order_detail 上游来自 demo_order_event_raw 与 demo_member_profile，下游产出 demo_store_sales_daily 和 demo_order_risk_alert。'
          }
        ],
        created_at: '2026-05-22T10:02:00+08:00'
      }
    ]
  }
]
const demoTasks = {}

const publicTopic = (topic) => {
  const { messages, ...summary } = topic
  return {
    ...summary,
    message_count: Array.isArray(messages) ? messages.length : Number(summary.message_count || 0)
  }
}

const findDemoTopic = (topicId) => demoTopics.find((topic) => String(topic.topic_id) === String(topicId))

const demoNow = () => new Date().toISOString()

const handleDemoSettingsUpdate = (body = {}) => {
  if (Array.isArray(body.providers)) {
    body.providers.forEach((patch) => {
      const provider = demoProviderSettings.providers.find((item) => item.provider_id === patch.provider_id)
      if (!provider) return
      Object.assign(provider, {
        provider_enabled: patch.provider_enabled ?? provider.provider_enabled,
        enabled: patch.provider_enabled ?? provider.enabled,
        base_url: patch.base_url ?? provider.base_url,
        supports_partial_messages: patch.supports_partial_messages ?? provider.supports_partial_messages,
        custom_models: Array.isArray(patch.custom_models) ? patch.custom_models : provider.custom_models,
        models: Array.isArray(patch.enabled_models) ? patch.enabled_models : provider.models,
        model_detections: patch.model_detections || provider.model_detections,
        auth_token_set: true
      })
    })
  }
  if (body.provider_id) demoProviderSettings.provider_id = body.provider_id
  if (body.model) demoProviderSettings.model = body.model
  return clone(demoProviderSettings)
}

const buildStatementPreview = (statement, statementIndex) => {
  const sqlType = inferSqlType(statement)
  const blocked = sqlType !== 'SELECT' && sqlType !== 'EXPLAIN'
  return {
    statementIndex,
    sqlSnippet: abbreviateSql(statement),
    sqlType,
    riskLevel: blocked ? 'HIGH' : 'LOW',
    parseStatus: blocked ? 'PARSED' : 'SKIPPED',
    requiresConfirm: false,
    targetObject: extractTableNameFromSql(statement) || null,
    blocked,
    blockedReason: blocked ? '演示环境仅支持 SELECT 与 EXPLAIN 查询' : null
  }
}

const buildAnalyzePayload = (body) => {
  const statements = splitStatements(body.sql)
  const riskItems = statements.map((statement, index) => buildStatementPreview(statement, index + 1))
  return {
    statements: statements.map((statement, index) => ({
      statementIndex: index + 1,
      sqlSnippet: abbreviateSql(statement),
      sqlType: inferSqlType(statement)
    })),
    riskItems,
    confirmChallenges: [],
    blocked: riskItems.some((item) => item.blocked),
    blockedReason: riskItems.find((item) => item.blocked)?.blockedReason || null
  }
}

const aggregateByCity = () => {
  const map = new Map()
  tableRows.demo_order_detail.forEach((row) => {
    const current = map.get(row.city_name) || { city_name: row.city_name, total_amount: 0, total_orders: 0 }
    current.total_amount += Number(row.order_amount || 0)
    current.total_orders += 1
    map.set(row.city_name, current)
  })
  return Array.from(map.values()).sort((a, b) => b.total_amount - a.total_amount)
}

const aggregateByStore = () => {
  const map = new Map()
  tableRows.demo_order_detail.forEach((row) => {
    const current = map.get(row.store_id) || { store_id: row.store_id, order_cnt: 0, total_amount: 0 }
    current.order_cnt += 1
    current.total_amount += Number(row.order_amount || 0)
    map.set(row.store_id, current)
  })
  return Array.from(map.values()).sort((a, b) => Number(a.store_id) - Number(b.store_id))
}

// Query results of the raw event table carry a JSON payload, a long multi-line
// note, a NULL, an empty string and one cut cell, so the value viewer has
// realistic content in demo mode. Table preview and other APIs are unchanged.
const DEMO_LONG_NOTE = Array.from({ length: 12 }, (_, i) =>
  `第 ${i + 1} 条风控备注：订单金额与会员历史消费差异较大，已触发人工复核流程，请在 24 小时内完成核验并记录处理结论。`
).join('\n')

const withDemoLongFields = (tableName, payload) => {
  if (tableName !== 'demo_order_event_raw') return payload
  const rows = payload.rows.map((row, index) => ({
    ...row,
    event_payload: JSON.stringify({
      orderId: row.order_id,
      channel: index % 2 ? 'mini_program' : 'app',
      items: [{ sku: `SKU-${row.store_id}-${index + 1}`, qty: index + 1, price: row.order_amount }],
      device: { os: index % 2 ? 'iOS 19.1' : 'Android 16', ip: `10.0.${index}.12` }
    }),
    risk_note: index === 3 ? DEMO_LONG_NOTE : index === 1 ? null : index === 2 ? '' : `常规订单 ${row.order_id}`
  }))
  const columns = [...payload.columns, 'event_payload', 'risk_note']
  const typeNames = {
    order_id: 'BIGINT', member_id: 'BIGINT', store_id: 'INT', order_amount: 'DECIMAL(12,2)',
    created_at: 'DATETIME', pay_status: 'VARCHAR(32)', event_payload: 'JSON', risk_note: 'STRING'
  }
  return {
    columns,
    rows,
    columnMeta: columns.map((key) => ({ key, label: key, typeName: typeNames[key] || 'VARCHAR' })),
    truncatedCells: rows.length > 3 ? [{ row: 3, key: 'risk_note', bytes: 187802 }] : []
  }
}

const buildSelectResult = (statement, limit) => {
  const lower = String(statement).toLowerCase()
  if (lower.includes('from `opendataworks`.`demo_order_detail`') && lower.includes('group by city_name')) {
    const rows = aggregateByCity()
    return {
      columns: ['city_name', 'total_amount', 'total_orders'],
      rows: rows.slice(0, limit),
      message: '执行成功'
    }
  }
  if (lower.includes('from `opendataworks`.`demo_order_detail`') && lower.includes('group by store_id')) {
    const rows = aggregateByStore()
    return {
      columns: ['store_id', 'order_cnt', 'total_amount'],
      rows: rows.slice(0, limit),
      message: '执行成功'
    }
  }

  const tableName = extractTableNameFromSql(statement)
  const table = getTableByName(tableName)
  if (!table) {
    return {
      columns: ['message'],
      rows: [{ message: '未匹配到样例表，请从左侧样例表生成查询。' }],
      message: '已返回演示提示'
    }
  }

  return {
    ...withDemoLongFields(table.tableName, getPreviewPayload(table.tableName, limit)),
    message: '执行成功'
  }
}

const buildExecutePayload = (body) => {
  const statements = splitStatements(body.sql)
  const limit = Math.max(1, Number(body.limit) || 200)
  const executedAt = '2026-03-11T14:25:10.149'
  const resultSets = statements.map((statement, index) => {
    const sqlType = inferSqlType(statement)
    if (sqlType !== 'SELECT' && sqlType !== 'EXPLAIN') {
      return {
        index: index + 1,
        statementIndex: index + 1,
        status: 'BLOCKED',
        resultType: 'NONE',
        columns: [],
        rows: [],
        previewRowCount: 0,
        hasMore: false,
        affectedRows: null,
        message: '演示环境仅支持 SELECT 与 EXPLAIN 查询',
        sqlSnippet: abbreviateSql(statement),
        durationMs: 0
      }
    }

    const result = sqlType === 'EXPLAIN' ? {
      columns: ['执行计划（演示）'],
      rows: [{ '执行计划（演示）': 'PLAN FRAGMENT 0' }, { '执行计划（演示）': '  RESULT SINK' }, { '执行计划（演示）': '  0:OlapScanNode' }, { '执行计划（演示）': `    TABLE: ${extractTableNameFromSql(statement) || 'demo_store_sales_daily'}` }],
      message: '演示执行计划'
    } : buildSelectResult(statement, limit)
    return {
      index: index + 1,
      statementIndex: index + 1,
      status: 'SUCCESS',
      resultType: 'RESULT_SET',
      columns: result.columns,
      columnMeta: result.columnMeta || buildDemoColumnMeta(result.columns, result.rows),
      rows: result.rows,
      ...(result.columnMeta ? { columnMeta: result.columnMeta, truncatedCells: result.truncatedCells } : {}),
      previewRowCount: result.rows.length,
      hasMore: false,
      affectedRows: null,
      message: result.message,
      sqlSnippet: abbreviateSql(statement),
      durationMs: 8 + index * 4
    }
  })

  const firstResultSet = resultSets.find((item) => item.status === 'SUCCESS') || {
    columns: [],
    rows: []
  }
  const successCount = resultSets.filter((item) => item.status === 'SUCCESS').length
  const blockedCount = resultSets.filter((item) => item.status === 'BLOCKED').length
  const historyEntry = {
    id: ++queryHistorySeed,
    clusterId: Number(body.clusterId) || DEMO_CLUSTER_ID,
    clusterName: '演示 Doris 连接',
    databaseName: body.database || DEMO_DATABASE,
    sqlText: body.sql,
    previewRowCount: firstResultSet.rows.length,
    durationMs: 56,
    hasMore: 0,
    resultPreview: JSON.stringify({
      columns: firstResultSet.columns,
      rows: firstResultSet.rows
    }),
    executedBy: 'demo',
    executedAt
  }
  queryHistoryState = [historyEntry, ...queryHistoryState].slice(0, 20)

  return {
    resultSets,
    resultSetCount: resultSets.length,
    cancelled: false,
    message: `执行完成：成功 ${successCount}，阻断 ${blockedCount}，失败 0，跳过 0`,
    columns: firstResultSet.columns,
    rows: firstResultSet.rows,
    previewRowCount: firstResultSet.rows.length,
    hasMore: false,
    durationMs: 56,
    historyId: historyEntry.id,
    executedAt
  }
}

const handleWorkflowList = (params) => {
  let records = getWorkflows()
  if (params.keyword) {
    const keyword = String(params.keyword).toLowerCase()
    records = records.filter((item) => item.workflowName.toLowerCase().includes(keyword))
  }
  if (params.status) {
    records = records.filter((item) => item.status === params.status)
  }
  return toPaged(records, params.pageNum, params.pageSize)
}

const handleTaskList = (params) => {
  let records = getTasks()
  if (params.taskType) {
    records = records.filter((item) => item.taskType === params.taskType)
  }
  if (params.status) {
    records = records.filter((item) => item.status === params.status)
  }
  if (params.taskName) {
    const keyword = String(params.taskName).toLowerCase()
    records = records.filter((item) => item.taskName.toLowerCase().includes(keyword))
  }
  if (params.workflowId) {
    records = records.filter((item) => Number(item.workflowId) === Number(params.workflowId))
  }
  if (params.upstreamTaskId) {
    const upstreamId = Number(params.upstreamTaskId)
    records = records.filter((item) => {
      if (upstreamId === 1) return item.id === 2
      return false
    })
  }
  if (params.downstreamTaskId) {
    const downstreamId = Number(params.downstreamTaskId)
    records = records.filter((item) => {
      if (downstreamId === 2) return item.id === 1
      return false
    })
  }
  return toPaged(records, params.pageNum, params.pageSize)
}

const filterExecutions = (params = {}) => {
  let records = getExecutions()
  if (params.taskId) {
    records = records.filter((item) => Number(item.taskId) === Number(params.taskId))
  }
  if (params.startTime) {
    records = records.filter((item) => !item.startTime || item.startTime >= params.startTime)
  }
  if (params.endTime) {
    records = records.filter((item) => !item.startTime || item.startTime <= params.endTime)
  }
  return records
}

const handleExecutionStats = (params) => {
  const records = filterExecutions(params)
  const totalExecutions = records.length
  const successCount = records.filter((item) => item.status === 'success').length
  const failedCount = records.filter((item) => item.status === 'failed').length
  const finished = records.filter((item) => typeof item.durationSeconds === 'number')
  const avgDurationSeconds = finished.length
    ? Math.round(finished.reduce((sum, item) => sum + Number(item.durationSeconds || 0), 0) / finished.length)
    : 0
  return {
    totalExecutions,
    successCount,
    failedCount,
    failureRate: totalExecutions ? Number(((failedCount / totalExecutions) * 100).toFixed(2)) : 0,
    successRate: totalExecutions ? Number(((successCount / totalExecutions) * 100).toFixed(2)) : 0,
    avgDurationSeconds,
    trend: [
      { statDate: '2026-03-10', totalCount: 2, successCount: 2, failedCount: 0 },
      { statDate: '2026-03-11', totalCount: 4, successCount: 2, failedCount: 1 }
    ]
  }
}

const getDemoWorkflowExecutions = () => getExecutions().map((execution) => {
  const workflow = getWorkflows().find((item) => item.workflowName === execution.workflowName)
  const triggerType = execution.commandType === 'COMPLEMENT_DATA'
    ? 'backfill'
    : execution.triggerType
  return {
    workflowId: workflow?.id || null,
    workflowName: execution.workflowName,
    workflowCode: workflow?.workflowCode || null,
    instanceId: 900000 + Number(execution.id),
    localExecutionLogId: execution.id,
    status: execution.status,
    dolphinState: execution.status?.toUpperCase(),
    commandType: execution.commandType,
    triggerType,
    source: triggerType === 'manual' || triggerType === 'backfill' ? 'platform' : 'dolphin',
    executionSource: 'dolphin',
    scheduleTime: execution.scheduleTime || execution.startTime,
    startTime: execution.startTime,
    endTime: execution.endTime,
    durationSeconds: execution.durationSeconds,
    errorMessage: execution.errorMessage,
    expandable: true,
    // 演示模式没有配置 Dolphin WebUI 地址，实例ID 自然降级为纯文本。
    dolphinInstanceUrl: null
  }
})

const handleWorkflowExecutionList = (params = {}) => {
  let records = getDemoWorkflowExecutions()
  if (params.workflowId) {
    records = records.filter((item) => Number(item.workflowId) === Number(params.workflowId))
  }
  if (params.status) {
    records = records.filter((item) => item.status === params.status)
  }
  const page = toPaged(records, params.pageNum, params.pageSize)
  const successCount = records.filter((item) => item.status === 'success').length
  const failedCount = records.filter((item) => item.status === 'failed').length
  const durations = records
    .map((item) => item.durationSeconds)
    .filter((duration) => typeof duration === 'number')
  return {
    ...page,
    pageNum: Math.max(1, Number(params.pageNum) || 1),
    pageSize: Math.max(1, Number(params.pageSize) || 10),
    statistics: {
      totalExecutions: records.length,
      successCount,
      failedCount,
      runningCount: records.filter((item) => item.status === 'running').length,
      successRate: records.length ? Number(((successCount / records.length) * 100).toFixed(2)) : 0,
      failureRate: records.length ? Number(((failedCount / records.length) * 100).toFixed(2)) : 0,
      avgDurationSeconds: durations.length
        ? Math.round(durations.reduce((sum, duration) => sum + duration, 0) / durations.length)
        : 0
    }
  }
}

const handleWorkflowExecutionTasks = (pathname) => {
  const parts = pathname.split('/')
  const workflowId = Number(parts[4])
  const instanceId = Number(parts[6])
  const parent = getDemoWorkflowExecutions().find((item) => item.instanceId === instanceId)
  return getTasks()
    .filter((task) => Number(task.workflowId) === workflowId)
    .map((task, index) => ({
      platformTaskId: task.id,
      dolphinTaskCode: task.dolphinTaskCode || null,
      taskInstanceId: instanceId * 10 + index + 1,
      taskName: task.taskName,
      taskType: task.dolphinNodeType,
      status: parent?.status || task.executionStatus?.status || 'success',
      dolphinState: (parent?.status || 'success').toUpperCase(),
      host: parent?.source === 'platform' ? 'demo-worker-01' : 'demo-worker-02',
      retryTimes: parent?.status === 'failed' ? 1 : 0,
      executorName: 'readme',
      startTime: parent?.startTime || null,
      endTime: parent?.endTime || null,
      durationSeconds: parent?.durationSeconds || null
    }))
}

const toDashboardDate = (value) => {
  if (!value) return null
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? null : date
}

const daysSince = (value) => {
  const target = toDashboardDate(value)
  if (!target) return 999
  const now = new Date('2026-03-11T23:59:59')
  return Math.max(0, Math.floor((now.getTime() - target.getTime()) / (24 * 60 * 60 * 1000)))
}

const handleDashboardStatistics = (params = {}) => {
  const clusterId = params.clusterId ? Number(params.clusterId) : null
  const tables = getTables().filter((item) => !clusterId || item.clusterId === clusterId)
  const tasks = getTasks()
  const executions = filterExecutions({})

  const hotTables = tables
    .map((item) => {
      const stats = accessStatsMap[item.id] || {}
      return {
        dbName: item.dbName,
        tableName: item.tableName,
        accessCount: Number(stats.accessCount30d || stats.totalAccessCount || stats.recentAccessCount || 0),
        lastAccessTime: stats.lastAccessTime || null
      }
    })
    .sort((left, right) => right.accessCount - left.accessCount || String(left.tableName).localeCompare(String(right.tableName)))
    .slice(0, 5)

  const longUnusedTables = tables
    .map((item) => {
      const stats = accessStatsMap[item.id] || {}
      const lastAccessTime = stats.lastAccessTime || null
      return {
        dbName: item.dbName,
        tableName: item.tableName,
        lastAccessTime,
        daysSinceLastAccess: lastAccessTime ? daysSince(lastAccessTime) : 120
      }
    })
    .sort((left, right) => right.daysSinceLastAccess - left.daysSinceLastAccess || String(left.tableName).localeCompare(String(right.tableName)))
    .slice(0, 5)

  const totalExecutions = executions.length
  const successExecutions = executions.filter((item) => item.status === 'success').length
  const failedExecutions = executions.filter((item) => item.status === 'failed').length
  const runningExecutions = executions.filter((item) => item.status === 'running').length
  const todayExecutions = executions.filter((item) => String(item.startTime || '').startsWith('2026-03-11')).length
  const todaySuccessExecutions = executions.filter((item) => item.status === 'success' && String(item.startTime || '').startsWith('2026-03-11')).length
  const todayFailedExecutions = executions.filter((item) => item.status === 'failed' && String(item.startTime || '').startsWith('2026-03-11')).length

  return {
    sources: [buildDemoCluster()],
    totalTables: tables.length,
    totalDomains: dataDomainOptions.length,
    tableAccessNote: '演示环境展示样例访问统计数据。',
    hotTables,
    hotWindowDays: 30,
    longUnusedTables,
    coldWindowDays: 90,
    totalTasks: tasks.length,
    totalExecutions,
    runningExecutions,
    successExecutions,
    executionSuccessRate: totalExecutions ? Number(((successExecutions / totalExecutions) * 100).toFixed(2)) : 0,
    failedExecutions,
    todayExecutions,
    todaySuccessExecutions,
    todayFailedExecutions
  }
}
const handleTablesByDatabase = (params) => {
  let records = getTables()
  if (params.database) {
    records = records.filter((item) => item.dbName === params.database)
  }
  records.sort((a, b) => String(a.tableName).localeCompare(String(b.tableName)))
  if (params.sortField && params.sortField !== 'tableName') {
    const direction = params.sortOrder === 'desc' ? -1 : 1
    records.sort((a, b) => {
      const left = a[params.sortField] ?? ''
      const right = b[params.sortField] ?? ''
      if (left === right) return 0
      return left > right ? direction : -direction
    })
  }
  return records
}

const handleTableList = (params = {}) => {
  let records = getTables()
  const keyword = String(params.keyword || params.tableName || '').trim().toLowerCase()
  if (params.clusterId) {
    records = records.filter((item) => Number(item.clusterId) === Number(params.clusterId))
  }
  if (params.database || params.dbName) {
    const database = params.database || params.dbName
    records = records.filter((item) => item.dbName === database)
  }
  if (params.layer) {
    records = records.filter((item) => item.layer === params.layer)
  }
  if (params.businessDomain) {
    records = records.filter((item) => item.businessDomain === params.businessDomain)
  }
  if (params.dataDomain) {
    records = records.filter((item) => item.dataDomain === params.dataDomain)
  }
  if (keyword) {
    records = records.filter((item) => {
      return [item.tableName, item.tableComment, item.owner, item.layer]
        .some((value) => String(value || '').toLowerCase().includes(keyword))
    })
  }
  return {
    ...toPaged(records, params.pageNum || params.current || params.page, params.pageSize || params.size),
    size: Math.max(1, Number(params.pageSize || params.size) || 10),
    current: Math.max(1, Number(params.pageNum || params.current || params.page) || 1),
    pages: Math.ceil(records.length / Math.max(1, Number(params.pageSize || params.size) || 10))
  }
}

const handleTableOptions = (params) => {
  const keyword = String(params.keyword || '').trim().toLowerCase()
  let records = getTables()
  if (params.clusterId) {
    records = records.filter((item) => Number(item.clusterId) === Number(params.clusterId))
  }
  if (params.dbName) {
    records = records.filter((item) => item.dbName === params.dbName)
  }
  if (keyword) {
    records = records.filter((item) => {
      return [item.tableName, item.tableComment, item.layer]
        .some((value) => String(value || '').toLowerCase().includes(keyword))
    })
  }
  const limit = Math.max(1, Number(params.limit) || 20)
  return records.slice(0, limit)
}

const getLatestTableStatistics = (tableId) => {
  const table = getTableById(tableId)
  const history = statisticsHistoryMap[Number(tableId)] || []
  const latest = history[history.length - 1] || {}
  return {
    tableId: Number(tableId),
    clusterId: table?.clusterId || DEMO_CLUSTER_ID,
    databaseName: table?.dbName || DEMO_DATABASE,
    tableName: table?.tableName || '',
    rowCount: Number(latest.rowCount ?? table?.rowCount ?? 0),
    dataSize: Number(latest.dataSize ?? table?.storageSize ?? 0),
    statisticsTime: latest.statisticsTime || table?.updatedAt || '2026-03-11T00:00:00',
    createdAt: latest.statisticsTime || table?.updatedAt || '2026-03-11T00:00:00',
    updatedAt: latest.statisticsTime || table?.updatedAt || '2026-03-11T00:00:00'
  }
}

const handleDatabaseStatistics = (database, params = {}) => {
  const tables = getTables().filter((item) => {
    if (database && item.dbName !== database) return false
    if (params.clusterId && Number(item.clusterId) !== Number(params.clusterId)) return false
    return true
  })
  const totalRows = tables.reduce((sum, item) => sum + Number(item.rowCount || 0), 0)
  const totalDataSize = tables.reduce((sum, item) => sum + Number(item.storageSize || 0), 0)
  return {
    database,
    clusterId: params.clusterId ? Number(params.clusterId) : DEMO_CLUSTER_ID,
    tableCount: tables.length,
    rowCount: totalRows,
    totalRows,
    dataSize: totalDataSize,
    totalDataSize,
    statisticsTime: '2026-03-11T00:00:00',
    tables: tables.map((item) => getLatestTableStatistics(item.id))
  }
}

const buildDemoDdl = (body = {}) => {
  const tableName = String(body.tableName || body.customIdentifier || 'demo_new_table').trim() || 'demo_new_table'
  const columns = Array.isArray(body.columns) && body.columns.length
    ? body.columns
    : [
        { columnName: 'id', dataType: 'BIGINT', nullable: false, comment: '主键 ID' },
        { columnName: 'biz_date', dataType: 'DATE', nullable: true, comment: '业务日期' }
      ]
  const columnLines = columns.map((column) => {
    const name = column.columnName || column.fieldName || 'col'
    const type = column.dataType || column.fieldType || 'VARCHAR(255)'
    const nullable = column.nullable === false ? ' NOT NULL' : ''
    const comment = column.comment || column.fieldComment
    return `  \`${name}\` ${type}${nullable}${comment ? ` COMMENT '${comment}'` : ''}`
  })
  return `CREATE TABLE \`${tableName}\` (\n${columnLines.join(',\n')}\n) ENGINE=OLAP\nDUPLICATE KEY(\`${columns[0]?.columnName || 'id'}\`)\nCOMMENT '${body.tableComment || '演示建表预览'}';`
}

const buildDemoTableName = (body = {}) => {
  const layer = String(body.layer || 'dwd').toLowerCase()
  const business = String(body.businessDomain || 'demo').toLowerCase()
  const domain = String(body.dataDomain || 'data').toLowerCase()
  const identifier = String(body.customIdentifier || body.topic || 'sample')
    .toLowerCase()
    .replace(/[^a-z0-9_]+/g, '_')
    .replace(/^_+|_+$/g, '') || 'sample'
  const updateType = String(body.updateType || 'di').toLowerCase()
  return `${layer}_${business}_${domain}_${identifier}_${updateType}`
}

const handleQueryHistory = (params) => {
  let records = clone(queryHistoryState)
  if (params.clusterId) {
    records = records.filter((item) => Number(item.clusterId) === Number(params.clusterId))
  }
  if (params.databaseName) {
    records = records.filter((item) => item.databaseName === params.databaseName)
  }
  return {
    ...toPaged(records, params.pageNum, params.pageSize),
    size: Math.max(1, Number(params.pageSize) || 20),
    current: Math.max(1, Number(params.pageNum) || 1),
    pages: Math.ceil(records.length / Math.max(1, Number(params.pageSize) || 20))
  }
}

export const demoAdapter = async (config) => {
  if (config.signal?.aborted) {
    return createCanceledResponse(config)
  }

  const { method, pathname, params, body } = parseRequestUrl(config)

  if (method === 'get' && pathname === '/auth/options') {
    return createResponse(config, {
      localLogin: true,
      oauth: []
    })
  }

  if (method === 'get' && pathname === '/v1/tasks/config/dolphin-webui') {
    return createResponse(config, { webuiUrl: '' })
  }

  if (method === 'get' && pathname === '/v1/settings/agent') {
    return createResponse(config, {
      metadataAgentId: 'agent_default',
      queryAgentId: 'agent_default',
      widgetSiteId: 'opendataworks-portal'
    })
  }

  if (method === 'get' && pathname === '/v1/dashboard/statistics') {
    return createResponse(config, handleDashboardStatistics(params))
  }
  if (method === 'get' && pathname === '/v1/portal/overview/data') {
    const base = handleDashboardStatistics({})
    const tables = getTables()
    const layerCounts = ['ODS', 'DWD', 'DIM', 'DWS', 'ADS', '未分层'].map((name) => ({
      name,
      count: tables.filter((t) => (t.layer || '未分层') === name).length
    }))
    const bizMap = new Map()
    tables.forEach((t) => {
      const key = t.businessDomain || '未归类'
      bizMap.set(key, (bizMap.get(key) || 0) + 1)
    })
    const now = '2026-03-11T16:00:00'
    const totalBytes = tables.reduce((s, t) => s + Number(t.storageSize || 0), 0)
    const totalRows = tables.reduce((s, t) => s + Number(t.rowCount || 0), 0)
    return createResponse(config, {
      asOf: now,
      assetAsOfNote: '截至本次查询',
      sourceCount: base.sources.length,
      totalTables: tables.length,
      totalDomains: new Set(tables.map((t) => t.dataDomain).filter(Boolean)).size,
      layerDistribution: layerCounts,
      businessDomainDistribution: [...bizMap.entries()].map(([name, count]) => ({ name, count })),
      hotWindowDays: 30,
      coldWindowDays: 90,
      hotTables: base.hotTables.map((item, idx) => ({ ...item, tableId: String(idx + 1), spaceId: '1' })),
      longUnusedTables: base.longUnusedTables.map((item, idx) => ({ ...item, tableId: String(idx + 1), spaceId: '1' })),
      dorisAuditEnabled: true,
      tableAccessSyncStatus: 'READY',
      tableAccessCoverageComplete: true,
      tableAccessLastSyncedAt: now,
      tableAccessNote: base.tableAccessNote,
      storage: {
        totalBytes,
        totalRows,
        topTables: tables.slice(0, 10).map((t) => ({
          tableId: String(t.id), spaceId: '1', dbName: t.dbName, tableName: t.tableName,
          layer: t.layer, storageSize: Number(t.storageSize || 0), rowCount: Number(t.rowCount || 0)
        })),
        asOf: now
      },
      storageTrend: {
        windowDays: 30,
        points: [
          { date: '2026-03-09', totalBytes: Math.round(totalBytes * 0.92) },
          { date: '2026-03-10', totalBytes: Math.round(totalBytes * 0.96) },
          { date: '2026-03-11', totalBytes }
        ],
        asOf: now
      },
      completeness: {
        totalTables: tables.length,
        withCommentRate: tables.length ? Math.round((tables.filter((t) => t.tableComment).length / tables.length) * 100) : 0,
        withOwnerRate: tables.length ? Math.round((tables.filter((t) => t.owner).length / tables.length) * 100) : 0,
        withLayerRate: tables.length ? Math.round((tables.filter((t) => t.layer).length / tables.length) * 100) : 0,
        leastCompleteTables: [],
        asOf: now
      }
    })
  }
  if (method === 'get' && pathname === '/v1/portal/overview/ops') {
    const runs = getDemoWorkflowExecutions()
    const success = runs.filter((r) => r.status === 'success').length
    const failed = runs.filter((r) => r.status === 'failed').length
    const running = runs.filter((r) => r.status === 'running').length
    const rate = runs.length ? Number(((success / runs.length) * 100).toFixed(2)) : 0
    return createResponse(config, {
      scope: params.scope === 'all' ? 'all' : 'current',
      spaceId: params.scope === 'all' ? null : '1',
      updatedAt: '2026-03-11T16:00:00',
      lastSyncedAt: '2026-03-11T15:55:00',
      coverageStart: '2026-03-01T00:00:00',
      unlinkedLocalLogCount: 0,
      hasRunData: runs.length > 0,
      todayFrom: '2026-03-11T00:00:00',
      todayTo: '2026-03-12T00:00:00',
      recent7dFrom: '2026-03-05T00:00:00',
      recent7dTo: '2026-03-12T00:00:00',
      totalTasks: getTasks().length,
      tasksBySpace: [{ spaceId: '1', spaceName: '演示空间', count: getTasks().length }],
      totalExecutions: runs.length,
      runningExecutions: running,
      successExecutions: success,
      failedExecutions: failed,
      killedExecutions: 0,
      executionSuccessRate: rate,
      todayExecutions: runs.length,
      todaySuccessExecutions: success,
      todayFailedExecutions: failed,
      todayRunningExecutions: running,
      todayKilledExecutions: 0,
      todaySuccessRate: rate,
      recent7dExecutions: runs.length,
      recent7dSuccessExecutions: success,
      recent7dFailedExecutions: failed,
      recent7dRunningExecutions: running,
      recent7dKilledExecutions: 0,
      recent7dSuccessRate: rate,
      completionTrend: Array.from({ length: 24 }, (_, hour) => ({
        hour,
        todayCompleted: hour <= 16 ? Math.min(runs.length, Math.floor((hour / 16) * runs.length)) : null,
        avg7dCompleted: Number(((hour / 23) * runs.length).toFixed(1))
      })),
      slowestRuns: runs
        .filter((r) => r.durationSeconds)
        .sort((a, b) => (b.durationSeconds || 0) - (a.durationSeconds || 0))
        .slice(0, 10)
        .map((r, idx) => ({
          runId: String(r.instanceId || idx + 1), spaceId: '1', spaceName: '演示空间',
          workflowId: String(r.workflowId), workflowName: r.workflowName,
          durationMs: (r.durationSeconds || 0) * 1000, durationSeconds: r.durationSeconds,
          startTime: r.startTime
        })),
      topFailedWorkflows: runs
        .filter((r) => r.status === 'failed')
        .slice(0, 5)
        .map((r) => ({
          workflowId: String(r.workflowId), workflowName: r.workflowName, spaceId: '1', spaceName: '演示空间',
          failedCount: 1
        }))
    })
  }
  if (method === 'get' && pathname === '/v1/portal/overview/platform') {
    const now = '2026-03-11T16:00:00'
    return createResponse(config, {
      asOf: now,
      compute: { state: 'OK', asOf: now, totalCount: 1, okCount: 1, failedCount: 0, untestedCount: 0 },
      metadata: { state: 'OK', asOf: now, totalCount: 1, okCount: 1, failedCount: 0, untestedCount: 0 },
      scheduler: { state: 'OK', asOf: now, totalCount: 1, okCount: 1, failedCount: 0, untestedCount: 0 },
      backup: { state: 'CONFIGURED', asOf: now, configuredCount: 1, enabledCount: 1, primaryClusterId: '1' }
    })
  }
  if (method === 'get' && pathname === '/v1/portal/search') {
    const kw = String(params.q || '').trim().toLowerCase()
    const tables = kw
      ? getTables().filter((t) =>
          `${t.dbName}.${t.tableName} ${t.tableComment || ''}`.toLowerCase().includes(kw)
        ).map((t) => ({
          ref: { type: 'TABLE', id: String(t.id), spaceId: '1' },
          name: t.tableName,
          comment: t.tableComment || '',
          spaceName: '演示空间',
          favorite: false,
          db: t.dbName,
          layer: t.layer || '',
          businessDomain: t.businessDomain || '',
          dataDomain: t.dataDomain || '',
          owner: t.owner || '',
          spaces: [{
            ref: { type: 'TABLE', id: String(t.id), spaceId: '1' },
            spaceId: '1', spaceName: '演示空间', sourceId: '1', sourceName: '演示数据源',
            clusterId: String(t.clusterId || 1), favorite: false, hitTypes: ['TABLE_NAME'], matchedFields: []
          }]
        }))
      : []
    const workflows = kw
      ? getWorkflows().filter((w) => String(w.workflowName || '').toLowerCase().includes(kw)).map((w) => ({
          ref: { type: 'WORKFLOW', id: String(w.id), spaceId: '1' },
          name: w.workflowName,
          comment: w.description || '',
          spaceName: '演示空间',
          favorite: false,
          owner: '演示用户'
        }))
      : []
    const tasks = kw
      ? getTasks().filter((t) => String(t.taskName || '').toLowerCase().includes(kw)).map((t) => ({
          ref: { type: 'TASK', id: String(t.id), spaceId: '1' },
          name: t.taskName,
          comment: t.taskDesc || '',
          spaceName: '演示空间',
          favorite: false
        }))
      : []
    const counts = { all: tables.length + workflows.length + tasks.length, table: tables.length, workflow: workflows.length, task: tasks.length }
    const type = params.type || 'all'
    const allItems = type === 'table' ? tables : type === 'workflow' ? workflows : type === 'task' ? tasks : [...tables, ...workflows, ...tasks]
    return createResponse(config, {
      items: params.mode === 'suggest' ? allItems.slice(0, 9) : allItems,
      counts,
      total: allItems.length,
      page: Number(params.page || 1),
      size: Number(params.size || 20),
      facets: { sources: [{ id: '1', name: '演示数据源', spaceId: '1', spaceName: '演示空间' }], layers: ['ODS', 'DWD', 'DWS', 'ADS'], owners: [] }
    })
  }
  if (method === 'get' && pathname === '/v1/portal/catalog/tree') {
    const tables = getTables()
    const layerMap = new Map()
    tables.forEach((t) => { const l = t.layer || '未分层'; layerMap.set(l, (layerMap.get(l) || 0) + 1) })
    const domMap = new Map()
    tables.forEach((t) => { const d = t.businessDomain || '未归类'; domMap.set(d, (domMap.get(d) || 0) + 1) })
    return createResponse(config, {
      totalTables: tables.length,
      sources: [{ key: 'source:1', label: '演示数据源', count: tables.length, spaceId: '1', sourceId: '1', children: [] }],
      layers: [...layerMap.entries()].map(([label, count]) => ({ key: `layer:${label}`, label, count, children: [] })),
      domains: [...domMap.entries()].map(([label, count]) => ({ key: `bdom:${label}`, label, count, children: [] }))
    })
  }
  if (method === 'get' && pathname === '/v1/portal/catalog/tables') {
    const tables = getTables().map((t) => ({
      ref: { type: 'TABLE', id: String(t.id), spaceId: '1' },
      name: t.tableName, comment: t.tableComment || '', spaceName: '演示空间', favorite: false,
      db: t.dbName, layer: t.layer || '', businessDomain: t.businessDomain || '', dataDomain: t.dataDomain || '', owner: t.owner || '',
      spaces: [{ ref: { type: 'TABLE', id: String(t.id), spaceId: '1' }, spaceId: '1', spaceName: '演示空间', sourceId: '1', sourceName: '演示数据源', clusterId: String(t.clusterId || 1), favorite: false, hitTypes: [], matchedFields: [] }]
    }))
    return createResponse(config, {
      items: tables, total: tables.length, page: 1, size: 20,
      facets: { sources: [{ id: '1', name: '演示数据源', spaceId: '1', spaceName: '演示空间' }], layers: ['ODS', 'DWD', 'DWS', 'ADS'], owners: [] }
    })
  }
  if (method === 'get' && pathname === '/v1/portal/me/objects') {
    const tables = getTables().slice(0, 3).map((t) => ({
      ref: { type: 'TABLE', id: String(t.id), spaceId: '1' },
      name: t.tableName, db: t.dbName, spaceName: '演示空间', time: '2026-03-11T15:30:00', favorite: params.kind === 'favorite', sub: '数据表'
    }))
    return createResponse(config, tables)
  }
  if (method === 'get' && pathname === '/v1/portal/me/objects/state') {
    return createResponse(config, { ref: { type: params.type, id: params.id, spaceId: params.spaceId }, favorite: false })
  }
  if ((method === 'post' && pathname === '/v1/portal/me/visits') || (method === 'put' && pathname === '/v1/portal/me/favorite')) {
    return createResponse(config, { favorite: false })
  }
  if (method === 'get' && pathname === '/v1/portal/notifications') {
    return createResponse(config, { items: [], total: 0, unreadCount: 0, page: 1, size: 5 })
  }
  if (method === 'get' && pathname === '/v1/portal/me/pending') {
    return createResponse(config, { items: [], total: 0, bySpace: {}, page: 1, size: 5 })
  }
  if (method === 'get' && pathname === '/v1/portal/runs') {
    let base = getDemoWorkflowExecutions().map((r) => ({
      ...r,
      id: r.instanceId ? String(r.instanceId) : null,
      ref: r.instanceId ? { type: 'RUN', id: String(r.instanceId), spaceId: '1' } : null,
      spaceId: '1',
      spaceName: '演示空间',
      workflowId: String(r.workflowId),
      ownerId: '1',
      ownerName: '演示用户',
      canOperate: false,
      submitFailed: !r.instanceId
    }))
    if (params.workflowId) base = base.filter((r) => Number(r.workflowId) === Number(params.workflowId))
    if (params.runId) base = base.filter((r) => String(r.id) === String(params.runId))
    const counts = {
      all: base.length,
      success: base.filter((r) => r.status === 'success').length,
      failed: base.filter((r) => r.status === 'failed').length,
      running: base.filter((r) => r.status === 'running').length,
      killed: base.filter((r) => r.status === 'killed').length,
      paused: 0,
      pending: 0
    }
    const filtered = params.status && params.status !== 'all'
      ? base.filter((r) => r.status === params.status)
      : base
    const paged = toPaged(filtered, params.page || 1, params.size || 20)
    return createResponse(config, {
      records: paged.records,
      counts,
      total: paged.total,
      page: Number(params.page || 1),
      size: Number(params.size || 20),
      updatedAt: '2026-03-11T16:00:00',
      coverageStart: '2026-03-01T00:00:00',
      unlinkedLocalLogCount: 0,
      workflowOptions: getWorkflows().map((w) => ({ id: String(w.id), name: w.workflowName, spaceId: '1', spaceName: '演示空间' })),
      ownerOptions: [{ id: '1', displayName: '演示用户' }]
    })
  }
  if (method === 'get' && pathname === '/v1/workflows') {
    return createResponse(config, handleWorkflowList(params))
  }

  if (method === 'get' && pathname === '/v1/tasks') {
    return createResponse(config, handleTaskList(params))
  }

  if (method === 'get' && pathname === '/v1/executions/statistics') {
    return createResponse(config, handleExecutionStats(params))
  }

  if (method === 'get' && pathname === '/v1/executions/workflow-instances') {
    return createResponse(config, handleWorkflowExecutionList(params))
  }

  if (method === 'get' && pathname.match(/^\/v1\/executions\/workflows\/\d+\/instances\/\d+\/tasks$/)) {
    return createResponse(config, handleWorkflowExecutionTasks(pathname))
  }

  if (method === 'get' && pathname === '/v1/executions/history') {
    return createResponse(config, toPaged(filterExecutions(params), params.pageNum, params.pageSize))
  }

  if (method === 'get' && pathname === '/v1/executions/running') {
    return createResponse(config, filterExecutions({}).filter((item) => item.status === 'running'))
  }

  if (method === 'get' && pathname === '/v1/executions/failed') {
    const limit = Math.max(1, Number(params.limit) || 50)
    return createResponse(config, filterExecutions({}).filter((item) => item.status === 'failed').slice(0, limit))
  }

  if (method === 'post' && pathname.match(/^\/v1\/executions\/\d+\/sync$/)) {
    return createResponse(config, true)
  }

  if (method === 'get' && pathname.match(/^\/v1\/executions\/\d+$/)) {
    const executionId = Number(pathname.split('/').pop())
    const execution = getExecutions().find((item) => item.id === executionId)
    return execution
      ? createResponse(config, execution)
      : createRejectedResponse(config, '执行记录不存在', 404)
  }

  if (method === 'get' && pathname === '/v1/datasource-types') {
    return createResponse(config, [clone(dorisTypeDefinition)])
  }

  if (method === 'get' && pathname === '/v1/doris-clusters') {
    return createResponse(config, [buildDemoCluster()])
  }

  if (method === 'get' && pathname.match(/^\/v1\/doris-clusters\/\d+$/)) {
    const clusterId = Number(pathname.split('/').pop())
    return clusterId === DEMO_CLUSTER_ID
      ? createResponse(config, buildDemoCluster())
      : createRejectedResponse(config, '数据源不存在', 404)
  }

  if (method === 'get' && pathname.match(/^\/v1\/doris-clusters\/\d+\/default-query$/)) {
    const clusterId = Number(pathname.split('/')[3])
    if (clusterId !== DEMO_CLUSTER_ID) {
      return createRejectedResponse(config, '数据源不存在', 404)
    }
    const database = String(params.database || '').trim()
    const tableName = String(params.tableName || '').trim()
    if (!database || !tableName) {
      return createRejectedResponse(config, '请提供数据库与表名', 400)
    }
    return createResponse(config, `SELECT *\nFROM ${quoteIdentifier(database)}.${quoteIdentifier(tableName)}\nLIMIT 200;`)
  }

  if (method === 'post' && pathname.match(/^\/v1\/doris-clusters\/\d+\/test$/)) {
    return createResponse(config, true)
  }

  if (method === 'get' && pathname.match(/^\/v1\/doris-clusters\/\d+\/sync-history$/)) {
    return createResponse(config, {
      ...toPaged([
        {
          id: 'sync-demo-1',
          runId: 'sync-demo-1',
          clusterId: DEMO_CLUSTER_ID,
          status: 'SUCCESS',
          syncType: 'FULL',
          databaseName: DEMO_DATABASE,
          tableCount: getTables().length,
          startedAt: '2026-03-11T04:50:00',
          finishedAt: '2026-03-11T04:51:14',
          message: '演示元数据已同步'
        }
      ], params.pageNum, params.pageSize),
      current: Math.max(1, Number(params.pageNum) || 1),
      size: Math.max(1, Number(params.pageSize) || 10),
      pages: 1
    })
  }

  if (method === 'get' && pathname.match(/^\/v1\/doris-clusters\/\d+\/sync-history\/[^/]+$/)) {
    return createResponse(config, {
      id: 'sync-demo-1',
      runId: decodeURIComponent(pathname.split('/').pop()),
      clusterId: DEMO_CLUSTER_ID,
      status: 'SUCCESS',
      details: getTables().map((table) => ({
        databaseName: table.dbName,
        tableName: table.tableName,
        status: 'SYNCED',
        message: '演示表已同步'
      }))
    })
  }

  if (method === 'get' && pathname.match(/^\/v1\/doris-clusters\/\d+\/schema-object-counts$/)) {
    return createResponse(config, [
      {
        schemaName: DEMO_DATABASE,
        tableCount: 5,
        viewCount: 0,
        totalCount: 5
      }
    ])
  }

  if (method === 'get' && pathname.match(/^\/v1\/doris-clusters\/\d+\/schema-objects$/)) {
    const keyword = String(params.keyword || '').trim().toLowerCase()
    const limit = Math.max(1, Math.min(Number(params.limit) || 50, 200))
    const objects = getTables()
      .filter((item) => {
        if (!keyword) return true
        return (
          String(item.tableName || '').toLowerCase().includes(keyword) ||
          String(item.tableComment || '').toLowerCase().includes(keyword)
        )
      })
      .slice(0, limit)
      .map((item) => ({
        schemaName: item.dbName || DEMO_DATABASE,
        tableName: item.tableName,
        tableType: item.tableType || 'BASE TABLE',
        tableComment: item.tableComment || ''
      }))
    return createResponse(config, objects)
  }

  if (method === 'get' && pathname.match(/^\/v1\/doris-clusters\/\d+\/databases$/)) {
    return createResponse(config, [DEMO_DATABASE])
  }

  if (method === 'get' && pathname.match(/^\/v1\/doris-clusters\/\d+\/databases\/[^/]+\/tables$/)) {
    const tables = getTables().map((item) => ({
      tableType: item.tableType,
      createTime: item.dorisCreateTime,
      dataLength: item.storageSize,
      tableComment: item.tableComment,
      updateTime: item.dorisUpdateTime,
      tableName: item.tableName,
      tableRows: item.rowCount
    }))
    return createResponse(config, tables)
  }

  if (method === 'get' && pathname.match(/^\/v1\/doris-clusters\/\d+\/databases\/[^/]+\/tables\/[^/]+\/columns$/)) {
    const match = pathname.match(/^\/v1\/doris-clusters\/\d+\/databases\/([^/]+)\/tables\/([^/]+)\/columns$/)
    const database = decodeURIComponent(match?.[1] || '')
    const tableName = decodeURIComponent(match?.[2] || '')
    const table = getTableByName(tableName)
    if (!table || String(table.dbName || DEMO_DATABASE) !== database) {
      return createRejectedResponse(config, '表不存在', 404)
    }
    const columns = getTableFields(table.id).map((field) => ({
      columnName: field.fieldName,
      dataType: field.fieldType,
      isNullable: field.isNullable,
      defaultValue: field.defaultValue,
      columnComment: field.fieldComment,
      ordinalPosition: field.fieldOrder,
      columnKey: field.isPrimary ? 'PRI' : '',
      isPrimary: field.isPrimary
    }))
    return createResponse(config, columns)
  }

  if (method === 'get' && pathname === '/v1/business-domains') {
    return createResponse(config, clone(businessDomainOptions))
  }

  if (method === 'get' && pathname === '/v1/data-domains') {
    const filtered = params.businessDomain
      ? dataDomainOptions.filter((item) => item.businessDomain === params.businessDomain)
      : dataDomainOptions
    return createResponse(config, filtered)
  }

  if (method === 'get' && pathname === '/v1/tables/databases') {
    return createResponse(config, [DEMO_DATABASE])
  }

  if (method === 'get' && pathname === '/v1/tables') {
    return createResponse(config, handleTableList(params))
  }

  if (method === 'get' && pathname === '/v1/tables/all') {
    return createResponse(config, getTables())
  }

  if (method === 'get' && pathname === '/v1/tables/by-database') {
    return createResponse(config, handleTablesByDatabase(params))
  }

  if (method === 'get' && pathname === '/v1/tables/options') {
    return createResponse(config, handleTableOptions(params))
  }

  if (method === 'get' && /^\/v1\/tables\/\d+\/quality-(rules(?:\/producers)?|summary)$/.test(pathname)) {
    const id = Number(pathname.split('/')[3])
    const table = getTableById(id)
    if (!table) return createRejectedResponse(config, '表不存在', 404)
    const latest = { id: 1, ruleType: 'FRESHNESS', strength: 'WEAK', status: 'PASS',
      actualValue: '1800', createdAt: '2026-03-11T10:30:00', trigger: 'AFTER_RUN' }
    if (pathname.endsWith('/producers')) return createResponse(config, [])
    if (pathname.endsWith('/quality-summary')) return createResponse(config, { ruleCount: 1, latest })
    return createResponse(config, [{ id: 1, ruleType: 'FRESHNESS', strength: 'WEAK', enabled: true,
      params: { mode: 'metadata', errorAfterCount: 2, errorAfterPeriod: 'day' }, producers: [], recent: [latest] }])
  }

  // Data Studio 对象检查器样例；仅用于独立演示，真实接口不受影响。
  if (pathname.match(/^\/v1\/tables\/\d+\/(partitions|freshness(?:\/(history|check))?|versions(?:\/\d+|\/compare)?)$/)) {
    const tableId = Number(pathname.split('/')[3])
    const table = getTableById(tableId)
    if (!table) return createRejectedResponse(config, '表不存在', 404)
    const snapshot = (versionNo) => ({ tableName: table.tableName, tableComment: versionNo === 1 ? '演示数据表' : table.tableComment, owner: table.owner, columns: getTableFields(tableId) })
    const versions = [
      { id: 3, versionNo: 3, triggerSource: 'metadata_sync', changeSummary: '同步字段定义与引擎属性', createdBy: 'readme', createdAt: '2026-03-11T10:00:00' },
      { id: 2, versionNo: 2, triggerSource: 'manual_edit', changeSummary: '完善表描述与归属信息', createdBy: 'readme', createdAt: '2026-03-11T09:30:00' },
      { id: 1, versionNo: 1, triggerSource: 'table_create', changeSummary: '创建表并登记元数据', createdBy: 'readme', createdAt: table.createdAt }
    ]
    if (method === 'get' && pathname.endsWith('/partitions')) {
      return createResponse(config, table.partitionColumn ? [{ partitionName: 'p20260311', range: '[2026-03-11, 2026-03-12)', rowCount: table.rowCount, dataSize: `${(table.storageSize / 1024).toFixed(1)} KB`, buckets: table.bucketNum, replicationNum: table.replicaNum, state: 'NORMAL' }] : [])
    }
    // 新鲜度为固定的定时检查样例：概览最新结果即历史第一条；配置与立即检查在演示环境只读，走下方统一拒绝。
    const latest = { status: 'pass', mode: 'metadata', reason: null, ageSeconds: 1800, maxLoadedAt: '2026-03-11T10:00:00', createdAt: '2026-03-11T10:30:00', triggerType: 'schedule' }
    const earlier = { ...latest, ageSeconds: 900, maxLoadedAt: '2026-03-11T09:15:00', createdAt: '2026-03-11T09:30:00' }
    if (method === 'get' && pathname.endsWith('/freshness')) {
      const configValue = { mode: 'metadata', enabled: true, warnAfterCount: 1, warnAfterPeriod: 'day', errorAfterCount: 2, errorAfterPeriod: 'day' }
      return createResponse(config, { configured: true, config: configValue, effective: { mode: 'metadata', warnAfter: { count: 1, period: 'day' }, errorAfter: { count: 2, period: 'day' } }, latestResult: latest })
    }
    if (method === 'get' && pathname.endsWith('/freshness/history')) return createResponse(config, [latest, earlier])
    if (method === 'get' && pathname.endsWith('/versions')) return createResponse(config, { records: versions, total: versions.length })
    if (method === 'get' && pathname.match(/\/versions\/\d+$/)) {
      const version = versions.find(v => v.id === Number(pathname.split('/').pop()))
      return version ? createResponse(config, { ...version, metadataSnapshot: JSON.stringify(snapshot(version.versionNo)) }) : createRejectedResponse(config, '版本不存在', 404)
    }
    if (method === 'post' && pathname.endsWith('/versions/compare')) {
      const left = versions.find(v => v.id === Number(body.leftVersionId))
      const right = versions.find(v => v.id === Number(body.rightVersionId))
      if (!left || !right) return createRejectedResponse(config, '版本不存在', 404)
      const oldValue = snapshot(left.versionNo).tableComment
      const newValue = snapshot(right.versionNo).tableComment
      const changed = oldValue !== newValue
      return createResponse(config, { leftVersionNo: left.versionNo, rightVersionNo: right.versionNo, changed, summary: { attributeChangedCount: changed ? 1 : 0 }, tableAttributeChanges: changed ? [{ name: '表描述', oldValue, newValue }] : [], columnsAdded: [], columnsRemoved: [], columnsModified: [], rawDiff: changed ? `- tableComment: ${oldValue}\n+ tableComment: ${newValue}` : '' })
    }
  }

  if (method === 'get' && pathname.match(/^\/v1\/tables\/\d+$/)) {
    const tableId = Number(pathname.split('/').pop())
    const table = getTableById(tableId)
    return table
      ? createResponse(config, clone(table))
      : createRejectedResponse(config, '表不存在', 404)
  }

  if (method === 'get' && pathname.match(/^\/v1\/tables\/\d+\/fields$/)) {
    const tableId = Number(pathname.split('/')[3])
    return createResponse(config, getTableFields(tableId))
  }

  if (method === 'get' && pathname.match(/^\/v1\/tables\/\d+\/tasks$/)) {
    const tableId = Number(pathname.split('/')[3])
    return createResponse(config, getTableTasks(tableId))
  }

  if (pathname.match(/^\/v1\/tables\/\d+\/profile\/(options|preview|run|cancel)$/)) {
    const [, , , rawId, , action] = pathname.split('/')
    const table = getTableById(Number(rawId))
    if (!table) return createRejectedResponse(config, '表不存在', 404)
    const fields = getTableFields(Number(rawId))
    const category = type => (/INT|DECIMAL|DOUBLE|FLOAT/i.test(type) ? 'NUMERIC' : /DATE|TIME/i.test(type) ? 'DATETIME' : 'TEXT')
    if (action === 'options') {
      return createResponse(config, {
        supported: true, sourceType: 'DORIS', partitioned: false, defaultPartitionId: null, tableEstimatedRows: 5000,
        maxColumns: 5, sampleLimit: 10000, partitions: [],
        fields: fields.map(f => ({ id: f.id, name: f.fieldName, comment: f.fieldComment, type: f.fieldType, category: category(f.fieldType), selectable: true, disabledReason: null }))
      })
    }
    const body = typeof config.data === 'string' ? JSON.parse(config.data || '{}') : (config.data || {})
    if (action === 'cancel') return createResponse(config, { queryId: body.queryId, cancelled: true })
    const picked = fields.filter(f => (body.fieldIds || []).includes(f.id))
    const sql = `SELECT ${picked.map(f => '`' + f.fieldName + '`').join(', ')}\nFROM \`${table.dbName}\`.\`${table.tableName}\`\nLIMIT 10000`
    if (action === 'preview') return createResponse(config, { sql, scope: { type: 'FULL_TABLE' }, limit: 10000, estimatedRows: 5000, note: '' })
    return createResponse(config, {
      queryId: body.queryId, cancelled: false, scope: { type: 'FULL_TABLE' }, sampleRows: 5000, limit: 10000, estimatedRows: 5000, elapsedMs: 1200, sql,
      columns: picked.map((f, i) => {
        const cat = category(f.fieldType)
        const base = { fieldId: f.id, fieldName: f.fieldName, fieldComment: f.fieldComment, fieldType: f.fieldType, category: cat, nullCount: i * 50, nullRate: i * 0.01 }
        if (f.isPrimary) return { ...base, distinctCount: 5000 - i * 50, allUnique: true, min: cat === 'NUMERIC' ? '1' : null, max: cat === 'NUMERIC' ? '5000' : null }
        if (cat === 'NUMERIC') return { ...base, distinctCount: 812, allUnique: false, min: '0', max: '9860.50', avg: '312.48', zeroCount: 120, zeroRate: 0.024 }
        if (cat === 'DATETIME') return { ...base, distinctCount: 30, allUnique: false, min: '2026-11-28 00:00:00', max: '2026-12-27 23:59:59' }
        return { ...base, distinctCount: 4, allUnique: false, emptyCount: 0, emptyRate: 0, topValues: [{ value: '甲', count: 2400 }, { value: '乙', count: 1500 }, { value: '丙', count: 900 }, { value: null, count: 200 }] }
      })
    })
  }

  if (method === 'get' && pathname.match(/^\/v1\/tables\/\d+\/detail$/)) {
    const tableId = Number(pathname.split('/')[3])
    const table = getTableById(tableId)
    if (!table) return createRejectedResponse(config, '表不存在', 404)
    const lineage = getLineageForTable(tableId)
    return createResponse(config, {
      ...table,
      fields: getTableFields(tableId),
      lineage,
      accessCount: null,
      partialAccessStats: false
    })
  }

  if (method === 'get' && pathname.match(/^\/v1\/tables\/\d+\/lineage$/)) {
    const tableId = Number(pathname.split('/')[3])
    const lineage = getLineageForTable(tableId)
    return createResponse(config, lineage)
  }

  if (method === 'get' && pathname.match(/^\/v1\/tables\/\d+\/ddl$/)) {
    const tableId = Number(pathname.split('/')[3])
    const table = getTableById(tableId)
    return table
      ? createResponse(config, table.dorisDdl)
      : createRejectedResponse(config, '表不存在', 404)
  }

  if (method === 'get' && pathname === '/v1/tables/ddl/by-name') {
    const table = getTableByName(params.tableName)
    return table
      ? createResponse(config, table.dorisDdl)
      : createRejectedResponse(config, '表不存在', 404)
  }

  if (method === 'get' && pathname.match(/^\/v1\/tables\/\d+\/preview$/)) {
    const tableId = Number(pathname.split('/')[3])
    const table = getTableById(tableId)
    return table
      ? createResponse(config, getPreviewPayload(table.tableName, params.limit))
      : createRejectedResponse(config, '表不存在', 404)
  }

  if (method === 'get' && pathname.match(/^\/v1\/tables\/\d+\/access-stats$/)) {
    const tableId = Number(pathname.split('/')[3])
    const payload = accessStatsMap[tableId] || {
      tableId,
      clusterId: DEMO_CLUSTER_ID,
      databaseName: DEMO_DATABASE,
      tableName: getTableById(tableId)?.tableName || '',
      totalAccessCount: 0,
      recentAccessCount: 0,
      accessCount7d: 0,
      accessCount30d: 0,
      lastAccessTime: null,
      firstAccessTime: null,
      distinctUserCount: 0,
      averageDurationMs: null,
      recentDays: Number(params.recentDays) || 30,
      trendDays: Number(params.trendDays) || 14,
      trend: [],
      topUsers: [],
      dorisAuditEnabled: false,
      dorisAuditSource: null,
      note: '当前样例表尚未生成访问统计。'
    }
    return createResponse(config, clone(payload))
  }

  if (method === 'get' && pathname.match(/^\/v1\/tables\/\d+\/statistics$/)) {
    const tableId = Number(pathname.split('/')[3])
    return createResponse(config, getLatestTableStatistics(tableId))
  }

  if (method === 'get' && pathname.match(/^\/v1\/tables\/statistics\/database\/[^/]+$/)) {
    const database = decodeURIComponent(pathname.split('/').pop())
    return createResponse(config, handleDatabaseStatistics(database, params))
  }

  if (method === 'get' && pathname.match(/^\/v1\/tables\/\d+\/statistics\/history$/)) {
    const tableId = Number(pathname.split('/')[3])
    const limit = Math.max(1, Number(params.limit) || 30)
    return createResponse(config, clone((statisticsHistoryMap[tableId] || []).slice(-limit)))
  }

  if (method === 'get' && pathname.match(/^\/v1\/tables\/\d+\/statistics\/history\/last7days$/)) {
    const tableId = Number(pathname.split('/')[3])
    return createResponse(config, clone((statisticsHistoryMap[tableId] || []).slice(-7)))
  }

  if (method === 'get' && pathname.match(/^\/v1\/tables\/\d+\/statistics\/history\/last30days$/)) {
    const tableId = Number(pathname.split('/')[3])
    return createResponse(config, clone((statisticsHistoryMap[tableId] || []).slice(-30)))
  }

  if (method === 'get' && pathname === '/v1/lineage') {
    return createResponse(config, buildLineageGraph(params))
  }

  if (method === 'post' && pathname === '/v1/data-query/analyze') {
    return createResponse(config, buildAnalyzePayload(body))
  }

  if (method === 'post' && pathname === '/v1/data-query/execute') {
    return createResponse(config, buildExecutePayload(body))
  }

  if (method === 'post' && pathname === '/v1/data-query/stop') {
    return createResponse(config, { cancelled: true })
  }

  if (method === 'get' && pathname === '/v1/data-query/history') {
    return createResponse(config, handleQueryHistory(params))
  }

  if (method === 'post' && pathname === '/v1/table-designer/table-name') {
    return createResponse(config, buildDemoTableName(body))
  }

  if (method === 'post' && pathname === '/v1/table-designer/preview') {
    const tableName = buildDemoTableName(body)
    const ddl = buildDemoDdl({ ...body, tableName })
    return createResponse(config, {
      tableName,
      dorisDdl: ddl,
      ddl
    })
  }

  if (method === 'post' && pathname === '/v1/table-designer') {
    const tableName = buildDemoTableName(body)
    return createResponse(config, {
      id: 900001,
      tableName,
      dbName: body.dbName || DEMO_DATABASE,
      clusterId: body.dorisClusterId || DEMO_CLUSTER_ID,
      dorisDdl: body.dorisDdl || buildDemoDdl({ ...body, tableName })
    })
  }

  if (method === 'get' && pathname === '/v1/nl2sql/runtime-config') {
    return createResponse(config, {
      demo: true,
      supports_async_tasks: true,
      stream_transport: 'mock'
    })
  }

  if (method === 'get' && pathname === '/v1/nl2sql/health') {
    return createResponse(config, { status: 'ok', mode: 'demo' })
  }

  if (method === 'get' && pathname === '/v1/nl2sql-admin/settings') {
    return createResponse(config, clone(demoProviderSettings))
  }

  if (method === 'put' && pathname === '/v1/nl2sql-admin/settings') {
    return createResponse(config, handleDemoSettingsUpdate(body))
  }

  if (method === 'post' && pathname === '/v1/nl2sql-admin/model-detections') {
    return createResponse(config, {
      status: 'verified',
      message: '演示模型检测通过',
      checked_at: demoNow()
    })
  }

  if (method === 'get' && pathname === '/v1/nl2sql-admin/widget-topics') {
    return createResponse(config, handleDemoWidgetTopics(params))
  }

  if (method === 'get' && pathname === '/v1/nl2sql-admin/widget-users') {
    return createResponse(config, handleDemoWidgetUsers(params))
  }

  if (method === 'get' && pathname.match(/^\/v1\/nl2sql-admin\/widget-topics\/[^/]+\/messages$/)) {
    const topicId = decodeURIComponent(pathname.split('/')[4])
    const payload = handleDemoWidgetTopicMessages(topicId, params)
    return payload
      ? createResponse(config, payload)
      : createRejectedResponse(config, '会话不存在', 404)
  }

  if (method === 'get' && pathname === '/v1/dataagent/agents') {
    return createResponse(config, clone(demoAgents))
  }

  if (method === 'get' && pathname === '/v1/dataagent/agents/capabilities') {
    return createResponse(config, {
      tools: ['Skill', 'Read', 'Grep', 'Bash'],
      mcp_servers: [],
      skills: demoSkillDocuments
        .filter((item) => item.file_name === 'SKILL.md')
        .map((item) => ({ folder: item.folder, name: item.folder, enabled: item.enabled })),
      permission_modes: ['inherit', 'allow_all', 'restricted']
    })
  }

  if (method === 'get' && pathname.match(/^\/v1\/dataagent\/agents\/[^/]+$/)) {
    const agentId = decodeURIComponent(pathname.split('/').pop())
    const agent = demoAgents.find((item) => item.agent_id === agentId)
    return agent
      ? createResponse(config, clone(agent))
      : createRejectedResponse(config, '智能体不存在', 404)
  }

  if (method === 'post' && pathname === '/v1/dataagent/agents') {
    const next = {
      ...clone(demoAgents[0]),
      ...body,
      agent_id: `agent_demo_${demoAgents.length + 1}`,
      is_default: false,
      is_builtin: false
    }
    demoAgents.push(next)
    return createResponse(config, clone(next))
  }

  if (method === 'put' && pathname.match(/^\/v1\/dataagent\/agents\/[^/]+$/)) {
    const agentId = decodeURIComponent(pathname.split('/').pop())
    const index = demoAgents.findIndex((item) => item.agent_id === agentId)
    if (index < 0) return createRejectedResponse(config, '智能体不存在', 404)
    demoAgents[index] = { ...demoAgents[index], ...body, agent_id: agentId }
    return createResponse(config, clone(demoAgents[index]))
  }

  if (method === 'delete' && pathname.match(/^\/v1\/dataagent\/agents\/[^/]+$/)) {
    return createResponse(config, { status: 'ok' })
  }

  if (method === 'get' && pathname === '/v1/dataagent/data-scope/options') {
    return createResponse(config, [
      {
        cluster_id: DEMO_CLUSTER_ID,
        source_type: 'DORIS',
        database: DEMO_DATABASE,
        label: '演示 Doris 连接 / opendataworks'
      }
    ])
  }

  if (method === 'get' && pathname === '/v1/dataagent/skills/documents') {
    return createResponse(config, clone(demoSkillDocuments))
  }

  if (method === 'get' && pathname.match(/^\/v1\/dataagent\/skills\/documents\/[^/]+$/)) {
    const documentId = decodeURIComponent(pathname.split('/').pop())
    const document = demoSkillDocuments.find((item) => String(item.id) === documentId)
    return document
      ? createResponse(config, clone(document))
      : createRejectedResponse(config, 'Skill 文档不存在', 404)
  }

  if (method === 'put' && pathname.match(/^\/v1\/dataagent\/skills\/documents\/[^/]+$/)) {
    const documentId = decodeURIComponent(pathname.split('/').pop())
    const document = demoSkillDocuments.find((item) => String(item.id) === documentId)
    if (!document) return createRejectedResponse(config, 'Skill 文档不存在', 404)
    document.content = String(body.content || document.content || '')
    document.current_content = document.content
    document.updated_at = demoNow()
    return createResponse(config, clone(document))
  }

  if (method === 'put' && pathname.match(/^\/v1\/dataagent\/skills\/runtime\/[^/]+$/)) {
    const folder = decodeURIComponent(pathname.split('/').pop())
    demoSkillDocuments.forEach((document) => {
      if (document.folder === folder) document.enabled = Boolean(body.enabled)
    })
    return createResponse(config, { folder, enabled: Boolean(body.enabled) })
  }

  if (method === 'post' && pathname.match(/^\/v1\/dataagent\/skills\/documents\/[^/]+\/compare$/)) {
    return createResponse(config, { changed: false, diff: '' })
  }

  if (method === 'post' && pathname.match(/^\/v1\/dataagent\/skills\/documents\/[^/]+\/versions\/[^/]+\/rollback$/)) {
    const documentId = decodeURIComponent(pathname.split('/')[5])
    const document = demoSkillDocuments.find((item) => String(item.id) === documentId)
    return document
      ? createResponse(config, clone(document))
      : createRejectedResponse(config, 'Skill 文档不存在', 404)
  }

  if (method === 'post' && pathname === '/v1/dataagent/skills/imports') {
    return createResponse(config, { skill_id: 'demo-imported-skill' })
  }

  if (method === 'delete' && pathname.match(/^\/v1\/dataagent\/skills\/[^/]+$/)) {
    return createResponse(config, { status: 'ok' })
  }

  if (method === 'get' && pathname === '/v1/nl2sql/topics') {
    const list = params.agent_id
      ? demoTopics.filter((topic) => topic.agent_id === params.agent_id)
      : demoTopics
    return createResponse(config, clone(list.map(publicTopic)))
  }

  if (method === 'post' && pathname === '/v1/nl2sql/topics') {
    const topic = {
      topic_id: `demo-topic-${++demoTopicSeq}`,
      title: String(body.title || '新话题'),
      agent_id: String(body.agent_id || 'agent_default'),
      message_count: 0,
      current_task_id: '',
      current_task_status: '',
      created_at: demoNow(),
      updated_at: demoNow(),
      messages: []
    }
    demoTopics.unshift(topic)
    return createResponse(config, publicTopic(topic))
  }

  if (method === 'get' && pathname.match(/^\/v1\/nl2sql\/topics\/[^/]+$/)) {
    const topicId = decodeURIComponent(pathname.split('/').pop())
    const topic = findDemoTopic(topicId)
    return topic
      ? createResponse(config, clone(publicTopic(topic)))
      : createRejectedResponse(config, '话题不存在', 404)
  }

  if (method === 'put' && pathname.match(/^\/v1\/nl2sql\/topics\/[^/]+$/)) {
    const topicId = decodeURIComponent(pathname.split('/').pop())
    const topic = findDemoTopic(topicId)
    if (!topic) return createRejectedResponse(config, '话题不存在', 404)
    topic.title = String(body.title || topic.title)
    topic.updated_at = demoNow()
    return createResponse(config, clone(publicTopic(topic)))
  }

  if (method === 'delete' && pathname.match(/^\/v1\/nl2sql\/topics\/[^/]+$/)) {
    return createResponse(config, { status: 'ok' })
  }

  if (method === 'get' && pathname.match(/^\/v1\/nl2sql\/topics\/[^/]+\/messages$/)) {
    const topicId = decodeURIComponent(pathname.split('/')[4])
    const topic = findDemoTopic(topicId)
    const items = topic ? topic.messages : []
    return createResponse(config, {
      items: clone(items),
      total: items.length,
      page: Number(params.page || 1),
      page_size: Number(params.page_size || 500)
    })
  }

  if (method === 'put' && pathname.match(/^\/v1\/nl2sql\/topics\/[^/]+\/messages\/[^/]+\/feedback$/)) {
    const parts = pathname.split('/')
    const topicId = decodeURIComponent(parts[4])
    const messageId = decodeURIComponent(parts[6])
    const feedback = String(body.feedback || '').trim()
    if (!['', 'like', 'dislike'].includes(feedback)) {
      return createRejectedResponse(config, 'feedback must be like, dislike, or empty', 400)
    }
    const topic = findDemoTopic(topicId)
    const message = topic?.messages?.find((item) => String(item.message_id) === messageId)
    if (!message) return createRejectedResponse(config, '消息不存在', 404)
    if (String(message.sender_type || message.role || '') !== 'assistant') {
      return createRejectedResponse(config, '仅支持反馈 AI 消息', 400)
    }
    message.feedback = feedback
    topic.updated_at = demoNow()
    return createResponse(config, clone(message))
  }

  if (method === 'post' && pathname === '/v1/nl2sql/tasks/deliver-message') {
    const topic = findDemoTopic(body.topic_id)
    const now = demoNow()
    const taskId = `demo-task-${demoTaskSeq++}`
    const assistantMessageId = `demo-assistant-${demoTaskSeq}`
    if (topic) {
      topic.messages.push({
        message_id: `demo-user-${demoTaskSeq}`,
        sender_type: 'user',
        role: 'user',
        content: String(body.content || ''),
        created_at: now
      })
      topic.messages.push({
        message_id: assistantMessageId,
        sender_type: 'assistant',
        role: 'assistant',
        content: '',
        status: 'waiting',
        feedback: '',
        task_id: taskId,
        created_at: now
      })
      topic.current_task_id = taskId
      topic.current_task_status = 'waiting'
      topic.updated_at = now
    }
    demoTasks[taskId] = {
      task_id: taskId,
      topic_id: String(body.topic_id || ''),
      task_status: 'finished',
      assistant_message_id: assistantMessageId,
      created_at: now,
      updated_at: now
    }
    return createResponse(config, {
      accepted: true,
      task_id: taskId,
      assistant_message_id: assistantMessageId,
      task_status: 'waiting'
    })
  }

  if (method === 'get' && pathname.match(/^\/v1\/nl2sql\/tasks\/[^/]+$/)) {
    const taskId = decodeURIComponent(pathname.split('/').pop())
    return createResponse(config, clone(demoTasks[taskId] || {
      task_id: taskId,
      task_status: 'finished'
    }))
  }

  if (method === 'get' && pathname.match(/^\/v1\/nl2sql\/tasks\/[^/]+\/events$/)) {
    return createResponse(config, { items: [], total: 0 })
  }

  if (method === 'post' && pathname.match(/^\/v1\/nl2sql\/tasks\/[^/]+\/cancel$/)) {
    return createResponse(config, { status: 'ok' })
  }

  if (['post', 'put', 'delete', 'patch'].includes(method)) {
    return createRejectedResponse(config, '演示环境仅支持浏览与查询')
  }

  return createRejectedResponse(config, `未实现的演示接口：${method.toUpperCase()} ${pathname}`, 404)
}
