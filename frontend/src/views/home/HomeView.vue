<template>
  <div class="home-container">
    <section v-if="!noSpaces" class="home-hero">
      <h2 class="home-hero-title">你好，{{ displayName }}</h2>
      <GlobalSearch ref="heroSearchRef" variant="hero" :show-submit="true" placeholder="搜索表、工作流、任务  ⌘K" />
      <div v-if="!spaces.failed && visibleSpaces.length" class="quick-actions">
        <button type="button" class="quick-action-btn" data-testid="quick-catalog" @click="router.push('/catalog')">浏览数据目录</button>
        <button type="button" class="quick-action-btn" data-testid="quick-new-query" @click="triggerQuickAction('query')">新建查询</button>
        <button v-if="developableSpaces.length" type="button" class="quick-action-btn" data-testid="quick-create-workflow" @click="triggerQuickAction('workflow')">创建工作流</button>
      </div>
    </section>

    <div v-if="spaces.failed" class="state-card state-card--error" data-testid="spaces-error">
      <p>空间列表加载失败，请重试。</p>
      <el-button type="primary" size="small" @click="retrySpaces">重试</el-button>
    </div>

    <div v-else-if="noSpaces" class="state-card state-card--empty" data-testid="no-spaces-empty">
      <div class="empty-ico" aria-hidden="true">
        <svg viewBox="0 0 24 24" width="24" height="24" fill="none" stroke="currentColor" stroke-width="1.8"><path d="M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z" stroke-linejoin="round" /></svg>
      </div>
      <h3>你还没有加入任何空间，请联系空间管理员</h3>
      <p class="state-sub">加入空间后即可使用全局搜索、数据目录、数据开发和工作流调度。</p>
      <router-link to="/my-access"><el-button type="primary" size="small">查看我的权限</el-button></router-link>
    </div>

    <template v-else-if="visibleSpaces.length">
      <div class="home-two-col">
        <section class="home-section" data-testid="recent-section">
          <div class="sec-head"><h3 class="sec-title">最近访问</h3><router-link class="text-link" to="/me/recent">查看全部</router-link></div>
          <div class="surface-box">
            <div v-if="sec.recent.error" class="box-state box-state--error">
              <span>最近访问加载失败</span><button type="button" class="text-link" @click="loadRecent">重试</button>
            </div>
            <div v-else-if="sec.recent.loading && !recents.length" class="box-state">加载中…</div>
            <div v-else-if="recents.length" class="item-list">
              <div v-for="item in recents" :key="refKey(item.ref)" class="item-row" data-testid="recent-item" @click="openObject(item.ref)">
                <div class="item-row-left">
                  <span class="type-ico" :class="typeClass(item.ref?.type)">{{ typeShort(item.ref?.type) }}</span>
                  <div class="item-text">
                    <div class="item-name">{{ formatObjectTitle(item) }}</div>
                    <div class="item-sub">
                      <span v-if="item.spaceName" class="tag tag-gray">{{ item.spaceName }}</span>
                      <span>{{ item.sub || typeFull(item.ref?.type) }}</span>
                    </div>
                  </div>
                </div>
                <div class="item-row-right">{{ formatTime(item.time) }}</div>
              </div>
            </div>
            <div v-else class="box-state">暂无最近访问记录</div>
          </div>
        </section>

        <section class="home-section" data-testid="favorites-section">
          <div class="sec-head"><h3 class="sec-title">我的收藏</h3><router-link class="text-link" to="/me/favorites">查看全部</router-link></div>
          <div class="surface-box">
            <div v-if="sec.favorite.error" class="box-state box-state--error">
              <span>我的收藏加载失败</span><button type="button" class="text-link" @click="loadFavorites">重试</button>
            </div>
            <div v-else-if="sec.favorite.loading && !favorites.length" class="box-state">加载中…</div>
            <div v-else-if="favorites.length" class="item-list">
              <div v-for="item in favorites" :key="refKey(item.ref)" class="item-row" data-testid="favorite-item" @click="openObject(item.ref)">
                <div class="item-row-left">
                  <span class="type-ico" :class="typeClass(item.ref?.type)">{{ typeShort(item.ref?.type) }}</span>
                  <div class="item-text">
                    <div class="item-name">{{ formatObjectTitle(item) }}</div>
                    <div class="item-sub">
                      <span v-if="item.spaceName" class="tag tag-gray">{{ item.spaceName }}</span>
                      <span>{{ typeFull(item.ref?.type) }}</span>
                    </div>
                  </div>
                </div>
                <div class="item-row-right">
                  <span>{{ formatTime(item.time) }}</span>
                  <FavoriteButton :object-ref="item.ref" :model-value="true" @error="onFavoriteError" />
                </div>
              </div>
            </div>
            <div v-else class="box-state">暂无收藏。在搜索结果或对象详情点击 ☆ 即可收藏</div>
          </div>
        </section>
      </div>

    </template>

    <!-- 待处理放在链外：没加入任何空间的平台管理员也有备份失败、容量这类平台级待处理 -->
      <section v-if="showPending && !spaces.failed" class="home-section" data-testid="pending-section">
        <div class="sec-head">
          <h3 class="sec-title">待处理</h3>
          <router-link class="text-link" to="/me/pending" data-testid="pending-view-all">
            {{ pendingTotal > 5 ? `查看全部 (${pendingTotal})` : '查看全部' }}
          </router-link>
        </div>
        <div v-if="sec.pending.error" class="surface-box box-state box-state--error" data-testid="pending-error">
          <span>待处理加载失败，请重试</span><button type="button" class="text-link" @click="loadPending">重试</button>
        </div>
        <div v-else-if="sec.pending.loading && !pendingItems.length" class="surface-box box-state">加载中…</div>
        <div v-else-if="pendingItems.length" class="todo-list">
          <div v-for="td in pendingItems" :key="td.key" class="todo-item" data-testid="pending-item" @click="openPending(td)">
            <div class="todo-main">
              <span class="todo-dot" :class="pendingSeverity(td.category, td.key)" />
              <div class="item-text">
                <div class="todo-title">
                  <span v-if="pendingQualityLabel(td.category)" class="tag" :class="td.category === 'QUALITY_STRONG' ? 'tag-red' : 'tag-orange'">
                    {{ pendingQualityLabel(td.category) }}
                  </span>
                  <span>{{ td.title }}</span>
                  <span v-if="td.spaceName" class="tag tag-gray">{{ td.spaceName }}</span>
                </div>
                <div class="todo-desc">{{ formatPendingDesc(td) }}</div>
              </div>
            </div>
            <el-button size="small" @click.stop="openPending(td)">{{ td.actionLabel || '去处理' }}</el-button>
          </div>
        </div>
        <div v-else class="surface-box box-state box-state--ok">当前没有待处理异常，一切运行平稳</div>
      </section>

    <template v-if="!spaces.failed && visibleSpaces.length">
      <section class="home-section" data-testid="spaces-section">
        <div class="sec-head"><h3 class="sec-title">我的空间</h3></div>
        <div class="space-grid">
          <div v-for="sp in visibleSpaces" :key="String(sp.id)" class="space-card" data-testid="space-card">
            <div class="space-card-top">
              <div class="space-card-name">{{ sp.name }}</div>
              <span class="tag" :class="roleTagClass(sp.role)">{{ spaceRoles[sp.role] || sp.role }}</span>
            </div>
            <div class="space-card-status">
              <span v-if="canWriteSpace(sp) && sec.pending.error" class="tag tag-orange">待处理状态加载失败</span>
              <span v-else-if="spacePendingCount(sp.id) > 0" class="tag tag-red">{{ spacePendingCount(sp.id) }} 项未解决异常</span>
              <span v-else class="tag tag-green">无未解决异常</span>
            </div>
            <div class="space-card-actions">
              <el-button size="small" @click="goSpaceTarget(sp.id, '/datastudio')">进入数据开发</el-button>
              <el-button size="small" @click="goSpaceTarget(sp.id, '/workflows')">查看工作流</el-button>
              <el-button v-if="sp.role === 'ADMIN'" size="small" data-testid="space-settings-btn" @click="goSpaceTarget(sp.id, '/settings', { tab: 'members' })">空间设置</el-button>
            </div>
          </div>
        </div>
      </section>
    </template>

    <section v-if="authStore.isAdmin" class="home-section" data-testid="platform-section">
      <div class="sec-head"><h3 class="sec-title">平台状态</h3></div>
      <div v-if="sec.platform.error" class="surface-box box-state box-state--error" data-testid="platform-error">
        <span>平台状态加载失败，请重试</span><button type="button" class="text-link" @click="loadPlatformStatus">重试</button>
      </div>
      <div v-else-if="sec.platform.loading && !platformStatus" class="surface-box box-state">加载中…</div>
      <div v-else-if="platformStatus" class="platform-grid">
        <div v-for="card in platformCards" :key="card.key" class="health-card" :data-testid="`platform-card-${card.key}`" @click="router.push(card.target)">
          <div class="health-top">
            <span>{{ card.title }}</span>
            <span class="tag" :class="card.tagClass">{{ card.badge }}</span>
          </div>
          <div class="health-desc">{{ card.desc }}</div>
        </div>
      </div>
    </section>

    <el-dialog v-model="pickerVisible" :title="pickerKind === 'workflow' ? '选择工作流所在空间' : '选择查询所在空间'" width="400px">
      <div class="picker-list">
        <button v-for="sp in pickerOptions" :key="String(sp.id)" type="button" class="picker-item" data-testid="space-picker-option" @click="confirmQuickSpace(sp.id)">
          <span>{{ sp.name }}</span>
          <span class="tag" :class="roleTagClass(sp.role)">{{ spaceRoles[sp.role] || sp.role }}</span>
        </button>
      </div>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, inject, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import GlobalSearch from '@/components/GlobalSearch.vue'
