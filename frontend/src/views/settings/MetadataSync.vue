<template>
  <div ref="rootRef" class="metadata-sync">
    <el-alert v-if="sourceLoadError" :title="sourceLoadError" type="error" :closable="false"><el-button text @click="initialize">重新加载计算源</el-button></el-alert>
    <template v-if="!showDetail">
      <el-empty v-if="!isAdmin && !manageableSpaceIds.length && !loading" description="没有元数据采集的访问权限" />
      <template v-if="isAdmin">
      <div class="collection-list-heading">
        <div>
          <h2>计算源</h2>
          <p class="section-description">Doris 计算源用平台账号采集，管理采集计划、可见范围与运行记录。</p>
        </div>
        <span class="list-count">共 {{ clusters.length }} 个计算源</span>
      </div>
      <div class="collection-toolbar">
        <el-input v-model="searchKeyword" clearable placeholder="搜索计算源名称 / 平台账号" aria-label="搜索计算源" />
        <el-select v-if="sourceTypes.length > 1" v-model="sourceTypeFilter" clearable placeholder="全部计算源类型" aria-label="计算源类型">
          <el-option v-for="type in sourceTypes" :key="type" :label="type" :value="type" />
        </el-select>
        <el-button :loading="loading" @click="initialize">刷新列表</el-button>
      </div>
      <el-table v-loading="loading" :data="filteredSources" :empty-text="clusters.length ? '没有匹配的计算源' : '尚无计算源，请先在管理中心创建'" class="collection-source-table">
        <el-table-column label="计算源" min-width="210">
          <template #default="{ row }">
            <el-button link type="primary" @click="openCollection(row)">{{ row.clusterName }}</el-button>
            <div class="source-address">{{ row.feHost }}:{{ row.fePort }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="sourceType" label="类型" min-width="100" />
        <el-table-column prop="username" label="平台账号" min-width="160" show-overflow-tooltip />
        <el-table-column label="采集计划" min-width="200">
          <template #default="{ row }">
            <span>{{ row.autoSync === 1 ? '周期采集' : '按需执行' }}</span>
            <div v-if="row.autoSync === 1" class="source-address">{{ row.syncCron }}</div>
          </template>
        </el-table-column>
        <el-table-column label="计算源状态" width="110">
          <template #default="{ row }"><el-tag :type="row.status === 'active' ? 'success' : 'info'" size="small">{{ row.status === 'active' ? '已启用' : '已停用' }}</el-tag></template>
        </el-table-column>
        <el-table-column label="操作" width="190" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openCollection(row)">配置采集</el-button>
            <el-button link type="primary" @click="openSyncHistory(row)">运行记录</el-button>
          </template>
        </el-table-column>
      </el-table>
      </template>
      <section v-if="isAdmin || manageableSpaceIds.length" :class="['space-source-section', { 'space-source-section--solo': !isAdmin }]" aria-labelledby="space-source-title">
        <div class="collection-list-heading">
          <div>
            <h2 id="space-source-title">空间数据源</h2>
            <p class="section-description">空间接入的 MySQL / PostgreSQL 用只读账号采集：保存后自动采集一次，之后每天采集。</p>
          </div>
          <div class="space-source-actions">
            <el-select v-model="spaceFilter" clearable placeholder="全部空间" aria-label="按空间筛选" style="width: 200px">
              <el-option v-for="space in spaceOptions" :key="space.id" :label="space.name" :value="space.id" />
            </el-select>
            <el-button :loading="spaceSourcesLoading" @click="loadSpaceSources">刷新</el-button>
          </div>
        </div>
        <el-alert v-if="spaceSourcesFailed" title="空间数据源加载失败" type="error" :closable="false" show-icon>
          <el-button text @click="loadSpaceSources">重试</el-button>
        </el-alert>
        <el-table v-else v-loading="spaceSourcesLoading" :data="filteredSpaceSources" :row-class-name="spaceSourceRowClass" empty-text="暂无空间数据源" data-testid="space-source-table">
          <el-table-column prop="name" label="数据源" min-width="180">
            <template #default="{ row }">
              <span>{{ row.name }}</span>
              <div class="source-address">{{ row.feHost }}:{{ row.fePort }}</div>
            </template>
          </el-table-column>
          <el-table-column prop="sourceType" label="类型" width="110" />
          <el-table-column prop="spaceName" label="所在空间" min-width="140" />
          <el-table-column label="采集计划" min-width="160">
            <template #default="{ row }">
              <span>{{ row.autoSync === 1 ? '每天采集' : '按需执行' }}</span>
              <div v-if="row.autoSync === 1" class="source-address">{{ row.syncCron }}</div>
            </template>
          </el-table-column>
          <el-table-column label="最近采集" min-width="200">
            <template #default="{ row }">
              <template v-if="row.lastSync">
                <el-tag :type="row.lastSync.status === 'SUCCESS' ? 'success' : row.lastSync.status === 'PARTIAL' ? 'warning' : 'danger'" size="small">{{ syncStatusText(row.lastSync.status) }}</el-tag>
                <span class="source-address sync-time">{{ formatTime(row.lastSync.finishedAt) }}</span>
                <div v-if="row.lastSync.errorSummary" class="source-address" :title="row.lastSync.errorSummary">{{ row.lastSync.errorSummary }}</div>
              </template>
              <span v-else class="source-address">尚未采集</span>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="110" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" :loading="collectingId === row.id" @click="collectSpaceSource(row)">立即采集</el-button>
            </template>
          </el-table-column>
        </el-table>
      </section>
    </template>
    <template v-else>
      <div class="collection-detail-heading">
        <el-button text :icon="ArrowLeft" :disabled="busy" @click="backToList">返回列表</el-button>
        <div v-if="source" class="collection-identity">
          <h2>{{ source.clusterName }}</h2>
          <el-tag size="small" type="info">{{ source.sourceType }}</el-tag>
          <el-tag v-if="source.status !== 'active'" size="small" type="warning">计算源已停用</el-tag>
        </div>
        <el-button v-if="source" class="pending-deletion-action" :disabled="busy" @click="openPendingDeletion(source)">待删除表</el-button>
      </div>
      <el-alert v-if="!source && !loading && !sourceLoadError" title="未找到该计算源，请返回列表重新选择" type="warning" :closable="false" />
      <el-tabs v-if="source" v-model="activeTab" class="collection-tabs">
        <el-tab-pane label="基本信息" name="basic" :disabled="busy">
          <section aria-labelledby="source-title" class="collection-section">
            <div class="section-heading">
              <h3 id="source-title">计算源信息</h3>
              <router-link :to="{ path: '/settings', query: { tab: 'compute', sourceId: source.id } }">修改计算源</router-link>
            </div>
            <el-descriptions :column="2" class="source-summary">
              <el-descriptions-item label="计算源名称">{{ source.clusterName }}</el-descriptions-item>
              <el-descriptions-item label="计算源类型">{{ source.sourceType }}</el-descriptions-item>
              <el-descriptions-item label="连接地址">{{ source.feHost }}:{{ source.fePort }}</el-descriptions-item>
              <el-descriptions-item label="平台账号">{{ source.username }}</el-descriptions-item>
            </el-descriptions>
            <p class="scope-note">预览、比对和采集均使用计算源平台账号。SQL 工作区使用当前空间角色对应的访问账号，可见范围可能不同。</p>
          </section>
          <section class="collection-section" aria-labelledby="schedule-title">
            <h3 id="schedule-title">采集计划</h3>
            <el-form label-width="100px" :disabled="busy" @submit.prevent="submitConfig">
              <el-form-item label="触发方式"><el-radio-group v-model="config.autoSync"><el-radio :label="0" :value="0">按需执行</el-radio><el-radio :label="1" :value="1">周期采集</el-radio></el-radio-group></el-form-item>
              <el-form-item label="采集 Cron"><el-input v-model="config.syncCron" :disabled="config.autoSync !== 1" placeholder="0 0 2 * * ?" /><span class="scope-note cron-help">秒 分 时 日 月 周，每次采集全部可见范围</span></el-form-item>
              <el-form-item><el-button type="primary" :loading="saving" :disabled="busy" @click="submitConfig">保存采集配置</el-button></el-form-item>
            </el-form>
          </section>
        </el-tab-pane>
        <el-tab-pane label="数据范围" name="scope" :disabled="busy">
          <div class="scope-toolbar">
            <span>平台账号 <strong>{{ source.username }}</strong></span>
            <el-button :disabled="busy" @click="refreshScope">刷新可见范围</el-button>
          </div>
          <section class="collection-section" aria-labelledby="scope-title">
            <h3 id="scope-title">本次采集范围</h3>
            <p class="section-description">选择本次手动采集的对象。此处的库表选择不会修改周期采集范围。</p>
            <el-form label-width="100px" :disabled="busy" @submit.prevent>
              <el-form-item label="采集范围">
                <el-radio-group v-model="scopeType" @change="auditResult = null">
                  <el-radio value="all" label="all">全部可见数据库</el-radio>
                  <el-radio value="database" label="database">指定数据库</el-radio>
                  <el-radio value="table" label="table">指定表</el-radio>
                </el-radio-group>
              </el-form-item>
              <el-form-item v-if="scopeType !== 'all'" label="数据库">
                <el-select :model-value="database" filterable placeholder="选择平台账号可见数据库" @change="changeDatabase">
                  <el-option v-for="name in databases" :key="name" :label="name" :value="name" />
                </el-select>
              </el-form-item>
              <el-form-item v-if="scopeType === 'table'" label="表">
                <el-select v-model="tableName" filterable placeholder="选择平台账号可见表" @change="auditResult = null">
                  <el-option v-for="item in tables" :key="item.tableName" :label="item.tableName" :value="item.tableName" />
                </el-select>
              </el-form-item>
            </el-form>
            <el-alert v-if="unavailable" :title="unavailable" :type="scopeLoading ? 'info' : 'warning'" :closable="false" show-icon />
            <p v-else class="scope-note">可见 {{ databases.length }} 个数据库<span v-if="database">，当前库可见 {{ tables.length }} 张表</span>。自动采集始终覆盖全部可见范围。</p>
            <div class="collection-actions">
              <el-button type="primary" :loading="running" :disabled="!!unavailable || busy" @click="confirmSync">开始采集</el-button>
              <el-button :loading="auditLoading" :disabled="!!unavailable || busy || scopeType !== 'all'" @click="auditMetadata">比对全源元数据</el-button>
            </div>
            <el-alert v-if="result" :type="result.status === 'SUCCESS' ? 'success' : result.status === 'FAILED' ? 'error' : 'warning'" :title="resultTitle" :closable="false" show-icon class="collection-result">
              <p v-if="result.message">{{ result.message }}</p>
              <el-button text @click="openSyncHistory(source)">查看采集历史</el-button>
            </el-alert>
            <p v-if="auditResult" class="audit-summary">最近比对 {{ auditResult.time }}：{{ auditResult.totalDifferences || 0 }} 处结构差异。
              <el-button text @click="differenceDialogVisible = true">查看比对详情</el-button>
              <span v-if="auditResult.errors?.length">{{ auditResult.errors.join('；') }}</span>
            </p>
          </section>
        </el-tab-pane>
        <el-tab-pane label="运行记录" name="history" :disabled="busy">
          <div class="history-toolbar">
            <span class="section-description">查看每次采集的状态、范围、耗时和变更明细。</span>
            <div class="history-toolbar-actions">
              <el-select
                v-model="syncHistoryStatusFilter"
                placeholder="全部状态"
                aria-label="运行状态筛选"
                data-testid="history-status-filter"
                style="width: 150px"
                @change="handleSyncHistoryStatusChange"
              >
                <el-option label="全部" value="" />
                <el-option label="仅异常" value="ABNORMAL" />
                <el-option label="失败" value="FAILED" />
                <el-option label="部分成功" value="PARTIAL" />
                <el-option label="成功" value="SUCCESS" />
              </el-select>
              <el-button :loading="syncHistoryLoading" @click="loadSyncHistory">刷新记录</el-button>
            </div>
          </div>
          <el-alert v-if="syncHistoryError" :title="syncHistoryError" type="error" :closable="false" show-icon />
          <el-table v-if="!syncHistoryError" v-loading="syncHistoryLoading" :data="syncHistoryList" :row-class-name="syncHistoryRowClass" data-testid="sync-history-table" border style="width: 100%">
            <el-table-column prop="startedAt" label="时间" min-width="170">
              <template #default="{ row }">{{ formatDateTime(row.startedAt) }}</template>
            </el-table-column>
            <el-table-column label="触发方式" min-width="100"><template #default="{ row }">{{ triggerLabels[row.triggerType] || row.triggerType }}</template></el-table-column>
            <el-table-column label="范围" min-width="90"><template #default="{ row }">{{ scopeLabels[row.scopeType] || row.scopeType }}</template></el-table-column>
            <el-table-column prop="scopeTarget" label="目标" min-width="180" show-overflow-tooltip />
            <el-table-column prop="status" label="状态" min-width="100">
              <template #default="{ row }">
                <el-tag :type="getSyncStatusTagType(row.status)" size="small">{{ statusLabels[row.status] || row.status }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="耗时" min-width="90">
              <template #default="{ row }">{{ formatDuration(row.durationMs) }}</template>
            </el-table-column>
            <el-table-column label="变更统计" min-width="240">
              <template #default="{ row }">
                +表{{ row.newTables || 0 }} / ~表{{ row.updatedTables || 0 }} / -表{{ row.deletedTables || 0 }}
                / 阻断{{ row.blockedDeletedTables || 0 }} / +字段{{ row.newFields || 0 }} / ~字段{{ row.updatedFields || 0 }} /
                -字段{{ row.deletedFields || 0 }}
              </template>
            </el-table-column>
            <el-table-column label="错误摘要" min-width="220" show-overflow-tooltip>
              <template #default="{ row }">{{ row.errorSummary || '-' }}</template>
            </el-table-column>
            <el-table-column label="操作" width="120" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" @click="viewSyncHistoryDetail(row)">详情</el-button>
              </template>
            </el-table-column>
          </el-table>

          <div v-if="!syncHistoryError" class="history-pagination">
            <el-pagination
              background
              layout="total, prev, pager, next, sizes"
              :total="syncHistoryPager.total"
              :current-page="syncHistoryPager.pageNum"
              :page-size="syncHistoryPager.pageSize"
              :page-sizes="[10, 20, 50, 100]"
              @current-change="handleSyncHistoryPageChange"
              @size-change="handleSyncHistorySizeChange"
            />
          </div>
        </el-tab-pane>
      </el-tabs>
    </template>
    <el-dialog
      v-model="differenceDialogVisible"
      title="元数据差异详情"
      width="70%"
      :close-on-click-modal="false"
    >
      <div v-if="auditResult && auditResult.differences" class="difference-container">
        <el-alert
          type="warning"
          :closable="false"
          show-icon
          style="margin-bottom: 16px"
        >
          <template #title>
            共发现 {{ auditResult.totalDifferences }} 处差异，请仔细检查后决定是否同步
          </template>
        </el-alert>

        <el-collapse>
          <el-collapse-item
            v-for="(diff, index) in auditResult.differences"
            :key="index"
            :name="index"
          >
            <template #title>
              <div class="diff-title">
                <el-tag
                  :type="diff.type === 'NEW' ? 'success' : diff.type === 'REMOVED' ? 'danger' : 'warning'"
                  size="small"
                >
                  {{ diff.type === 'NEW' ? '新表' : diff.type === 'REMOVED' ? '已删除' : '已更新' }}
                </el-tag>
                <span class="table-name-diff">{{ diff.database }}.{{ diff.tableName }}</span>
              </div>
            </template>

            <div v-if="diff.changes && diff.changes.length > 0" class="changes-section">
              <h4>表信息变更:</h4>
              <ul>
                <li v-for="(change, idx) in diff.changes" :key="idx">{{ change }}</li>
              </ul>
            </div>

            <div v-if="diff.fieldDifferences && diff.fieldDifferences.length > 0" class="field-diff-section">
              <h4>字段变更:</h4>
              <el-table :data="diff.fieldDifferences" border size="small" style="margin-top: 8px">
                <el-table-column prop="fieldName" label="字段名" width="200" />
                <el-table-column prop="type" label="变更类型" width="120">
                  <template #default="{ row }">
                    <el-tag
                      :type="row.type === 'NEW' ? 'success' : row.type === 'REMOVED' ? 'danger' : 'warning'"
                      size="small"
                    >
                      {{ row.type === 'NEW' ? '新增' : row.type === 'REMOVED' ? '删除' : '更新' }}
                    </el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="变更详情">
                  <template #default="{ row }">
                    <div v-if="row.changes">
                      <div v-for="(value, key) in row.changes" :key="key" class="field-change-item">
                        <strong>{{ key }}:</strong> {{ value }}
                      </div>
                    </div>
                    <div v-else>-</div>
                  </template>
                </el-table-column>
              </el-table>
            </div>
          </el-collapse-item>
        </el-collapse>
      </div>

      <template #footer>
        <el-button @click="differenceDialogVisible = false">关闭</el-button>
        <el-button type="success" @click="confirmSync" :loading="syncLoading">
          按当前范围采集
        </el-button>
      </template>
    </el-dialog>
    <el-dialog
      v-model="syncHistoryDetailVisible"
      title="采集历史详情"
      width="72%"
      top="8vh"
      class="sync-history-detail-dialog"
      :close-on-click-modal="false"
    >
      <el-descriptions v-if="syncHistoryDetail" :column="2" border>
        <el-descriptions-item label="运行ID">{{ syncHistoryDetail.id }}</el-descriptions-item>
        <el-descriptions-item label="状态">
          <el-tag :type="getSyncStatusTagType(syncHistoryDetail.status)" size="small">{{ statusLabels[syncHistoryDetail.status] || syncHistoryDetail.status }}</el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="触发">{{ triggerLabels[syncHistoryDetail.triggerType] || syncHistoryDetail.triggerType }}</el-descriptions-item>
        <el-descriptions-item label="范围">{{ scopeLabels[syncHistoryDetail.scopeType] || syncHistoryDetail.scopeType }} {{ syncHistoryDetail.scopeTarget || '-' }}</el-descriptions-item>
        <el-descriptions-item label="开始时间">{{ formatDateTime(syncHistoryDetail.startedAt) }}</el-descriptions-item>
        <el-descriptions-item label="结束时间">{{ formatDateTime(syncHistoryDetail.finishedAt) }}</el-descriptions-item>
        <el-descriptions-item label="耗时">{{ formatDuration(syncHistoryDetail.durationMs) }}</el-descriptions-item>
        <el-descriptions-item label="错误数">{{ syncHistoryDetail.errorCount || 0 }}</el-descriptions-item>
        <el-descriptions-item label="错误摘要" :span="2">
          <div class="error-summary-box" data-testid="error-summary-box">{{ syncHistoryDetail.errorSummary || '-' }}</div>
        </el-descriptions-item>
        <el-descriptions-item label="错误明细" :span="2">
          <ol v-if="syncHistoryErrorDetail.items.length" class="error-detail-list" data-testid="error-detail-list">
            <li
              v-for="(item, index) in syncHistoryErrorDetail.items"
              :key="index"
              class="error-detail-item"
              data-testid="error-detail-item"
            >
              <span class="error-detail-index">{{ index + 1 }}</span>
              <pre class="error-detail error-detail-text">{{ item }}</pre>
            </li>
          </ol>
          <pre v-else-if="syncHistoryErrorDetail.fallback" class="error-detail error-detail-fallback" data-testid="error-detail-fallback">{{ syncHistoryErrorDetail.fallback }}</pre>
          <span v-else data-testid="error-detail-empty">-</span>
        </el-descriptions-item>
        <el-descriptions-item label="变更详情" :span="2">
          <div class="change-detail-section" data-testid="change-detail-section">
            <el-empty
              v-if="!syncHistoryChangeGroups.length"
              description="无新增、修改或删除明细"
              :image-size="72"
            />
            <div v-else class="change-groups">
              <div v-for="group in syncHistoryChangeGroups" :key="group.key" class="change-group">
                <div class="change-group-title">
                  <el-tag size="small" :type="group.tagType">{{ group.label }} {{ group.items.length }}</el-tag>
                </div>
                <div class="change-item-list">
                  <div v-for="(item, index) in group.items" :key="`${group.key}-${index}`" class="change-item">
                    <div class="change-item-header">
                      <span class="change-item-location">{{ formatChangeLocation(item) }}</span>
                      <el-tag size="small" type="info">{{ item.objectType || '-' }}</el-tag>
                    </div>
                    <div class="change-item-summary">{{ item.summary || '-' }}</div>
                    <div v-if="formatChangePairs(item.changes).length" class="change-item-pairs">
                      <div
                        v-for="pair in formatChangePairs(item.changes)"
                        :key="pair.key"
                        class="change-pair"
                      >
                        <span class="pair-key">{{ pair.key }}</span>
                        <span class="pair-value">{{ pair.oldValue }} -> {{ pair.newValue }}</span>
                      </div>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </el-descriptions-item>
      </el-descriptions>
      <template #footer>
        <el-button @click="syncHistoryDetailVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="pendingDeletionDialogVisible"
      :title="`待删除表管理 - ${pendingDeletionCluster?.clusterName || ''}`"
      width="74%"
      :close-on-click-modal="false"
    >
      <el-table v-loading="pendingDeletionLoading" :data="pendingDeletionList" border style="width: 100%">
        <el-table-column prop="dbName" label="数据库" min-width="130" />
        <el-table-column prop="tableName" label="当前表名" min-width="180" show-overflow-tooltip />
        <el-table-column prop="originTableName" label="原始表名" min-width="160" show-overflow-tooltip />
        <el-table-column prop="deprecatedAt" label="废弃时间" min-width="170">
          <template #default="{ row }">{{ formatDateTime(row.deprecatedAt) }}</template>
        </el-table-column>
        <el-table-column prop="purgeAt" label="预计删除时间" min-width="170">
          <template #default="{ row }">{{ formatDateTime(row.purgeAt) }}</template>
        </el-table-column>
        <el-table-column prop="remainingDays" label="剩余天数" min-width="90" />
        <el-table-column label="操作" width="180" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="handleRestoreTable(row)">恢复</el-button>
            <el-button link type="danger" @click="handlePurgeNow(row)">立即删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button @click="pendingDeletionDialogVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { onBeforeRouteUpdate, useRoute, useRouter } from 'vue-router'
import { ArrowLeft } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import dayjs from 'dayjs'
import { computeSourceApi, spaceDatasourceApi } from '@/api/doris'
import { getActivePinia } from 'pinia'
import { useAuthStore } from '@/stores/auth'
import { restoreTable } from '@/views/recycle/restoreTable'
import { useSpaceStore } from '@/stores/spaces'
import { tableApi } from '@/api/table'
import { normalizePositiveId } from '@/utils/objectLocation'
import { useMetadataCollection } from './composables/useMetadataCollection'

const rootRef = ref(null)

const route = useRoute()
const router = useRouter()
const showDetail = computed(() => Boolean(route.query.sourceId))
const activeTab = computed({
  get: () => ['basic', 'scope', 'history'].includes(route.query.tab)
    ? route.query.tab : route.query.database || route.query.tableName ? 'scope' : 'basic',
  set: tab => router.replace({ path: '/metadata-sync', query: { ...route.query, tab } })
})
const searchKeyword = ref('')
const sourceTypeFilter = ref('')
const clusters = ref([])
const sourceTypes = computed(() => [...new Set(clusters.value.map(item => item.sourceType).filter(Boolean))])
const filteredSources = computed(() => clusters.value.filter(item => {
  const keyword = searchKeyword.value.trim().toLowerCase()
  return (!sourceTypeFilter.value || item.sourceType === sourceTypeFilter.value)
    && (!keyword || `${item.clusterName} ${item.username}`.toLowerCase().includes(keyword))
}))
function openCollection(row, tab = 'basic') {
  const target = String(route.query.sourceId) === String(row.id) ? route.query : {}
  return router.push({ path: '/metadata-sync', query: { ...target, sourceId: row.id, tab } })
}
function backToList() { return router.push('/metadata-sync') }
const loading = ref(true)
const sourceLoadError = ref('')
const auditResult = ref(null)
const auditLoading = ref(false)
const differenceDialogVisible = ref(false)
const { source, database, tableName, scopeType, databases, tables, scopeLoading, unavailable, running, saving, result, config, selectSource, selectDatabase, refreshScope, saveConfig, run } = useMetadataCollection()
onBeforeRouteUpdate(() => !running.value && !saving.value && !auditLoading.value)
const busy = computed(() => running.value || saving.value || auditLoading.value || scopeLoading.value)
const resultTitle = computed(() => {
  const titles = { SUCCESS: '元数据采集成功', PARTIAL: '元数据采集部分成功', FAILED: '元数据采集失败', UNKNOWN: '采集结果待确认', UNVERIFIED: '采集结果待核实' }
  return `${titles[result.value?.status] || '采集结果待确认'}${result.value?.syncRunId ? `（运行 #${result.value.syncRunId}）` : ''}`
})
async function changeSource(id, target = {}) {
  auditResult.value = null
  await selectSource(clusters.value.find(s => String(s.id) === String(id)), target)
}
async function changeDatabase(value) { auditResult.value = null; await selectDatabase(value) }
async function confirmSync() {
  if (unavailable.value || busy.value) return
  const target = [source.value.id, scopeType.value, database.value, tableName.value].join('\u0000')
  const scope = scopeType.value === 'all' ? '全部可见数据库' : scopeType.value === 'table' ? `${database.value}.${tableName.value}` : database.value
  try { await ElMessageBox.confirm(`使用账号「${source.value.username}」采集「${scope}」的元数据？`, '确认采集', { type: 'warning', confirmButtonText: '开始采集', cancelButtonText: '取消' }) }
  catch { return }
  if (target !== [source.value?.id, scopeType.value, database.value, tableName.value].join('\u0000')) {
    ElMessage.warning('采集目标已变化，请重新确认')
    return
  }
  auditResult.value = null
  differenceDialogVisible.value = false
  await run()
}
async function submitConfig() {
  if (busy.value) return
  if (config.autoSync === 1 && !config.syncCron.trim()) { ElMessage.warning('开启自动采集时请填写 Cron'); return }
  try { await saveConfig(); ElMessage.success('采集配置已保存') } catch { /* request interceptor reports error */ }
}
async function auditMetadata() {
  if (unavailable.value || busy.value || scopeType.value !== 'all') return
  auditLoading.value = true
  try { auditResult.value = { ...await computeSourceApi.auditMetadata(source.value.id), time: new Date().toLocaleString() } }
  catch { /* request interceptor reports error */ }
  finally { auditLoading.value = false }
}
const HISTORY_STATUS_VALUES = ['', 'ABNORMAL', 'FAILED', 'PARTIAL', 'SUCCESS']
function normalizeHistoryStatusFilter(raw) {
  const value = String(raw || '').trim().toUpperCase()
  if (!value) return ''
  if (value === 'ABNORMAL' || value === 'FAILED,PARTIAL' || value === 'PARTIAL,FAILED') return 'ABNORMAL'
  return HISTORY_STATUS_VALUES.includes(value) ? value : ''
}
function toHistoryApiStatus(filterValue) {
  if (filterValue === 'ABNORMAL') return 'FAILED,PARTIAL'
  return filterValue || undefined
}

const syncHistoryDetailVisible = ref(false)
const syncHistoryLoading = ref(false)
const syncHistoryError = ref('')
let historyRequest = 0
let historyDetailRequest = 0
const syncHistoryStatusFilter = ref(normalizeHistoryStatusFilter(route.query.status))
const highlightedHistoryId = ref(normalizePositiveId(route.query.historyId) || null)
const openedRouteHistoryKey = ref('')
const syncHistoryList = ref([])
const syncHistoryDetail = ref(null)
const syncHistoryPager = reactive({
  pageNum: 1,
  pageSize: 20,
  total: 0
})
const pendingDeletionDialogVisible = ref(false)
const pendingDeletionLoading = ref(false)
const pendingDeletionCluster = ref(null)
const pendingDeletionList = ref([])

const formatDateTime = value => {
  if (!value) return '-'
  return dayjs(value).format('YYYY-MM-DD HH:mm:ss')
}

const formatDuration = value => {
  const ms = Number(value || 0)
  if (!Number.isFinite(ms) || ms < 0) return '-'
  if (ms < 1000) return `${ms}ms`
  if (ms < 60_000) return `${(ms / 1000).toFixed(2)}s`
  const seconds = Math.floor(ms / 1000)
  const mins = Math.floor(seconds / 60)
  const remain = seconds % 60
  return `${mins}m ${remain}s`
}

const triggerLabels = { manual: '手动', auto: '周期' }
const scopeLabels = { all: '全源', database: '数据库', table: '数据表' }
const statusLabels = { SUCCESS: '采集成功', PARTIAL: '部分成功', FAILED: '采集失败' }

const getSyncStatusTagType = status => {
  const normalized = String(status || '').toUpperCase()
  if (normalized === 'SUCCESS') return 'success'
  if (normalized === 'PARTIAL') return 'warning'
  return 'danger'
}

const parseErrorDetails = value => {
  if (value === null || value === undefined || value === '') {
    return { items: [], fallback: '' }
  }
  const normalizeItems = arr => arr
    .map(item => (item === null || item === undefined ? '' : typeof item === 'object' ? toDisplayText(item) : String(item)))
    .filter(text => text !== '')
  if (Array.isArray(value)) {
    return { items: normalizeItems(value), fallback: '' }
  }
  if (typeof value === 'string') {
    const trimmed = value.trim()
    if (!trimmed) return { items: [], fallback: '' }
    try {
      const parsed = JSON.parse(trimmed)
      if (Array.isArray(parsed)) {
        return { items: normalizeItems(parsed), fallback: '' }
      }
      return { items: [], fallback: typeof parsed === 'string' ? parsed : JSON.stringify(parsed, null, 2) }
    } catch {
      return { items: [], fallback: value }
    }
  }
  return { items: [], fallback: JSON.stringify(value, null, 2) }
}

const syncHistoryErrorDetail = computed(() => parseErrorDetails(syncHistoryDetail.value?.errorDetails))

const parseChangeDetails = value => {
  if (!value) return { added: [], updated: [], deleted: [] }
  try {
    const parsed = typeof value === 'string' ? JSON.parse(value) : value
    return {
      added: Array.isArray(parsed?.added) ? parsed.added : [],
      updated: Array.isArray(parsed?.updated) ? parsed.updated : [],
      deleted: Array.isArray(parsed?.deleted) ? parsed.deleted : []
    }
  } catch {
    return { added: [], updated: [], deleted: [] }
  }
}

const syncHistoryChangeGroups = computed(() => {
  const detail = parseChangeDetails(syncHistoryDetail.value?.changeDetails)
  return [
    { key: 'added', label: '新增', tagType: 'success', items: detail.added },
    { key: 'updated', label: '修改', tagType: 'warning', items: detail.updated },
    { key: 'deleted', label: '删除', tagType: 'danger', items: detail.deleted }
  ].filter(group => group.items.length > 0)
})

const toDisplayText = value => {
  if (value === null || value === undefined || value === '') return '-'
  if (typeof value === 'object') {
    try {
      return JSON.stringify(value)
    } catch {
      return String(value)
    }
  }
  return String(value)
}

const formatChangeLocation = item => {
  const database = item?.database ? String(item.database) : '-'
  const tableName = item?.tableName ? String(item.tableName) : ''
  const fieldName = item?.fieldName ? String(item.fieldName) : ''
  if (!tableName) return database
  if (!fieldName) return `${database}.${tableName}`
  return `${database}.${tableName}.${fieldName}`
}

const formatChangePairs = changes => {
  if (!changes || typeof changes !== 'object') return []
  return Object.entries(changes).map(([key, value]) => {
    if (value && typeof value === 'object' && ('old' in value || 'new' in value)) {
      return {
        key,
        oldValue: toDisplayText(value.old),
        newValue: toDisplayText(value.new)
      }
    }
    return {
      key,
      oldValue: '-',
      newValue: toDisplayText(value)
    }
  })
}

function openSyncHistory(row) { return openCollection(row, 'history') }

const syncHistoryRowClass = ({ row }) => (
  highlightedHistoryId.value && String(row?.id) === String(highlightedHistoryId.value) ? 'is-target-row' : ''
)

async function scrollToTargetRow(selector) {
  await nextTick()
  const target = rootRef.value?.querySelector?.(selector)
  if (target && typeof target.scrollIntoView === 'function') {
    target.scrollIntoView({ behavior: 'smooth', block: 'center' })
  }
}

watch(
  [() => source.value?.id, activeTab, () => route.query.status, () => route.query.historyId],
  ([sourceId, tab, qStatus, qHistoryId], [prevSourceId, prevTab, _prevStatus, prevHistoryId] = []) => {
    const normalizedStatus = normalizeHistoryStatusFilter(qStatus)
    const statusChanged = syncHistoryStatusFilter.value !== normalizedStatus
    if (statusChanged) {
      syncHistoryStatusFilter.value = normalizedStatus
    }
    const normalizedHistoryId = normalizePositiveId(qHistoryId)
    highlightedHistoryId.value = normalizedHistoryId || null
    if (sourceId !== prevSourceId || tab !== prevTab || qHistoryId !== prevHistoryId) {
      openedRouteHistoryKey.value = ''
    }
    const sourceOrTabChanged = sourceId !== prevSourceId || tab !== prevTab
    if (sourceOrTabChanged) {
      historyRequest += 1
      historyDetailRequest += 1
      syncHistoryList.value = []
      syncHistoryPager.pageNum = 1
      syncHistoryPager.total = 0
      syncHistoryDetailVisible.value = false
      syncHistoryError.value = ''
      syncHistoryLoading.value = false
    } else if (statusChanged) {
      syncHistoryPager.pageNum = 1
    }
    if (sourceId && tab === 'history') {
      if (sourceOrTabChanged || statusChanged) {
        void loadSyncHistory()
      }
      if (normalizedHistoryId) {
        const key = `${sourceId}:${normalizedHistoryId}`
        if (openedRouteHistoryKey.value !== key) {
          openedRouteHistoryKey.value = key
          void viewSyncHistoryDetail({ id: Number(normalizedHistoryId) })
        }
      }
    }
  }
)

function handleSyncHistoryStatusChange(value) {
  const normalized = normalizeHistoryStatusFilter(value)
  syncHistoryStatusFilter.value = normalized
  syncHistoryPager.pageNum = 1
  highlightedHistoryId.value = null
  openedRouteHistoryKey.value = ''
  const nextQuery = { ...route.query }
  if (normalized) nextQuery.status = normalized
  else delete nextQuery.status
  delete nextQuery.historyId
  void router.replace({ path: '/metadata-sync', query: nextQuery })
  void loadSyncHistory()
}

async function loadSyncHistory() {
  const sourceId = source.value?.id
  if (!sourceId || activeTab.value !== 'history') return
  const request = ++historyRequest
  syncHistoryLoading.value = true
  syncHistoryError.value = ''
  try {
    const params = {
      pageNum: syncHistoryPager.pageNum,
      pageSize: syncHistoryPager.pageSize
    }
    const statusParam = toHistoryApiStatus(syncHistoryStatusFilter.value)
    if (statusParam) params.status = statusParam
    const data = await computeSourceApi.getSyncHistory(sourceId, params)
    if (request !== historyRequest) return
    syncHistoryList.value = Array.isArray(data?.records) ? data.records : []
    syncHistoryPager.total = Number(data?.total || 0)
    if (highlightedHistoryId.value) {
      void scrollToTargetRow('[data-testid="sync-history-table"] .is-target-row')
    }
  } catch (error) {
    if (request !== historyRequest) return
    syncHistoryList.value = []
    syncHistoryPager.total = 0
    syncHistoryError.value = `加载运行记录失败：${error.message || '请稍后重试'}`
  } finally {
    if (request === historyRequest) syncHistoryLoading.value = false
  }
}

function handleSyncHistoryPageChange(pageNum) {
  syncHistoryPager.pageNum = pageNum
  loadSyncHistory()
}

function handleSyncHistorySizeChange(pageSize) {
  syncHistoryPager.pageSize = pageSize
  syncHistoryPager.pageNum = 1
  loadSyncHistory()
}

async function viewSyncHistoryDetail(row) {
  const sourceId = source.value?.id
  if (!sourceId || !row?.id) return
  const request = ++historyDetailRequest
  try {
    const detail = await computeSourceApi.getSyncHistoryDetail(sourceId, row.id)
    if (request !== historyDetailRequest) return
    syncHistoryDetail.value = detail
    syncHistoryDetailVisible.value = true
  } catch (error) {
    if (request !== historyDetailRequest) return
    console.error('加载采集历史详情失败:', error)
  }
}

function openPendingDeletion(row) {
  pendingDeletionCluster.value = row
  pendingDeletionList.value = []
  pendingDeletionDialogVisible.value = true
  loadPendingDeletion()
}

async function loadPendingDeletion() {
  if (!pendingDeletionCluster.value?.id) return
  pendingDeletionLoading.value = true
  try {
    const data = await tableApi.listPendingDeletion(pendingDeletionCluster.value.id)
    pendingDeletionList.value = Array.isArray(data) ? data : []
  } catch (error) {
    console.error('加载待删除表失败:', error)
  } finally {
    pendingDeletionLoading.value = false
  }
}

const handleRestoreTable = async row => {
  if (!row?.id || !pendingDeletionCluster.value?.id) return
  try {
    await ElMessageBox.confirm(`确认恢复表「${row.originTableName || row.tableName}」吗？`, '恢复确认', {
      confirmButtonText: '确认恢复',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch {
    return
  }

  try {
    if (!await restoreTable(row, pendingDeletionCluster.value.id)) return
    ElMessage.success('恢复成功')
    await loadPendingDeletion()
  } catch (error) {
    console.error('恢复表失败:', error)
  }
}

const handlePurgeNow = async row => {
  if (!row?.id || !pendingDeletionCluster.value?.id) return
  const rawName = String(row.tableName || '').trim()
  const expectedName = rawName.includes('.') ? rawName.split('.').pop() : rawName
  try {
    await ElMessageBox.confirm(
      `确认立即删除表「${row.tableName}」吗？该操作不可恢复。`,
      '立即删除确认',
      {
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
        type: 'warning'
      }
    )
  } catch {
    return
  }

  try {
    await tableApi.purgeNow(row.id, pendingDeletionCluster.value.id, expectedName)
    ElMessage.success('已立即删除')
    await loadPendingDeletion()
  } catch (error) {
    console.error('立即删除失败:', error)
  }
}


async function applyRoute() {
  if (running.value || saving.value || auditLoading.value) return
  const id = route.query.sourceId
  await changeSource(id, { database: route.query.database, tableName: route.query.tableName })
}
watch([() => route.query.sourceId, () => route.query.database, () => route.query.tableName], applyRoute)
const pinia = getActivePinia()
const authStore = pinia ? useAuthStore(pinia) : null
const spaceStore = pinia ? useSpaceStore(pinia) : null
const isAdmin = computed(() => !authStore || !authStore.initialized || authStore.isAdmin)
const manageableSpaceIds = computed(() => isAdmin.value ? [] :
  (spaceStore?.items || []).filter(space => space.role === 'ADMIN').map(space => space.id))
const spaceSources = ref([])
const spaceSourcesLoading = ref(false)
const spaceSourcesFailed = ref(false)
const spaceFilter = ref(null)
const highlightedSpaceSourceId = ref(null)
const collectingId = ref(null)
let spaceSourcesSeq = 0
const spaceOptions = computed(() => {
  const seen = new Map()
  for (const row of spaceSources.value) if (!seen.has(row.spaceId)) seen.set(row.spaceId, { id: row.spaceId, name: row.spaceName })
  return [...seen.values()]
})
const filteredSpaceSources = computed(() => spaceFilter.value == null || spaceFilter.value === ''
  ? spaceSources.value
  : spaceSources.value.filter(row => String(row.spaceId) === String(spaceFilter.value)))
const spaceSourceRowClass = ({ row }) => (
  highlightedSpaceSourceId.value && String(row?.id) === String(highlightedSpaceSourceId.value) ? 'is-target-row' : ''
)
function applySpaceSourceTarget() {
  highlightedSpaceSourceId.value = null
  const qSpace = route?.query?.spaceId
  const qSource = route?.query?.spaceDatasourceId
  if (!qSpace && !qSource) return
  if (qSpace) {
    const spaceMatch = spaceSources.value.find(r => String(r.spaceId) === String(qSpace))
    if (!spaceMatch) {
      spaceFilter.value = null
      return
    }
    spaceFilter.value = spaceMatch.spaceId
  }
  if (qSource) {
    const matched = filteredSpaceSources.value.find(r =>
      String(r.id) === String(qSource) && (!qSpace || String(r.spaceId) === String(qSpace))
    )
    highlightedSpaceSourceId.value = matched ? String(matched.id) : null
    if (matched) {
      void scrollToTargetRow('[data-testid="space-source-table"] .is-target-row')
    }
  }
}
const syncStatusText = status => statusLabels[status] || status || '未知'
const formatTime = value => value ? dayjs(value).format('YYYY-MM-DD HH:mm') : ''
async function loadSpaceSources() {
  const reqSeq = ++spaceSourcesSeq
  spaceSourcesLoading.value = true
  spaceSourcesFailed.value = false
  try {
    const rows = isAdmin.value
      ? await computeSourceApi.spaceDatasources()
      : (await Promise.all(manageableSpaceIds.value.map(id => spaceDatasourceApi(id).collection()))).flat()
    if (reqSeq !== spaceSourcesSeq) return
    spaceSources.value = Array.isArray(rows) ? rows.filter(Boolean) : []
    applySpaceSourceTarget()
  } catch (error) {
    if (reqSeq !== spaceSourcesSeq) return
    spaceSources.value = []
    highlightedSpaceSourceId.value = null
    spaceSourcesFailed.value = true
  } finally {
    if (reqSeq === spaceSourcesSeq) spaceSourcesLoading.value = false
  }
}
async function collectSpaceSource(row) {
  collectingId.value = row.id
  try {
    await spaceDatasourceApi(row.spaceId).collect(row.id)
    ElMessage.success('已提交采集，可点击「刷新」查看最新结果')
  } finally { collectingId.value = null }
}
watch([() => route?.query?.spaceId, () => route?.query?.spaceDatasourceId], applySpaceSourceTarget)
watch(() => authStore?.currentUser?.userId, () => {
  spaceSourcesSeq++
  historyRequest++
  historyDetailRequest++
  spaceSources.value = []
  clusters.value = []
  spaceFilter.value = null
  highlightedSpaceSourceId.value = null
  highlightedHistoryId.value = null
  openedRouteHistoryKey.value = ''
  syncHistoryList.value = []
  syncHistoryDetail.value = null
  syncHistoryDetailVisible.value = false
  if (authStore?.currentUser?.userId) void initialize()
})
onBeforeUnmount(() => {
  spaceSourcesSeq++
  historyRequest++
  historyDetailRequest++
  highlightedSpaceSourceId.value = null
  highlightedHistoryId.value = null
  openedRouteHistoryKey.value = ''
  syncHistoryDetailVisible.value = false
})
async function initialize() {
  loading.value = true
  sourceLoadError.value = ''
  loadSpaceSources()
  if (!isAdmin.value) { loading.value = false; return }
  try { clusters.value = await computeSourceApi.list(); await applyRoute() }
  catch (error) { sourceLoadError.value = `加载计算源失败：${error.message || '请稍后重试'}` }
  finally { loading.value = false }
}
initialize()
</script>
<style scoped>
.space-source-section { margin-top: 28px; }
.space-source-section:first-child,
.space-source-section--solo { margin-top: 0; }
.space-source-actions { display: flex; gap: 8px; align-items: center; }
.sync-time { margin-left: 8px; }
.metadata-sync { background: var(--odw-bg-card); padding: 20px 24px; overflow: auto; height: 100%; box-sizing: border-box; container-type: inline-size; }
.collection-list-heading, .collection-detail-heading, .collection-toolbar, .collection-actions, .section-heading, .scope-toolbar, .history-toolbar { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; }
.collection-list-heading { justify-content: space-between; margin-bottom: 20px; }
.collection-toolbar { margin-bottom: 20px; }
.collection-toolbar :deep(.el-input) { width: 280px; max-width: 100%; }
.collection-toolbar :deep(.el-select) { width: 180px; max-width: 100%; }
.collection-toolbar .el-button + .el-button, .collection-actions .el-button + .el-button { margin-left: 0; }
.list-count, .source-address, .section-description, .scope-note { color: var(--el-text-color-regular); font-size: 13px; line-height: 1.7; }
.source-address { margin-top: 4px; }
.section-description { margin: 6px 0 0; }
.collection-detail-heading { margin-bottom: 16px; }
.collection-detail-heading > .el-button:first-child { padding-left: 0; }
.collection-identity { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; min-width: 0; }
.collection-identity h2 { overflow-wrap: anywhere; }
.pending-deletion-action { margin-left: auto; }
.collection-tabs :deep(.el-tabs__header) { margin-bottom: 24px; }
.collection-tabs :deep(.el-tabs__nav-wrap::after) { height: 1px; }
.collection-section + .collection-section { margin-top: 32px; padding-top: 24px; border-top: 1px solid var(--el-border-color-lighter); }
.section-heading { justify-content: space-between; margin-bottom: 20px; }
.section-heading h3 { margin-bottom: 0; }
.section-heading a { color: var(--el-color-primary); font-size: 13px; text-decoration: none; }
.section-heading a:hover { text-decoration: underline; }
h2 { font-size: 16px; font-weight: 600; margin: 0; }
h3 { font-size: 14px; font-weight: 600; margin: 0 0 16px; }
.source-summary { width: 100%; }
.scope-note { margin: 8px 0; }
.scope-toolbar { justify-content: space-between; margin-bottom: 24px; font-size: 13px; }
.scope-toolbar strong { margin-left: 8px; font-weight: 500; }
.collection-section > .section-description { margin: -8px 0 20px; }
.el-form :deep(.el-select), .el-form :deep(.el-input) { width: 360px; max-width: 100%; }
.collection-actions { margin-top: 24px; }
.collection-result { margin-top: 20px; }
.cron-help { margin-left: 12px; }
.history-toolbar { justify-content: space-between; margin-bottom: 16px; }
.history-toolbar .section-description { margin: 0; }
.history-toolbar-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.error-summary-box { max-height: 120px; overflow-y: auto; white-space: pre-wrap; overflow-wrap: anywhere; line-height: 1.6; }
.error-detail { white-space: pre-wrap; overflow-wrap: anywhere; margin: 0; font-family: inherit; line-height: 1.6; }
.error-detail-list { list-style: none; margin: 0; padding: 0; max-height: 260px; overflow-y: auto; }
.error-detail-item { display: flex; align-items: flex-start; gap: 10px; padding: 8px 0; border-bottom: 1px solid var(--el-border-color-lighter); }
.error-detail-item:first-child { padding-top: 0; }
.error-detail-item:last-child { padding-bottom: 0; border-bottom: none; }
.error-detail-index { flex: none; min-width: 22px; height: 22px; padding: 0 6px; border-radius: 999px; background: var(--el-color-danger-light-9); color: var(--el-color-danger); font-size: 12px; font-weight: 600; line-height: 22px; text-align: center; box-sizing: border-box; }
.error-detail-text { flex: 1; min-width: 0; }
.error-detail-fallback { max-height: 260px; overflow-y: auto; }
.change-detail-section { max-height: 320px; overflow-y: auto; }
:global(.sync-history-detail-dialog .el-dialog__body) { max-height: 70vh; overflow-y: auto; }
.history-pagination { margin-top: 16px; display: flex; justify-content: flex-end; overflow-x: auto; }
.change-group { margin: 16px 0; }
.change-item { margin-top: 12px; }
.change-item-header { display: flex; align-items: center; gap: 8px; }
.change-item-summary { margin: 6px 0; }
.pair-key { margin-right: 12px; color: var(--el-text-color-secondary); }
.change-pair { line-height: 1.7; }
.diff-title { display: flex; gap: 10px; align-items: center; }
.audit-summary { font-size: 13px; }
@container (max-width: 640px) {
  .source-summary :deep(.el-descriptions__table), .source-summary :deep(tbody), .source-summary :deep(tr), .source-summary :deep(td) { display: block; width: 100%; }
  .cron-help { display: block; margin: 8px 0 0; }
  .collection-identity { flex: 1; }
  .pending-deletion-action { margin-left: 0; }
}
:deep(.is-target-row > td) { background-color: #ecf5ff !important; }
</style>
