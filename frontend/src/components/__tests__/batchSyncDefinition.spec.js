import { describe, expect, it } from 'vitest'
import {
  buildBatchSyncConfigFromForm,
  buildTableSearchParams,
  formatBatchSyncYaml,
  formatTwoPartTableName,
  getAvailableWriteModes,
  isAllowedSyncDirection,
  isBatchSyncSupportedDatasource,
  parseBatchSyncDefinition,
  toBatchSyncFormState,
  validateBatchSyncConfigForSubmit
} from '../batchSyncDefinition'

describe('batchSyncDefinition', () => {
  it('parses equivalent YAML and JSON into equal objects and drops YAML comments on roundtrip', () => {
    const yamlText = [
      '# 订单入仓配置（注释不应保留）',
      'source:',
      '  datasource: mysql_order',
      '  table: shop.orders',
      '  where: "status = 1"',
      'target:',
      '  datasource: doris_dw',
      '  table: ods.ods_orders',
      '  writeMode: append',
      'columns:',
      '  - { source: id, target: id }',
      '  - { source: amt, target: amount }',
      'settings:',
      '  parallelism: 2',
      '  batchSize: 500'
    ].join('\n')

    const jsonText = JSON.stringify({
      source: {
        datasource: 'mysql_order',
        table: 'shop.orders',
        where: 'status = 1'
      },
      target: {
        datasource: 'doris_dw',
        table: 'ods.ods_orders',
        writeMode: 'append'
      },
      columns: [
        { source: 'id', target: 'id' },
        { source: 'amt', target: 'amount' }
      ],
      settings: {
        parallelism: 2,
        batchSize: 500
      }
    })

    const fromYaml = parseBatchSyncDefinition(yamlText)
    const fromJson = parseBatchSyncDefinition(jsonText)

    expect(fromYaml.ok).toBe(true)
    expect(fromJson.ok).toBe(true)
    expect(fromYaml.value).toEqual(fromJson.value)

    const reserialized = formatBatchSyncYaml(fromYaml.value)
    expect(reserialized).not.toContain('注释不应保留')
    expect(parseBatchSyncDefinition(reserialized)).toEqual(fromYaml)
  })

  it('roundtrips form state and YAML for overwrite and upsert modes', () => {
    const overwriteConfig = {
      source: { datasource: 'doris_dw', table: 'ads.sales_daily' },
      target: {
        datasource: 'mysql_report',
        table: 'rpt.sales_daily',
        writeMode: 'overwrite',
        partitionColumn: 'biz_date'
      },
      columns: [
        { source: 'biz_date', target: 'biz_date' },
        { source: 'amt', target: 'amount' }
      ],
      settings: { parallelism: 1, batchSize: 1000 }
    }

    const formState = toBatchSyncFormState(overwriteConfig)
    const rebuilt = buildBatchSyncConfigFromForm(formState)
    expect(rebuilt).toEqual(overwriteConfig)
    expect(parseBatchSyncDefinition(formatBatchSyncYaml(rebuilt)).value).toEqual(overwriteConfig)

    const upsertConfig = {
      source: { datasource: 'doris_dw', table: 'ads.user_stats' },
      target: {
        datasource: 'pg_report',
        table: 'analytics.user_stats',
        writeMode: 'upsert',
        primaryKeys: ['user_id', 'biz_date']
      },
      settings: { parallelism: 2, batchSize: 2000 }
    }
    const upsertForm = toBatchSyncFormState(upsertConfig)
    expect(buildBatchSyncConfigFromForm(upsertForm)).toEqual(upsertConfig)
  })

  it('reports line and column for YAML syntax errors and duplicate keys in YAML/JSON', () => {
    const syntaxResult = parseBatchSyncDefinition('source:\n  datasource: [unclosed\n')
    expect(syntaxResult.ok).toBe(false)
    expect(syntaxResult.error.line).toBeGreaterThanOrEqual(2)
    expect(syntaxResult.error.col).toBeGreaterThanOrEqual(1)

    const dupYaml = parseBatchSyncDefinition('source:\n  datasource: a\n  datasource: b\n')
    expect(dupYaml.ok).toBe(false)
    expect(dupYaml.error.line).toBe(3)
    expect(dupYaml.error.col).toBe(3)
    expect(dupYaml.error.message).toContain('重复键')

    const dupJson = parseBatchSyncDefinition('{"source":{"datasource":"a","datasource":"b"}}')
    expect(dupJson.ok).toBe(false)
    expect(dupJson.error.line).toBe(1)
    expect(dupJson.error.col).toBeGreaterThan(1)
    expect(dupJson.error.message).toContain('重复键')
  })

  it('rejects invalid structures, unknown keys, multi-doc YAML, and invalid settings', () => {
    expect(parseBatchSyncDefinition('').ok).toBe(false)
    expect(parseBatchSyncDefinition('- a\n- b\n').ok).toBe(false)
    expect(parseBatchSyncDefinition('source:\n  datasource: a\n---\ntarget:\n  datasource: b\n').ok).toBe(false)

    const unknownKey = parseBatchSyncDefinition('source:\n  datasource: a\nunknownField: 1\n')
    expect(unknownKey.ok).toBe(false)
    expect(unknownKey.error.line).toBe(3)
    expect(unknownKey.error.message).toContain('unknownField')

    const badWriteMode = parseBatchSyncDefinition('target:\n  writeMode: replace\n')
    expect(badWriteMode.ok).toBe(false)
    expect(badWriteMode.error.line).toBe(2)

    const badParallelism = parseBatchSyncDefinition('settings:\n  parallelism: 0\n')
    expect(badParallelism.ok).toBe(false)
    expect(badParallelism.error.line).toBe(2)

    const badColumns = parseBatchSyncDefinition('columns:\n  - { source: id }\n')
    expect(badColumns.ok).toBe(false)
    expect(badColumns.error.line).toBe(2)

    // 拒绝 !!set / !!omap / 自定义 YAML 标签并报告行列位置
    const yamlSet = parseBatchSyncDefinition('source:\n  datasource: a\nsettings: !!set {batchSize: null}\n')
    expect(yamlSet.ok).toBe(false)
    expect(yamlSet.error.line).toBe(3)
    expect(yamlSet.error.col).toBeGreaterThanOrEqual(1)
    expect(yamlSet.error.message).toContain('标签')

    const yamlOmap = parseBatchSyncDefinition('source:\n  datasource: a\nsettings: !!omap\n  - parallelism: 1\n')
    expect(yamlOmap.ok).toBe(false)
    expect(yamlOmap.error.line).toBe(3)

    const yamlCustomTag = parseBatchSyncDefinition('source:\n  datasource: !custom foo\n')
    expect(yamlCustomTag.ok).toBe(false)
    expect(yamlCustomTag.error.line).toBe(2)
  })

  it('preserves omitted writeMode and incompatible fields across toBatchSyncFormState and buildBatchSyncConfigFromForm', () => {
    const missingModeWithPk = {
      source: { datasource: 'doris_dw', table: 'ads.sales_daily' },
      target: {
        datasource: 'pg_crm',
        table: 'analytics.sales_daily',
        primaryKeys: ['id']
      }
    }
    const formState = toBatchSyncFormState(missingModeWithPk)
    expect(formState.target.writeMode).toBe('')
    expect(formState.target.primaryKeys).toEqual(['id'])

    const rebuilt = buildBatchSyncConfigFromForm(formState)
    expect(rebuilt.target.writeMode).toBeUndefined()
    expect(rebuilt.target.primaryKeys).toEqual(['id'])
    expect(validateBatchSyncConfigForSubmit(rebuilt, { sourceType: 'DORIS', targetType: 'POSTGRESQL' }))
      .toContain('写入模式')
  })

  it('filters datasources by batchSync capability and syncUsername and checks allowed directions', () => {
    const eligibleMysql = {
      id: 1,
      clusterName: 'mysql_a',
      sourceType: 'MYSQL',
      typeDefinition: { capabilities: { batchSync: { supported: true } } },
      connectionOptions: { syncUsername: 'sync_ro' }
    }
    const missingSyncUser = {
      id: 2,
      clusterName: 'mysql_b',
      sourceType: 'MYSQL',
      typeDefinition: { capabilities: { batchSync: { supported: true } } },
      connectionOptions: { syncUsername: '   ' }
    }
    const unsupportedEngine = {
      id: 3,
      clusterName: 'ch_a',
      sourceType: 'CLICKHOUSE',
      typeDefinition: { capabilities: { batchSync: { supported: false } } },
      connectionOptions: { syncUsername: 'sync_ro' }
    }

    expect(isBatchSyncSupportedDatasource(eligibleMysql)).toBe(true)
    expect(isBatchSyncSupportedDatasource(missingSyncUser)).toBe(false)
    expect(isBatchSyncSupportedDatasource(unsupportedEngine)).toBe(false)

    expect(isAllowedSyncDirection('MYSQL', 'DORIS')).toBe(true)
    expect(isAllowedSyncDirection('POSTGRESQL', 'DORIS')).toBe(true)
    expect(isAllowedSyncDirection('DORIS', 'MYSQL')).toBe(true)
    expect(isAllowedSyncDirection('DORIS', 'POSTGRESQL')).toBe(true)
    expect(isAllowedSyncDirection('MYSQL', 'POSTGRESQL')).toBe(false)
    expect(isAllowedSyncDirection('DORIS', 'DORIS')).toBe(false)

    expect(getAvailableWriteModes('DORIS')).toEqual(['append', 'overwrite'])
    expect(getAvailableWriteModes('DORIS', '', { targetMetaLoaded: false })).toEqual(['append', 'overwrite'])
    expect(getAvailableWriteModes('DORIS', '', { targetMetaLoaded: true })).toEqual([])
    expect(getAvailableWriteModes('DORIS', 'UNIQUE', { targetMetaLoaded: true })).toEqual(['append', 'overwrite'])
    expect(getAvailableWriteModes('DORIS', 'DUPLICATE', { targetMetaLoaded: true })).toEqual(['overwrite'])
    expect(getAvailableWriteModes('DORIS', 'AGGREGATE', { targetMetaLoaded: true })).toEqual([])
    expect(getAvailableWriteModes('MYSQL')).toEqual(['append', 'upsert', 'overwrite'])
    expect(getAvailableWriteModes('POSTGRESQL')).toEqual(['append', 'upsert', 'overwrite'])
  })

  it('formats two-part table names and splits dotted search queries', () => {
    expect(formatTwoPartTableName({ dbName: 'shop', tableName: 'orders' })).toBe('shop.orders')
    expect(formatTwoPartTableName({ dbName: 'shop', tableName: 'shop.orders' })).toBe('shop.orders')
    expect(buildTableSearchParams(10, 'shop.ord')).toEqual({
      clusterId: 10,
      dbName: 'shop',
      keyword: 'ord',
      limit: 30
    })
    expect(buildTableSearchParams(10, 'orders')).toEqual({
      clusterId: 10,
      keyword: 'orders',
      limit: 30
    })
    expect(buildTableSearchParams(null, 'orders')).toBeNull()
  })

  it('validates Doris model constraint and mode-specific fields on submit', () => {
    const dorisDupAppendErr = validateBatchSyncConfigForSubmit(
      {
        source: { datasource: 'mysql_order', table: 'shop.orders' },
        target: { datasource: 'doris_dw', table: 'ods.ods_orders', writeMode: 'append' }
      },
      { sourceType: 'MYSQL', targetType: 'DORIS', targetTableModel: 'DUPLICATE' }
    )
    expect(dorisDupAppendErr).toContain('UNIQUE')
    expect(dorisDupAppendErr).toContain('overwrite')

    const dorisDupOverwriteOk = validateBatchSyncConfigForSubmit(
      {
        source: { datasource: 'mysql_order', table: 'shop.orders' },
        target: {
          datasource: 'doris_dw',
          table: 'ods.ods_orders',
          writeMode: 'overwrite',
          partitionColumn: 'biz_date'
        }
      },
      { sourceType: 'MYSQL', targetType: 'DORIS', targetTableModel: 'DUPLICATE' }
    )
    expect(dorisDupOverwriteOk).toBe('')

    const dorisUniqueOverwriteOk = validateBatchSyncConfigForSubmit(
      {
        source: { datasource: 'mysql_order', table: 'shop.orders' },
        target: {
          datasource: 'doris_dw',
          table: 'ods.ods_orders',
          writeMode: 'overwrite',
          partitionColumn: 'biz_date'
        }
      },
      {
        sourceType: 'MYSQL',
        targetType: 'DORIS',
        targetMetaLoaded: true,
        targetTableModel: 'UNIQUE',
        targetKeyColumns: '`biz_date`, `order_id`',
        targetPartitionColumn: 'biz_date'
      }
    )
    expect(dorisUniqueOverwriteOk).toBe('')

    const dorisLoadedUnknownModelErr = validateBatchSyncConfigForSubmit(
      {
        source: { datasource: 'mysql_order', table: 'shop.orders' },
        target: {
          datasource: 'doris_dw',
          table: 'ods.ods_unknown',
          writeMode: 'overwrite',
          partitionColumn: 'biz_date'
        }
      },
      { sourceType: 'MYSQL', targetType: 'DORIS', targetMetaLoaded: true, targetTableModel: '' }
    )
    expect(dorisLoadedUnknownModelErr).toContain('tableModel')
    expect(dorisLoadedUnknownModelErr).toContain('重新采集')

    const dorisUniqueKeyMismatchErr = validateBatchSyncConfigForSubmit(
      {
        source: { datasource: 'mysql_order', table: 'shop.orders' },
        target: {
          datasource: 'doris_dw',
          table: 'ods.ods_orders',
          writeMode: 'overwrite',
          partitionColumn: 'biz_date'
        }
      },
      {
        sourceType: 'MYSQL',
        targetType: 'DORIS',
        targetMetaLoaded: true,
        targetTableModel: 'UNIQUE',
        targetKeyColumns: '`order_id`'
      }
    )
    expect(dorisUniqueKeyMismatchErr).toContain('ods.ods_orders')
    expect(dorisUniqueKeyMismatchErr).toContain('order_id')

    const dorisUniqueMissingKeyErr = validateBatchSyncConfigForSubmit(
      {
        source: { datasource: 'mysql_order', table: 'shop.orders' },
        target: {
          datasource: 'doris_dw',
          table: 'ods.ods_orders',
          writeMode: 'overwrite',
          partitionColumn: 'biz_date'
        }
      },
      {
        sourceType: 'MYSQL',
        targetType: 'DORIS',
        targetMetaLoaded: true,
        targetTableModel: 'UNIQUE',
        targetKeyColumns: ''
      }
    )
    expect(dorisUniqueMissingKeyErr).toContain('keyColumns')
    expect(dorisUniqueMissingKeyErr).toContain('重新采集')

    const dorisPartitionMismatchErr = validateBatchSyncConfigForSubmit(
      {
        source: { datasource: 'mysql_order', table: 'shop.orders' },
        target: {
          datasource: 'doris_dw',
          table: 'ods.ods_dup_part',
          writeMode: 'overwrite',
          partitionColumn: 'biz_date'
        }
      },
      {
        sourceType: 'MYSQL',
        targetType: 'DORIS',
        targetMetaLoaded: true,
        targetTableModel: 'DUPLICATE',
        targetPartitionColumn: 'dt'
      }
    )
    expect(dorisPartitionMismatchErr).toContain('ods.ods_dup_part')
    expect(dorisPartitionMismatchErr).toContain('dt')

    const dorisMultiPartitionErr = validateBatchSyncConfigForSubmit(
      {
        source: { datasource: 'mysql_order', table: 'shop.orders' },
        target: {
          datasource: 'doris_dw',
          table: 'ods.ods_dup_multi',
          writeMode: 'overwrite',
          partitionColumn: 'biz_date'
        }
      },
      {
        sourceType: 'MYSQL',
        targetType: 'DORIS',
        targetMetaLoaded: true,
        targetTableModel: 'DUPLICATE',
        targetPartitionColumn: '`biz_date`, `region`'
      }
    )
    expect(dorisMultiPartitionErr).toContain('多列或表达式')

    const dorisAggOverwriteErr = validateBatchSyncConfigForSubmit(
      {
        source: { datasource: 'mysql_order', table: 'shop.orders' },
        target: {
          datasource: 'doris_dw',
          table: 'ods.ods_orders_agg',
          writeMode: 'overwrite',
          partitionColumn: 'biz_date'
        }
      },
      { sourceType: 'MYSQL', targetType: 'DORIS', targetTableModel: 'AGGREGATE' }
    )
    expect(dorisAggOverwriteErr).toContain('AGGREGATE')

    const dorisUpsertErr = validateBatchSyncConfigForSubmit(
      {
        source: { datasource: 'mysql_order', table: 'shop.orders' },
        target: {
          datasource: 'doris_dw',
          table: 'ods.ods_orders',
          writeMode: 'upsert',
          primaryKeys: ['id']
        }
      },
      { sourceType: 'MYSQL', targetType: 'DORIS', targetTableModel: 'UNIQUE' }
    )
    expect(dorisUpsertErr).toContain('upsert')

    const dorisUniqueOk = validateBatchSyncConfigForSubmit(
      {
        source: { datasource: 'mysql_order', table: 'shop.orders' },
        target: { datasource: 'doris_dw', table: 'ods.ods_orders', writeMode: 'append' }
      },
      { sourceType: 'MYSQL', targetType: 'DORIS', targetTableModel: 'UNIQUE' }
    )
    expect(dorisUniqueOk).toBe('')

    const missingPartition = validateBatchSyncConfigForSubmit(
      {
        source: { datasource: 'doris_dw', table: 'ads.sales' },
        target: { datasource: 'mysql_rpt', table: 'rpt.sales', writeMode: 'overwrite' }
      },
      { sourceType: 'DORIS', targetType: 'MYSQL' }
    )
    expect(missingPartition).toContain('partitionColumn')

    const missingPk = validateBatchSyncConfigForSubmit(
      {
        source: { datasource: 'doris_dw', table: 'ads.sales' },
        target: { datasource: 'pg_rpt', table: 'public.sales', writeMode: 'upsert' }
      },
      { sourceType: 'DORIS', targetType: 'POSTGRESQL' }
    )
    expect(missingPk).toContain('primaryKeys')
  })
})