import FavoriteButton from '@/components/FavoriteButton.vue'
import { notifyError } from '@/utils/errorNotification'
import { personalObjectsApi, onFavoriteChanged } from '@/api/personalObjects'
import { notificationsApi, formatNotificationTime } from '@/api/notifications'
import { getPlatformStatus } from '@/api/overview'
import { isDemoMode } from '@/demo/runtime'
import { useAuthStore } from '@/stores/auth'
import { canWriteSpace, spaceRoles, useSpaceStore } from '@/stores/spaces'
import { objectLocation, refKey } from '@/utils/objectLocation'
import { PORTAL_SEARCH_FOCUS_KEY } from '@/utils/portalSearchFocus'

const POLL_MS = 60_000
const TYPE_SHORT = { TABLE: '表', WORKFLOW: '流程', TASK: '任务', QUERY_HISTORY: '查询' }
const TYPE_FULL = { TABLE: '数据表', WORKFLOW: '工作流', TASK: '任务', QUERY_HISTORY: '查询历史' }

const router = useRouter(), authStore = useAuthStore(), spaces = useSpaceStore()
const searchFocusRegistry = inject(PORTAL_SEARCH_FOCUS_KEY, null)

const heroSearchRef = ref(null)
const recents = ref([]), favorites = ref([]), pendingItems = ref([]), pendingTotal = ref(0), pendingBySpace = ref({}), platformStatus = ref(null)
const pickerVisible = ref(false), pickerKind = ref('query')
const sec = reactive({
  recent: { loading: false, error: false, seq: 0 },
  favorite: { loading: false, error: false, seq: 0 },
  pending: { loading: false, error: false, seq: 0 },
  platform: { loading: false, error: false, seq: 0 }
})

