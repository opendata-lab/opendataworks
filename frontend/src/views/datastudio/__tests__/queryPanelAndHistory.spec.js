import { reactive, ref } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import DataStudioQueryPanel from '../components/DataStudioQueryPanel.vue'
import DataStudioResultPanel from '../components/DataStudioResultPanel.vue'

describe('DataStudioQueryPanel & DataStudioResultPanel UX backlog (UI 9 & Product 12)', () => {
  beforeEach(() => {
    vi.stubGlobal('ResizeObserver', class { observe() {} unobserve() {} disconnect() {} })
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('shows full db name tooltip and splits long db names to keep the suffix visible (UI 9)', async () => {
    const tab = { id: 't1', kind: 'query', sourceId: '1', dbName: 'odw_acc_sp_sales' }
    const tabStates = reactive({
      t1: {
        query: { sql: '', hasSelection: false, limit: 200, sourceId: '1', dbName: 'odw_acc_sp_sales' },
        table: { sourceId: '1', dbName: 'odw_acc_sp_sales' },
        queryLoading: false,
        queryStopping: false,
        queryCancelable: false
      }
    })
    const wrapper = mount(DataStudioQueryPanel, {
      props: { tab },
      global: {
        plugins: [ElementPlus],
        stubs: {
          SqlEditor: { template: '<div class="sql-editor-stub" />' }
        },
        provide: {
          dataStudioQueryCtx: {
            tabStates,
            dataSources: ref([{ id: 1, clusterName: '生产 Doris', typeDefinition: { namespaceLabel: '数据库' } }]),
            spaces: { canDevelop: true },
            getSchemaOptions: () => ['odw_acc_sp_dim', 'odw_acc_sp_sales'],
            handleQuerySourceSelect: vi.fn(),
            handleQueryDatabaseSelect: vi.fn(),
            executeQuery: vi.fn(),
            stopQuery: vi.fn(),
            resetQuery: vi.fn(),
            saveAsTask: vi.fn(),
            getSqlCompletionContext: () => ({}),
            handleSqlSelectionChange: vi.fn()
          }
        }
      }
    })
    await flushPromises()

    const labelEl = wrapper.find('[data-testid="selected-db-label"]')
    expect(labelEl.exists()).toBe(true)
    expect(labelEl.attributes('title')).toBe('odw_acc_sp_sales')
    expect(labelEl.find('.db-label-middle__head').text()).toBe('odw_acc_sp')
    expect(labelEl.find('.db-label-middle__tail').text()).toBe('_sales')

    expect(wrapper.vm.splitMiddleEllipsis('odw_acc_sp_dim')).toEqual({ head: 'odw_acc_sp', tail: '_dim' })
    expect(wrapper.vm.splitMiddleEllipsis('short_db')).toEqual({ head: 'short_db', tail: '' })
    wrapper.unmount()
  })

  it('displays datasource name with numeric ID tooltip and execution login in query history (Product 12)', async () => {
    const tab = { id: 't1', kind: 'query' }
    const applyHistory = vi.fn()
    const tabStates = reactive({
      t1: {
        resultTab: 'history',
        query: { sourceId: '1' },
        table: {},
        queryLoading: false,
        queryCancelable: false,
        queryResult: { statementInfos: [], resultSets: [] },
        resultViewTabs: ['table'],
        charts: [{ type: 'bar', xAxis: '', yAxis: [] }]
      }
    })
    const wrapper = mount(DataStudioResultPanel, {
      props: { tab },
      global: {
        plugins: [ElementPlus],
        stubs: {
          DataStudioResultGrid: true,
          DataStudioValueViewer: true,
          DataStudioExportDialog: true
        },
        provide: {
          dataStudioQueryCtx: {
            tabStates,
            dataSources: ref([{ id: 7, clusterName: '生产 Doris' }]),
            getLiveDurationMs: () => 0,
            getStatementStatusTagType: () => 'success',
            getDisplayResultSets: () => [],
            isResultSetType: () => true,
            getResultSetCountText: () => '',
            getResultSetAlertType: () => 'info',
            getResultRowKeyPrefix: () => 't1::0',
            applyHistory,
            historyData: ref([
              {
                id: 101,
                sqlText: 'SELECT 1',
                spaceId: 1,
                spaceName: '销售分析',
                clusterId: 7,
                clusterName: '生产 Doris',
                databaseName: 'odw_acc_sp_sales',
                executionAccount: 'odw_sales_ro',
                executedAt: '2026-12-17T09:30:00',
                durationMs: 42
              }
            ]),
            historyPager: reactive({ pageNum: 1, pageSize: 15, total: 1 }),
            historyLoading: ref(false),
            getNumericColumns: () => [],
            setChartRef: vi.fn(),
            canRenderChart: () => false
          }
        }
      }
    })
    await flushPromises()

    const sourceEl = wrapper.find('[data-testid="history-source"]')
    expect(sourceEl.exists()).toBe(true)
    expect(sourceEl.text()).toBe('生产 Doris')
    expect(sourceEl.attributes('title')).toBe('生产 Doris (ID: 7)')
    expect(wrapper.find('[data-testid="history-login"]').text()).toBe('odw_sales_ro')
    wrapper.unmount()
  })
})
