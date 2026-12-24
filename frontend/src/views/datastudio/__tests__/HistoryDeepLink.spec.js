import { describe, it, expect, beforeEach, vi } from 'vitest'
import { createApp, reactive, ref } from 'vue'
import {
  buildWorkspaceTabsStorageKey,
  useTabPersistence
} from '../composables/useTabPersistence'

const { warningMock, executeMock } = vi.hoisted(() => ({
  warningMock: vi.fn(),
  executeMock: vi.fn()
}))

vi.mock('element-plus', () => ({
  ElMessage: { warning: warningMock, error: vi.fn(), info: vi.fn() },
  ElMessageBox: { confirm: vi.fn(() => Promise.resolve()), prompt: vi.fn() }
}))
vi.mock('@/api/query', () => ({
  dataQueryApi: { analyze: vi.fn(), execute: executeMock, history: vi.fn().mockResolvedValue({ records: [], total: 0 }), stop: vi.fn() }
}))

import { useQueryExecution } from '../composables/useQueryExecution'

function withSetup(composable) {
  let result
  const app = createApp({
    setup() {
      result = composable()
      return () => null
    }
  })
  app.mount(document.createElement('div'))
  return { result, unmount: () => app.unmount() }
}

describe('HistoryDeepLink (restore workspace + append query without clobbering draft or auto-running)', () => {
  beforeEach(() => {
    localStorage.clear()
    warningMock.mockReset()
    executeMock.mockReset()
  })

  it('flushes unsaved draft immediately on leave, restores it, and appends recovered query in a new tab without executing (A2/A4)', () => {
    const key = buildWorkspaceTabsStorageKey({ user: { userId: '42' }, spaceId: '1' })
    const createTabState = (table) => ({
      table: { ...table },
      query: { sql: '', sourceId: table.sourceId || '', dbName: table.dbName || '', limit: 200, selectionText: '', hasSelection: false },
      queryResult: { resultSets: [], columns: [], rows: [] },
      queryLoading: false,
      queryCancelable: false,
      queryStopping: false,
      queryTiming: { startedAt: 0, elapsedMs: 0 }
    })

    // 1. 在 Studio 编辑未保存草稿（尚未等到 250ms 防抖），离开前立即刷盘
    const openTabs1 = ref([{ id: 'q-draft', kind: 'query', tableName: '草稿1', dbName: 'dw', sourceId: '1' }])
    const activeTab1 = ref('q-draft')
    const tabStates1 = reactive({ 'q-draft': createTabState({ dbName: 'dw', sourceId: '1' }) })
    tabStates1['q-draft'].query.sql = 'SELECT * FROM unsaved_draft_table'
    const persist1 = useTabPersistence({
      openTabs: openTabs1,
      activeTab: activeTab1,
      tabStates: tabStates1,
      queryTabCounter: ref(2),
      createTabState,
      storageKey: key
    })
    persist1.flushPersistTabs(key)

    // 2. 返回 Studio（模拟从首页点击历史查询 /datastudio?spaceId=1&historyId=77）
    const openTabs2 = ref([])
    const activeTab2 = ref('')
    const tabStates2 = reactive({})
    const persist2 = useTabPersistence({
      openTabs: openTabs2,
      activeTab: activeTab2,
      tabStates: tabStates2,
      queryTabCounter: ref(1),
      createTabState,
      storageKey: key
    })
    expect(persist2.restoreTabsFromStorage()).toBe(true)
    expect(tabStates2['q-draft'].query.sql).toBe('SELECT * FROM unsaved_draft_table')

    const loadSchemas = vi.fn()
    const syncRouteWithTab = vi.fn()
    const { result: exec, unmount } = withSetup(() =>
      useQueryExecution({
        clusterId: ref('1'),
        activeSource: ref('1'),
        activeSchema: reactive({}),
        schemaStore: reactive({}),
        dataSources: ref([{ id: 1, clusterName: '生产' }, { id: 2, clusterName: '分析' }]),
        spaces: { currentSpaceId: '1' },
        tabStates: tabStates2,
        openTabs: openTabs2,
        activeTab: activeTab2,
        loadSchemas,
        loadTables: vi.fn(),
        syncRouteWithTab,
        disposeChart: vi.fn(),
        applyDefaultChartSelection: vi.fn(),
        syncResultPaneLayout: vi.fn(),
        createTabState,
        getTabInsertIndex: () => openTabs2.value.length
      })
    )

    const newTabId = exec.openRecoveredQueryTab({
      ref: { type: 'QUERY_HISTORY', id: '77', spaceId: '1' },
      clusterId: '2',
      database: 'ads',
      sql: 'SELECT COUNT(*) FROM ads.orders_daily'
    })

    // 原草稿完好保留，新标签追加并激活，且未触发任何执行
    expect(openTabs2.value).toHaveLength(2)
    expect(tabStates2['q-draft'].query.sql).toBe('SELECT * FROM unsaved_draft_table')
    expect(activeTab2.value).toBe(newTabId)
    expect(tabStates2[newTabId].query.sql).toBe('SELECT COUNT(*) FROM ads.orders_daily')
    expect(tabStates2[newTabId].query.sourceId).toBe('2')
    expect(tabStates2[newTabId].query.dbName).toBe('ads')
    expect(loadSchemas).toHaveBeenCalledWith('2')
    expect(executeMock).not.toHaveBeenCalled()
    unmount()
  })

  it('warns and leaves source empty when recovered query datasource is unavailable in space', () => {
    const openTabs = ref([])
    const activeTab = ref('')
    const tabStates = reactive({})
    const { result: exec, unmount } = withSetup(() =>
      useQueryExecution({
        clusterId: ref('1'),
        activeSource: ref('1'),
        activeSchema: reactive({}),
        schemaStore: reactive({}),
        dataSources: ref([{ id: 1, clusterName: '生产' }]),
        spaces: { currentSpaceId: '1' },
        tabStates,
        openTabs,
        activeTab,
        loadSchemas: vi.fn(),
        loadTables: vi.fn(),
        syncRouteWithTab: vi.fn(),
        disposeChart: vi.fn(),
        applyDefaultChartSelection: vi.fn(),
        syncResultPaneLayout: vi.fn()
      })
    )

    const id = exec.openRecoveredQueryTab({
      clusterId: '999',
      database: 'gone_db',
      sql: 'SELECT 1'
    })
    expect(warningMock).toHaveBeenCalledWith(expect.stringContaining('原数据源当前不可用'))
    expect(tabStates[id].query.sql).toBe('SELECT 1')
    expect(tabStates[id].query.sourceId).toBe('')
    expect(executeMock).not.toHaveBeenCalled()
    unmount()
  })
})