const activeCtrls = new Set()
let pollTimer = null, unsubFav = null

const displayName = computed(() => authStore.currentUser?.nickname || authStore.currentUser?.username || (isDemoMode ? '演示用户' : '用户'))
const visibleSpaces = computed(() => (isDemoMode && !spaces.items.length ? [{ id: 1, name: '演示空间', role: 'VIEWER' }] : spaces.items))
const noSpaces = computed(() => !isDemoMode && spaces.loaded && !spaces.failed && !visibleSpaces.value.length)
const developableSpaces = computed(() => visibleSpaces.value.filter((s) => canWriteSpace(s)))
const pickerOptions = computed(() => (pickerKind.value === 'workflow' ? developableSpaces.value : visibleSpaces.value))

const typeShort = (t) => TYPE_SHORT[t] || t || ''
const typeFull = (t) => TYPE_FULL[t] || t || ''
const typeClass = (t) => `type-${String(t || '').toLowerCase()}`
const formatObjectTitle = (i) => (i?.ref?.type === 'TABLE' && i.db ? `${i.db}.${i.name}` : i?.name || '')
const formatTime = (v) => (v ? formatNotificationTime(v).slice(5) : '')
const roleTagClass = (r) => (r === 'ADMIN' ? 'tag-purple' : r === 'DEVELOPER' ? 'tag-blue' : 'tag-gray')
// 平台管理员没加入空间也有备份失败、容量这类平台级待处理
const showPending = computed(() => developableSpaces.value.length > 0 || authStore.isAdmin)
const pendingQualityLabel = c => ({ QUALITY_STRONG: '强规则', QUALITY_WEAK: '弱规则' })[c]
// 备份容量预警是提醒（橙），备份失败是故障（红），与原型 01 一致
const pendingSeverity = (c, key = '') => (c === 'BACKUP' ? (key === 'BACKUP:capacity' ? 'medium' : 'high')
  : (c === 'QUALITY_STRONG' || c === 'RUN_FAILED' || c === 'RO_ISOLATION' || c === 'SOURCE_SYNC' ? 'high' : 'medium'))
const spacePendingCount = (id) => Number(pendingBySpace.value?.[String(id)] || 0)
const formatPendingDesc = (i) => [i.summary, formatNotificationTime(i.openedAt)].filter(Boolean).join(' · ')
const abortAll = () => { activeCtrls.forEach((c) => c.abort()); activeCtrls.clear() }
const isCanceled = (e) => e?.name === 'AbortError' || e?.code === 'ERR_CANCELED'

async function runSection(name, fetcher, onSuccess) {
  const s = sec[name]
  const seq = ++s.seq
  const ctrl = new AbortController()
  activeCtrls.add(ctrl)
  s.loading = true; s.error = false
  try {
    const data = await fetcher(ctrl.signal)
    if (seq === s.seq) onSuccess(data)
  } catch (err) {
    if (seq === s.seq && !isCanceled(err)) s.error = true
  } finally {
    activeCtrls.delete(ctrl)
    if (seq === s.seq) s.loading = false
  }
}

const loadRecent = () => {
  if (!visibleSpaces.value.length) { recents.value = []; sec.recent.error = false; return }
  return runSection('recent', (sig) => personalObjectsApi.list('recent', 10, sig), (rows) => { recents.value = Array.isArray(rows) ? rows : [] })
}
const loadFavorites = () => {
  if (!visibleSpaces.value.length) { favorites.value = []; sec.favorite.error = false; return }
  return runSection('favorite', (sig) => personalObjectsApi.list('favorite', 10, sig), (rows) => { favorites.value = Array.isArray(rows) ? rows : [] })
}
const loadPending = () => {
  if (!showPending.value) { pendingItems.value = []; pendingTotal.value = 0; pendingBySpace.value = {}; sec.pending.error = false; return }
  return runSection('pending', (sig) => notificationsApi.listPending({ page: 1, size: 5 }, { signal: sig, errorNotification: 'silent', skipAuthRefresh: true }), (d) => {
    pendingItems.value = Array.isArray(d?.items) ? d.items : []
    pendingTotal.value = Number(d?.total || 0)
    pendingBySpace.value = d?.bySpace && typeof d.bySpace === 'object' ? d.bySpace : {}
  })
}
const loadPlatformStatus = () => {
  if (!authStore.isAdmin) { platformStatus.value = null; sec.platform.error = false; return }
  return runSection('platform', (sig) => getPlatformStatus({ signal: sig, errorNotification: 'silent', skipAuthRefresh: true }), (d) => { platformStatus.value = d || null })
}

function loadAllData() {
  if (!authStore.currentUser?.userId && !isDemoMode) return
  void loadRecent(); void loadFavorites(); void loadPending(); void loadPlatformStatus()
}

async function retrySpaces() { await spaces.refresh(); loadAllData() }
const openObject = (refObj) => { const loc = objectLocation(refObj); if (loc) router.push(loc) }
const openPending = (item) => { const loc = objectLocation(item.ref, { category: item.category, historyId: item.historyId }); if (loc) router.push(loc) }
const onFavoriteError = (err) => notifyError(err, { fallback: '收藏状态更新失败，请重试' })
const goSpaceTarget = (spaceId, path, extra = {}) => { spaces.remember(String(spaceId)); router.push({ path, query: { ...extra, spaceId: String(spaceId) } }) }

function navigateQuickAction(kind, spaceId) {
  const sid = String(spaceId)
  spaces.remember(sid)
  router.push(kind === 'workflow' ? { path: '/workflows', query: { spaceId: sid, createWorkflow: '1' } } : { path: '/datastudio', query: { spaceId: sid, newQuery: '1' } })
}

function triggerQuickAction(kind) {
  const eligible = kind === 'workflow' ? developableSpaces.value : visibleSpaces.value
  if (!eligible.length) return
  const cur = spaces.current
  if (cur && eligible.some((s) => String(s.id) === String(cur.id))) { navigateQuickAction(kind, cur.id); return }
  if (eligible.length === 1) { navigateQuickAction(kind, eligible[0].id); return }
  pickerKind.value = kind; pickerVisible.value = true
}

const confirmQuickSpace = (spaceId) => { pickerVisible.value = false; navigateQuickAction(pickerKind.value, spaceId) }

function formatSectionCard(key, title, section, target, { okUnit, untestedHint, unconfiguredHint, timeLabel }) {
  if (!section || section.state === 'UNCONFIGURED') return { key, title, target, tagClass: 'tag-gray', badge: '未配置', desc: unconfiguredHint }
  const timeText = section.asOf ? `${timeLabel} ${formatTime(section.asOf)}` : ''
  if (section.state === 'FAILED') return { key, title, target, tagClass: 'tag-red', badge: `${section.failedCount} 项异常`, desc: [okUnit(section), timeText].filter(Boolean).join(' · ') }
  if (section.state === 'UNTESTED') return { key, title, target, tagClass: 'tag-orange', badge: section.okCount > 0 ? `${section.untestedCount} 项未测` : '未测试', desc: [section.okCount > 0 ? okUnit(section) : untestedHint, timeText].filter(Boolean).join(' · ') }
  return { key, title, target, tagClass: 'tag-green', badge: `正常 ${section.okCount}/${section.totalCount}`, desc: timeText || '最近实测通过' }
}

// 占比算法与备份设置页、空间备份记录页一致（四舍五入的整数百分比）
const GB = 1024 ** 3
const fmtBackupGb = b => { const v = (Number(b) || 0) / GB; return (Number.isInteger(v) ? v : Math.round(v * 10) / 10).toLocaleString() }
function formatBackupCard(backup) {
  const target = { path: '/settings', query: { tab: 'backup' } }
  if (!backup || backup.state === 'UNCONFIGURED') return { key: 'backup', title: '数据备份', target, tagClass: 'tag-gray', badge: '未配置', desc: '尚未配置数据备份' }
  const pct = backup.capBytes > 0 ? Math.min(999, Math.round(backup.usedBytes * 100 / backup.capBytes)) : 0
  const usage = `已用 ${fmtBackupGb(backup.usedBytes)}/${fmtBackupGb(backup.capBytes)} GB（${pct}%）`
  const success = backup.asOf ? `最近成功 ${formatTime(backup.asOf)}` : '尚无成功备份'
  if (backup.failedCount > 0) return { key: 'backup', title: '数据备份', target, tagClass: 'tag-red', badge: `${backup.failedCount} 项失败 · 已用 ${pct}%`, desc: [success, usage].join(' · ') }
  if (pct >= 80) return { key: 'backup', title: '数据备份', target, tagClass: 'tag-orange', badge: `已用 ${pct}%`, desc: [success, usage].join(' · ') }
  return { key: 'backup', title: '数据备份', target, tagClass: 'tag-green', badge: `正常 · 已用 ${pct}%`, desc: [success, usage].join(' · ') }
}

const platformCards = computed(() => {
  const ps = platformStatus.value
  if (!ps) return []
  const backupCard = formatBackupCard(ps.backup)
  return [
    formatSectionCard('compute', '计算源连通性', ps.compute, { path: '/settings', query: { tab: 'compute' } }, { okUnit: (s) => `正常 ${s.okCount}/${s.totalCount}`, untestedHint: '尚未执行连通性测试', unconfiguredHint: '请前往配置计算源', timeLabel: '最近测试' }),
    formatSectionCard('metadata', '元数据采集', ps.metadata, { path: '/metadata-sync' }, { okUnit: (s) => `正常 ${s.okCount}/${s.totalCount}`, untestedHint: '尚未执行采集', unconfiguredHint: '请先配置计算源', timeLabel: '最近采集' }),
    formatSectionCard('scheduler', 'Dolphin 调度引擎', ps.scheduler, { path: '/settings', query: { tab: 'dolphin' } }, { okUnit: (s) => `正常 ${s.okCount}/${s.totalCount}`, untestedHint: '尚未执行连通性测试', unconfiguredHint: '请前往配置调度引擎', timeLabel: '最近测试' }),
    backupCard
  ]
})

const stopPolling = () => { if (pollTimer != null) { clearInterval(pollTimer); pollTimer = null } }
const startPolling = () => {
  stopPolling()
  if ((typeof document !== 'undefined' && document.visibilityState === 'hidden') || !authStore.currentUser?.userId) return
  pollTimer = setInterval(() => { if (showPending.value) void loadPending() }, POLL_MS)
}
const onVisibilityChange = () => { if (document.visibilityState === 'hidden') stopPolling(); else { if (showPending.value) void loadPending(); startPolling() } }

watch(() => [authStore.currentUser?.userId, authStore.isAdmin, spaces.items.map((s) => `${s.id}:${s.role}`).join(',')], () => {
  abortAll(); recents.value = []; favorites.value = []; pendingItems.value = []; pendingTotal.value = 0; pendingBySpace.value = {}; platformStatus.value = null
  loadAllData(); startPolling()
}, { immediate: true })

onMounted(() => {
  searchFocusRegistry?.register(() => heroSearchRef.value?.focus?.())
  unsubFav = onFavoriteChanged(({ ref: changedRef, favorite }) => {
    const key = refKey(changedRef)
    if (!key) return
    if (!favorite) favorites.value = favorites.value.filter((item) => refKey(item.ref) !== key)
    else if (!favorites.value.some((item) => refKey(item.ref) === key)) void loadFavorites()
  })
  document.addEventListener('visibilitychange', onVisibilityChange); startPolling()
})

onBeforeUnmount(() => {
  searchFocusRegistry?.unregister(); unsubFav?.(); stopPolling(); abortAll()
  document.removeEventListener('visibilitychange', onVisibilityChange)
})
</script>

<style scoped>
.home-container { max-width: 1200px; margin: 0 auto; padding: 6px 8px 32px; display: flex; flex-direction: column; gap: 22px; }
.home-hero { padding: 10px 0 4px; text-align: center; }
.home-hero-title { font-size: 20px; font-weight: 600; color: var(--odw-text-primary, #1a202c); margin: 0 0 14px; }
.quick-actions { margin-top: 12px; display: flex; justify-content: center; align-items: center; gap: 10px; flex-wrap: wrap; }
.quick-action-btn { display: inline-flex; align-items: center; gap: 6px; padding: 6px 14px; border-radius: 6px; border: 1px solid var(--odw-border, #e2e8f0); background: #fff; color: #303133; font-size: 13px; cursor: pointer; transition: all 0.15s; }
.quick-action-btn:hover { border-color: #409eff; color: #409eff; background: #ecf5ff; }
.state-card { background: #fff; border: 1px solid var(--odw-border, #e2e8f0); border-radius: 8px; padding: 28px 20px; text-align: center; display: flex; flex-direction: column; align-items: center; gap: 10px; }
.state-card h3 { margin: 0; font-size: 16px; color: var(--odw-text-primary, #1a202c); }
.state-card--error { border-color: #ffa39e; background: #fff1f0; color: #cf1322; }
.state-sub { margin: 0; font-size: 13px; color: var(--odw-text-secondary, #718096); }
.sec-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; margin-bottom: 10px; }
.sec-title { margin: 0; font-size: 14px; font-weight: 600; color: var(--odw-text-primary, #1a202c); }
.text-link { border: none; background: transparent; color: #409eff; font-size: 12.5px; cursor: pointer; text-decoration: none; padding: 0; }
.text-link:hover { text-decoration: underline; }
.state-card--empty { max-width: 560px; margin: 40px auto; padding: 44px 24px; text-align: center; }
.empty-ico { width: 56px; height: 56px; margin: 0 auto 14px; border-radius: 50%; background: #edf2f7; color: #718096; display: flex; align-items: center; justify-content: center; }
.home-two-col { display: grid; grid-template-columns: 1fr 1fr; gap: 16px; }
.surface-box { background: #fff; border: 1px solid var(--odw-border, #e2e8f0); border-radius: 8px; overflow: hidden; }
.box-state { padding: 22px 16px; text-align: center; font-size: 13px; color: var(--odw-text-secondary, #718096); display: flex; align-items: center; justify-content: center; gap: 8px; }
.box-state--error { color: #cf1322; }
.box-state--ok { color: #389e0d; }
.item-list { display: flex; flex-direction: column; padding: 4px 0; }
.item-row { display: flex; align-items: center; justify-content: space-between; gap: 10px; padding: 8px 12px; cursor: pointer; transition: background 0.15s; }
.item-row:hover { background: #f8fafc; }
.item-row + .item-row { border-top: 1px solid #f1f5f9; }
.item-row-left { display: flex; align-items: center; gap: 9px; min-width: 0; flex: 1; }
.item-text { min-width: 0; flex: 1; }
.item-name { font-size: 13.5px; font-weight: 500; color: var(--odw-text-primary, #1a202c); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.item-sub { font-size: 12px; color: var(--odw-text-secondary, #718096); display: flex; align-items: center; gap: 6px; margin-top: 2px; }
.item-row-right { display: flex; align-items: center; gap: 8px; flex: none; font-size: 12px; color: var(--odw-text-secondary, #718096); }
.type-ico { width: 28px; height: 26px; border-radius: 6px; display: inline-flex; align-items: center; justify-content: center; flex: none; font-size: 11px; font-weight: 600; }
.type-table { background: #e8f4fd; color: #1890ff; }
.type-workflow { background: #f0f5ff; color: #2f54eb; }
.type-task { background: #f9f0ff; color: #722ed1; }
.type-query_history { background: #e6fffb; color: #08979c; }
.todo-list { display: flex; flex-direction: column; gap: 8px; }
.todo-item { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 11px 14px; border-radius: 8px; border: 1px solid var(--odw-border, #e2e8f0); background: #fff; cursor: pointer; transition: border-color 0.15s, background 0.15s; }
.todo-item:hover { border-color: #b3d8ff; background: #f8fbff; }
.todo-main { display: flex; align-items: flex-start; gap: 10px; min-width: 0; flex: 1; }
.todo-dot { width: 8px; height: 8px; border-radius: 50%; flex: none; margin-top: 6px; }
.todo-dot.high { background: #f5222d; }
.todo-dot.medium { background: #fa8c16; }
.todo-title { font-size: 13.5px; font-weight: 500; color: var(--odw-text-primary, #1a202c); display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.todo-desc { font-size: 12px; color: var(--odw-text-secondary, #718096); margin-top: 3px; }
.space-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 14px; }
.space-card { background: #fff; border: 1px solid var(--odw-border, #e2e8f0); border-radius: 8px; padding: 16px; display: flex; flex-direction: column; gap: 12px; transition: box-shadow 0.2s, border-color 0.2s; }
.space-card:hover { border-color: #cbd5e1; box-shadow: 0 3px 10px rgba(44, 82, 130, 0.08); }
.space-card-top { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.space-card-name { font-size: 15px; font-weight: 600; color: var(--odw-text-primary, #1a202c); }
.space-card-status { font-size: 12px; }
.space-card-actions { display: flex; flex-wrap: wrap; gap: 8px; padding-top: 8px; border-top: 1px solid #ebeef5; }
.platform-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; }
.health-card { padding: 14px; border: 1px solid var(--odw-border, #e2e8f0); border-radius: 8px; background: #fff; cursor: pointer; transition: border-color 0.15s, background 0.15s; }
.health-card:hover { border-color: #409eff; background: #f8fbff; }
.health-top { display: flex; align-items: center; justify-content: space-between; gap: 8px; margin-bottom: 6px; font-weight: 600; font-size: 13.5px; }
.health-desc { font-size: 12px; color: var(--odw-text-secondary, #718096); }
.tag { display: inline-flex; align-items: center; padding: 1px 7px; border-radius: 4px; font-size: 12px; line-height: 18px; border: 1px solid transparent; white-space: nowrap; }
.tag-blue { color: #2b6cb0; background: #ebf8ff; border-color: #bee3f8; }
.tag-gray { color: #4a5568; background: #edf2f7; border-color: #e2e8f0; }
.tag-green { color: #389e0d; background: #f6ffed; border-color: #b7eb8f; }
.tag-orange { color: #d46b08; background: #fff7e6; border-color: #ffd591; }
.tag-red { color: #cf1322; background: #fff1f0; border-color: #ffa39e; }
.tag-purple { color: #531dab; background: #f9f0ff; border-color: #d3adf7; }
.picker-list { display: flex; flex-direction: column; gap: 8px; }
.picker-item { display: flex; align-items: center; justify-content: space-between; padding: 10px 12px; border: 1px solid var(--odw-border, #e2e8f0); border-radius: 6px; background: #fff; cursor: pointer; font-size: 13.5px; }
.picker-item:hover { border-color: #409eff; background: #f8fbff; }
@media (max-width: 960px) { .home-two-col { grid-template-columns: 1fr; } .space-grid, .platform-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@media (max-width: 600px) { .space-grid, .platform-grid { grid-template-columns: 1fr; } }
</style>
