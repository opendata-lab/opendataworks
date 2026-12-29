<template>
  <el-drawer
    v-model="visible"
    :title="!canEditForm ? '任务详情' : isEdit ? '编辑任务' : '创建任务'"
    size="50%"
    :close-on-click-modal="false"
    :before-close="handleBeforeClose"
    @closed="handleDrawerClosed"
    destroy-on-close
  >
    <template #header>
      <div class="task-drawer-header">
        <span>{{ !canEditForm ? '任务详情' : isEdit ? '编辑任务' : '创建任务' }}</span>
        <FavoriteButton v-if="isEdit && taskObjectRef" :object-ref="taskObjectRef" v-model="taskFavorite" :disabled="!taskFavoriteReady" />
      </div>
    </template>
    <el-form
      v-if="visible"
      v-loading="drawerOpening"
      :disabled="!canEditForm || loading"
      ref="formRef"
      :model="form"
      :rules="rules"
      label-width="120px"
      style="padding-right: 20px"
    >
      <el-alert v-if="deletedReference" title="引用的表已删除" type="warning" show-icon :closable="false" />
      <el-form-item label="任务名称" prop="task.taskName">
        <el-input
          v-model="form.task.taskName"
          placeholder="请输入任务名称"
          :disabled="isWriteTask"
          @input="handleTaskNameInput"
          @blur="handleTaskNameBlur"
        >
          <template #suffix>
            <el-icon v-if="taskNameChecking" class="is-loading">
              <Loading />
            </el-icon>
            <el-icon v-else-if="taskNameError" class="error-icon">
              <CircleClose />
            </el-icon>
            <el-icon v-else-if="form.task.taskName && !taskNameError" class="success-icon">
              <CircleCheck />
            </el-icon>
          </template>
        </el-input>
        <div v-if="isWriteTask" class="hint-text">
          写入任务名称自动使用目标表名
        </div>
        <div v-if="taskNameError" class="error-text">
          {{ taskNameError }}
        </div>
      </el-form-item>

      <el-form-item label="任务描述" prop="task.taskDesc">
        <el-input v-model="form.task.taskDesc" type="textarea" :rows="3" placeholder="请输入任务描述" />
      </el-form-item>

      <el-form-item label="所属工作流">
        <el-select
          v-model="form.task.workflowId"
          placeholder="可选择工作流（可选）"
          filterable
          :disabled="!!lockedWorkflowId"
          style="width: 100%"
          clearable
          :value-on-clear="null"
        >
          <el-option
            v-for="item in workflowOptions"
            :key="item.id"
            :label="item.workflowName"
            :value="item.id"
          />
        </el-select>
      </el-form-item>

      <el-form-item label="任务类型" prop="task.dolphinNodeType">
        <el-select
          v-model="form.task.dolphinNodeType"
          placeholder="请选择任务类型"
          @change="handleNodeTypeChange"
          style="width: 100%"
        >
          <el-option label="SQL" value="SQL" />
          <el-option
            label="SeaTunnel"
            value="SEATUNNEL"
            :disabled="!isSpaceAdmin"
            :title="!isSpaceAdmin ? '同步节点仅空间管理员可创建' : ''"
          >
            <span>SeaTunnel</span>
            <span v-if="!isSpaceAdmin" style="float: right; color: #909399; font-size: 12px">
              同步节点仅空间管理员可创建
            </span>
          </el-option>
          <el-option label="Shell" value="SHELL" />
          <el-option label="Python" value="PYTHON" />
        </el-select>
      </el-form-item>

      <el-form-item label="执行状态" prop="task.dolphinFlag">
        <el-radio-group v-model="form.task.dolphinFlag">
          <el-radio value="YES">正常执行</el-radio>
          <el-radio value="NO">禁止执行</el-radio>
        </el-radio-group>
      </el-form-item>

      <template v-if="form.task.dolphinNodeType === 'SQL'">
        <el-form-item v-if="queryTarget" label="查询目标" data-test="query-target">
          <div class="query-target">
            <span class="query-target-value">{{ queryTargetLabel }}</span>
          </div>
        </el-form-item>
        <el-form-item label="数据源" prop="task.spaceDatasourceId">
          <el-select
            v-model="form.task.spaceDatasourceId"
            placeholder="请选择本空间数据源"
            :loading="datasourceLoading"
            filterable
            style="width: 100%"
            data-test="sql-space-datasource"
          >
            <el-option
              v-for="item in datasourceOptions"
              :key="item.id"
              :label="item.name"
              :value="item.id"
            >
              <span>{{ item.name }}</span>
              <span style="float: right; color: #8492a6; font-size: 13px; margin-left: 10px">
                {{ item.sourceType }}
                <template v-if="item.schedulable === false">
                  · {{ item.dolphinSyncStatus === 'UNBOUND' ? '尚未绑定调度环境' : '调度未同步' }}
                </template>
              </span>
            </el-option>
          </el-select>
          <div class="query-target-hint" data-test="datasource-scheduler-hint">使用调度账号运行</div>
          <div
            v-if="selectedSpaceDatasource && selectedSpaceDatasource.schedulable === false"
            class="error-text"
            data-test="datasource-unsynced-warning"
          >
            <template v-if="isSpaceManager">
              数据源 {{ selectedSpaceDatasource.name }} 未同步到 Dolphin，请在数据源页重新保存（可先保存草稿，发布前须完成同步）。
              <el-button link type="primary" size="small" @click="goToSpaceDatasources">前往数据源页</el-button>
            </template>
            <template v-else>
              数据源 {{ selectedSpaceDatasource.name }} 未同步到 Dolphin，请联系空间管理员
            </template>
          </div>
          <div
            v-if="isEdit && !form.task.spaceDatasourceId && form.task.datasourceName"
            class="query-target-hint"
            data-test="legacy-datasource-hint"
          >
            原 Dolphin 数据源：{{ form.task.datasourceName }}（未自动匹配，请重新选择本空间数据源）
          </div>
          <div v-if="!datasourceLoading && (datasourceError || !datasourceOptions.length)" class="query-target-hint" data-test="datasource-status">
            {{ datasourceError || '本空间暂无可用数据源，请先在数据源页配置' }}
            <el-button link type="primary" size="small" @click="fetchDatasourceOptions">重试</el-button>
          </div>
        </el-form-item>

        <el-form-item label="SQL 脚本" prop="task.taskSql" class="sql-editor-item">
          <div class="sql-workbench">
            <SqlEditor :read-only="!canEditForm || loading"
              ref="sqlEditorRef"
              v-model="form.task.taskSql"
              class="sql-codemirror"
              placeholder="请输入 SQL 脚本"
              :table-names="[]"
              :highlights="sqlHighlights"
            />

            <aside class="sql-analysis-panel">
              <div class="sql-analysis-toolbar">
                <div class="analysis-heading">表解析</div>
                <div class="sql-analysis-actions">
                  <el-button
                    type="primary"
                    link
                    :disabled="!canReAnalyze"
                    :loading="analysisLoading"
                    @click="handleReAnalyzeClick"
                  >
                    重新解析
                  </el-button>
                  <el-button
                    v-if="analysisSummary.unmatched > 0 && authStore.isAdmin"
                    type="warning"
                    link
                    @click="goToMetadataSync"
                  >
                    去采集元数据
                  </el-button>
                </div>
              </div>

              <div class="sql-analysis-stats">
                <span>命中 <strong>{{ analysisSummary.matched }}</strong></span>
                <span>歧义 <strong>{{ analysisSummary.ambiguous }}</strong></span>
                <span>未识别 <strong>{{ analysisSummary.unmatched }}</strong></span>
                <span v-if="analysisLoading">解析中...</span>
              </div>

              <div v-if="analysisError" class="analysis-error">{{ analysisError }}</div>
              <el-alert
                v-if="analysisSummary.unmatched > 0 || analysisSummary.ambiguous > 0"
                :closable="false"
                show-icon
                type="warning"
                title="请人工核对解析结果；自动解析不会覆盖你已手工选择的输入/输出表。"
                class="analysis-alert"
              />

              <div v-if="hasLineageDiff" data-test="sql-lineage-diff">
                <div v-if="lineageDiff.added.length">将新增：{{ lineageDiff.added.join('、') }}</div>
                <div v-if="lineageDiff.removed.length">将移除：{{ lineageDiff.removed.join('、') }}</div>
                <el-button type="primary" link data-test="apply-lineage-diff" @click="applyMatchedSuggestions()">
                  应用
                </el-button>
              </div>

              <div class="analysis-grid">
                <section class="analysis-group">
                  <div class="analysis-title">输入表建议</div>
                  <el-empty v-if="!sqlAnalysis.inputRefs.length" description="暂无输入表建议" :image-size="54" />
                  <div
                    v-for="(item, idx) in sqlAnalysis.inputRefs"
                    :key="`in-${idx}-${item.rawName}`"
                    class="analysis-item"
                    :class="`is-${item.matchStatus || 'unknown'}`"
                    @click="focusAnalyzeRef(item)"
                  >
                    <span class="analysis-state">{{ analysisStatusText(item.matchStatus) }}</span>
                    <span class="analysis-raw">{{ item.rawName }}</span>
                    <span class="analysis-target">{{ formatAnalyzeTarget(item) }}</span>
                  </div>
                </section>

                <section class="analysis-group">
                  <div class="analysis-title">输出表建议</div>
                  <el-empty v-if="!sqlAnalysis.outputRefs.length" description="暂无输出表建议" :image-size="54" />
                  <div
                    v-for="(item, idx) in sqlAnalysis.outputRefs"
                    :key="`out-${idx}-${item.rawName}`"
                    class="analysis-item"
                    :class="`is-${item.matchStatus || 'unknown'}`"
                    @click="focusAnalyzeRef(item)"
                  >
                    <span class="analysis-state">{{ analysisStatusText(item.matchStatus) }}</span>
                    <span class="analysis-raw">{{ item.rawName }}</span>
                    <span class="analysis-target">{{ formatAnalyzeTarget(item) }}</span>
                  </div>
                </section>
              </div>
            </aside>
          </div>
        </el-form-item>
      </template>

      <template v-if="isBatchSyncNode">
        <el-form-item label="编辑模式">
          <div class="batch-sync-mode-bar">
            <el-radio-group
              :model-value="batchSyncEditorMode"
              size="small"
              data-test="batch-sync-mode-toggle"
              @update:model-value="handleBatchSyncModeSwitch"
            >
              <el-radio-button value="form">表单模式</el-radio-button>
              <el-radio-button value="code">代码模式（YAML / JSON）</el-radio-button>
            </el-radio-group>
            <span class="hint-text">表单与代码编辑同一份同步定义，可随时切换</span>
          </div>
        </el-form-item>

        <template v-if="batchSyncEditorMode === 'form'">
          <div class="batch-sync-section-title">源端配置</div>

          <el-form-item label="源数据源" prop="batchSync.source.datasource" required>
            <el-select
              v-model="batchSync.source.datasource"
              placeholder="请选择已配置同步账号的源数据源"
              :loading="portalDatasourceLoading"
              filterable
              style="width: 100%"
              data-test="batch-sync-source-ds"
              @change="handleBatchSyncSourceDatasourceChange"
            >
              <el-option
                v-for="item in batchSyncSourceDatasourceOptions"
                :key="item.id ?? item.clusterName"
                :label="item.clusterName"
                :value="item.clusterName"
              >
                <span>{{ item.clusterName }}</span>
                <span class="ds-option-meta">
                  {{ item.sourceType }} · {{ item.connectionOptions?.syncUsername }}
                </span>
              </el-option>
            </el-select>
            <div
              v-if="!portalDatasourceLoading && (portalDatasourceError || !batchSyncDatasourceOptions.length)"
              class="hint-text"
              data-test="batch-sync-ds-status"
            >
              {{ portalDatasourceError || '暂无可用于 SeaTunnel 同步的数据源，请在数据源管理中配置同步用户名（syncUsername）' }}
              <el-button link type="primary" size="small" @click="fetchPortalDatasources">重试</el-button>
            </div>
          </el-form-item>

          <el-form-item label="源表" prop="batchSync.source.table" required>
            <el-select
              v-model="batchSync.source.table"
              placeholder="输入表名搜索已采集表（如 shop.orders）"
              :disabled="!selectedSourceCluster"
              :loading="sourceTableLoading"
              filterable
              remote
              reserve-keyword
              clearable
              style="width: 100%"
              data-test="batch-sync-source-table"
              :remote-method="handleSourceTableSearch"
              @change="handleSourceTableChange"
            >
              <el-option
                v-for="option in availableSourceTableOptions"
                :key="option.value"
                :label="option.label"
                :value="option.value"
                :disabled="option.disabled"
              />
            </el-select>
            <div v-if="sourceMetaLoading" class="hint-text" data-test="batch-sync-source-loading">正在加载源表字段元数据...</div>
            <div v-else-if="sourceMetaError" class="error-text" data-test="batch-sync-source-meta-error">
              {{ sourceMetaError }}
              <el-button link type="primary" size="small" @click="hydrateBatchSyncSideByName('source')">重试</el-button>
            </div>
            <div v-else-if="sourceTableInfo" class="hint-text" data-test="batch-sync-source-meta">
              已加载 {{ sourceFields.length }} 列
              <span v-if="sourceTableInfo.tableModel"> · 表模型：{{ sourceTableInfo.tableModel }}</span>
              <span v-if="sourceTableInfo.isSynced !== 1" class="error-text">（未采集物理元数据，不可用于 SeaTunnel 同步）</span>
            </div>
          </el-form-item>

          <el-form-item label="过滤条件">
            <el-input
              v-model="batchSync.source.where"
              placeholder="可选，例如 status = 1"
              clearable
              data-test="batch-sync-source-where"
            />
            <div class="hint-text">支持 <code>${biz_date}</code>；条件按源库语法原样执行；禁止 <code>ODW_</code> 保留参数；Doris 源用单引号</div>
          </el-form-item>

          <div class="batch-sync-section-title">目标端配置</div>

          <el-form-item label="目标数据源" prop="batchSync.target.datasource" required>
            <el-select
              v-model="batchSync.target.datasource"
              placeholder="请选择已配置同步账号的目标数据源"
              :loading="portalDatasourceLoading"
              filterable
              style="width: 100%"
              data-test="batch-sync-target-ds"
              @change="handleBatchSyncTargetDatasourceChange"
            >
              <el-option
                v-for="item in batchSyncTargetDatasourceOptions"
                :key="item.id ?? item.clusterName"
                :label="item.clusterName"
                :value="item.clusterName"
              >
                <span>{{ item.clusterName }}</span>
                <span class="ds-option-meta">
                  {{ item.sourceType }} · {{ item.connectionOptions?.syncUsername }}
                </span>
              </el-option>
            </el-select>
            <div class="hint-text">仅支持 MySQL / PostgreSQL → Doris 与 Doris → MySQL / PostgreSQL</div>
          </el-form-item>

          <el-form-item label="目标表" prop="batchSync.target.table" required>
            <el-select
              v-model="batchSync.target.table"
              placeholder="输入表名搜索已采集表（如 ods.ods_orders）"
              :disabled="!selectedTargetCluster"
              :loading="targetTableLoading"
              filterable
              remote
              reserve-keyword
              clearable
              style="width: 100%"
              data-test="batch-sync-target-table"
              :remote-method="handleTargetTableSearch"
              @change="handleTargetTableChange"
            >
              <el-option
                v-for="option in availableTargetTableOptions"
                :key="option.value"
                :label="option.label"
                :value="option.value"
                :disabled="option.disabled"
              />
            </el-select>
            <div v-if="targetMetaLoading" class="hint-text" data-test="batch-sync-target-loading">正在加载目标表详情与字段...</div>
            <div v-else-if="targetMetaError" class="error-text" data-test="batch-sync-target-meta-error">
              {{ targetMetaError }}
              <el-button link type="primary" size="small" @click="hydrateBatchSyncSideByName('target')">重试</el-button>
            </div>
            <div v-else-if="targetTableInfo" class="hint-text" data-test="batch-sync-target-meta">
              已加载 {{ targetFields.length }} 列
              <span v-if="targetTableInfo.tableModel"> · 表模型：{{ targetTableInfo.tableModel }}</span>
              <span v-if="targetTableInfo.isSynced !== 1" class="error-text">（未采集物理元数据，不可用于 SeaTunnel 同步）</span>
            </div>
            <el-alert
              v-if="dorisTargetModelWarning"
              :title="dorisTargetModelWarning"
              type="warning"
              show-icon
              :closable="false"
              class="batch-sync-inline-alert"
              data-test="batch-sync-doris-model-warning"
            />
          </el-form-item>

          <el-form-item label="写入模式" prop="batchSync.target.writeMode" required>
            <el-radio-group
              v-model="batchSync.target.writeMode"
              data-test="batch-sync-write-mode"
              @change="handleWriteModeChange"
            >
              <el-radio value="append" :disabled="!availableWriteModes.includes('append')">追加（append）</el-radio>
              <el-radio value="upsert" :disabled="!availableWriteModes.includes('upsert')">主键更新（upsert）</el-radio>
              <el-radio value="overwrite" :disabled="!availableWriteModes.includes('overwrite')">切片覆盖（overwrite）</el-radio>
            </el-radio-group>
            <div v-if="dorisWriteModeHint" class="hint-text" data-test="batch-sync-doris-write-mode-hint">
              {{ dorisWriteModeHint }}
            </div>
          </el-form-item>

          <el-form-item
            v-if="batchSync.target.writeMode === 'overwrite' || Boolean(batchSync.target.partitionColumn)"
            label="切片列"
            prop="batchSync.target.partitionColumn"
            :required="batchSync.target.writeMode === 'overwrite'"
          >
            <el-select
              v-model="batchSync.target.partitionColumn"
              placeholder="请选择或输入切片列（如 biz_date）"
              filterable
              allow-create
              default-first-option
              clearable
              style="width: 100%"
              data-test="batch-sync-partition-column"
            >
              <el-option
                v-for="col in sameNameMappedColumnOptions"
                :key="col"
                :label="col"
                :value="col"
              />
            </el-select>
            <div v-if="batchSync.target.writeMode !== 'overwrite' && batchSync.target.partitionColumn" class="error-text">
              partitionColumn 仅用于 overwrite 写入模式
            </div>
            <div v-else class="hint-text">须同时存在于源表和目标表的同名列映射中（两端同为 DATE 或字符类型）；运行时按工作流全局参数 <code>${biz_date}</code> 先删后写</div>
          </el-form-item>

          <el-form-item
            v-if="batchSync.target.writeMode === 'upsert' || batchSync.target.primaryKeys.length > 0"
            label="主键列"
            prop="batchSync.target.primaryKeys"
            :required="batchSync.target.writeMode === 'upsert'"
          >
            <el-select
              v-model="batchSync.target.primaryKeys"
              multiple
              filterable
              allow-create
              default-first-option
              placeholder="请选择或输入目标表主键列"
              style="width: 100%"
              data-test="batch-sync-primary-keys"
            >
              <el-option
                v-for="col in mappedTargetColumnOptions"
                :key="col"
                :label="col"
                :value="col"
              />
            </el-select>
            <div v-if="batchSync.target.writeMode !== 'upsert' && batchSync.target.primaryKeys.length > 0" class="error-text">
              primaryKeys 仅用于 upsert 写入模式
            </div>
            <div v-else class="hint-text">主键列必须包含在目标表的映射列中</div>
          </el-form-item>

          <div class="batch-sync-section-title">列映射</div>

          <el-form-item label="字段映射">
            <div class="column-mapping-block">
              <div class="column-mapping-toolbar">
                <span class="hint-text" style="margin-top: 0">
                  <template v-if="!batchSync.columns.length">
                    未配置显式映射，保存时默认按同名列自动配对
                    <template v-if="sourceFields.length && targetFields.length">
                      （当前匹配 {{ autoMatchedColumnPairs.length }} 列）
                    </template>
                  </template>
                  <template v-else>
                    已配置 {{ batchSync.columns.length }} 组显式列映射
                  </template>
                </span>
                <div class="column-mapping-actions">
                  <el-button
                    v-if="autoMatchedColumnPairs.length"
                    link
                    type="primary"
                    size="small"
                    data-test="batch-sync-fill-same-name"
                    @click="fillSameNameColumns"
                  >
                    填充同名列
                  </el-button>
                  <el-button
                    link
                    type="primary"
                    size="small"
                    data-test="batch-sync-add-column"
                    @click="addColumnMappingRow"
                  >
                    添加映射
                  </el-button>
                  <el-button
                    v-if="batchSync.columns.length"
                    link
                    type="info"
                    size="small"
                    @click="clearColumnMappings"
                  >
                    清空（改为同名自动）
                  </el-button>
                </div>
              </div>

              <div v-if="batchSync.columns.length" class="column-mapping-rows">
                <div
                  v-for="(row, index) in batchSync.columns"
                  :key="index"
                  class="column-mapping-row"
                >
                  <el-select
                    v-model="row.source"
                    placeholder="源列"
                    filterable
                    allow-create
                    default-first-option
                    size="small"
                    style="flex: 1"
                  >
                    <el-option
                      v-for="field in sourceFields"
                      :key="field.fieldName"
                      :label="field.fieldName"
                      :value="field.fieldName"
                    />
                  </el-select>
                  <span class="mapping-arrow">→</span>
                  <el-select
                    v-model="row.target"
                    placeholder="目标列"
                    filterable
                    allow-create
                    default-first-option
                    size="small"
                    style="flex: 1"
                  >
                    <el-option
                      v-for="field in targetFields"
                      :key="field.fieldName"
                      :label="field.fieldName"
                      :value="field.fieldName"
                    />
                  </el-select>
                  <el-button link type="danger" size="small" @click="removeColumnMappingRow(index)">删除</el-button>
                </div>
              </div>
            </div>
          </el-form-item>

          <div class="batch-sync-section-title">同步设置</div>

          <el-form-item label="运行参数">
            <div class="batch-sync-settings-wrap">
              <div class="batch-sync-settings-grid">
                <div class="batch-sync-setting-field">
                  <span class="setting-label">并行度</span>
                  <el-input-number
                    v-model="batchSync.settings.parallelism"
                    :min="1"
                    :step="1"
                    :precision="0"
                    controls-position="right"
                    data-test="batch-sync-parallelism"
                  />
                </div>
                <div class="batch-sync-setting-field">
                  <span class="setting-label">批大小</span>
                  <el-input-number
                    v-model="batchSync.settings.batchSize"
                    :min="1"
                    :step="100"
                    :precision="0"
                    controls-position="right"
                    data-test="batch-sync-batch-size"
                  />
                </div>
              </div>
            </div>
          </el-form-item>
        </template>

        <template v-else>
          <el-form-item label="同步定义" class="sql-editor-item">
            <div class="batch-sync-code-panel">
              <TextCodeEditor :read-only="!canEditForm"
                :model-value="batchSyncCodeText"
                class="batch-sync-code-editor"
                placeholder="请输入 YAML 或 JSON 格式的 SeaTunnel 同步定义"
                data-test="batch-sync-code-editor"
                @update:model-value="handleBatchSyncCodeInput"
              />
              <el-alert
                v-if="batchSyncCodeError"
                :title="`第 ${batchSyncCodeError.line} 行第 ${batchSyncCodeError.col} 列：${batchSyncCodeError.message}`"
                type="error"
                show-icon
                :closable="false"
                class="batch-sync-inline-alert"
                data-test="batch-sync-code-error"
              />
              <div class="hint-text">
                支持 YAML 或粘贴 JSON；保存后由服务端校验并返回规范名称模型，YAML 注释不会保留
              </div>
            </div>
          </el-form-item>
        </template>

        <el-form-item label="推导血缘">
          <el-descriptions :column="2" border size="small" style="width: 100%" data-test="batch-sync-lineage">
            <el-descriptions-item label="输入表（读）">
              {{ derivedSourceLineageText }}
            </el-descriptions-item>
            <el-descriptions-item label="输出表（写）">
              {{ derivedTargetLineageText }}
            </el-descriptions-item>
          </el-descriptions>
          <div class="hint-text">SeaTunnel 任务的表级血缘由同步定义自动推导并在保存时写入</div>
        </el-form-item>
      </template>

      <template v-if="['SHELL', 'PYTHON'].includes(form.task.dolphinNodeType)">
        <el-form-item label="脚本内容" prop="task.taskSql" class="sql-editor-item">
          <el-input
            v-model="form.task.taskSql"
            type="textarea"
            :rows="15"
            placeholder="请输入脚本内容"
            class="sql-input"
            resize="none"
            spellcheck="false"
          />
        </el-form-item>
      </template>

      <template v-if="!isBatchSyncNode">
        <el-form-item label="输入表" prop="inputTableIds">
          <el-select
            v-model="form.inputTableIds"
            @change="form.task.lineageManual = 1"
            multiple
            filterable
            remote
            reserve-keyword
            placeholder="搜索输入表"
            style="width: 100%"
            :remote-method="handleTableSearch"
            :loading="tableLoading"
          >
            <el-option
              v-for="option in availableTableOptions"
              :key="option.id"
              :label="formatTableOptionLabel(option)"
              :value="option.id"
            />
          </el-select>
        </el-form-item>

        <el-form-item label="输出表" prop="outputTableIds">
          <el-select
            v-model="form.outputTableIds"
            @change="form.task.lineageManual = 1"
            multiple
            filterable
            remote
            reserve-keyword
            placeholder="搜索输出表"
            style="width: 100%"
            :remote-method="handleTableSearch"
            :loading="tableLoading"
          >
            <el-option
              v-for="option in availableTableOptions"
              :key="option.id"
              :label="formatTableOptionLabel(option)"
              :value="option.id"
            />
          </el-select>
        </el-form-item>
      </template>

      <p
        v-if="isScriptNode && !form.inputTableIds.length && !form.outputTableIds.length"
        class="query-target-hint"
      >
        未登记输入输出表的任务，会和入口任务同时开始。
      </p>

      <el-form-item label="优先级" prop="task.priority">
        <el-slider v-model="form.task.priority" :min="1" :max="10" show-stops />
      </el-form-item>

      <el-form-item label="负责任" prop="task.owner">
        <el-input v-model="form.task.owner" placeholder="请输入负责人" />
      </el-form-item>
    </el-form>

    <template #footer>
      <div style="flex: auto">
        <el-button @click="handleClose">取消</el-button>
        <el-tooltip
          v-if="canWrite"
          :disabled="!isSyncRestricted"
          :content="isEdit ? '同步节点仅空间管理员可编辑' : '同步节点仅空间管理员可创建'"
        >
          <span>
            <el-button
              type="primary"
              @click="handleSave"
              :loading="loading"
              :disabled="drawerOpening || !canEditForm"
            >
              保存
            </el-button>
          </span>
        </el-tooltip>
      </div>
    </template>
  </el-drawer>
</template>

<script setup>
import { useDevelopment, resolveIsSpaceAdmin } from '@/views/spaces/development'
import { ref, reactive, computed, watch, onBeforeUnmount, defineAsyncComponent } from 'vue'
import { useAuthStore } from '@/stores/auth'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Loading, CircleClose, CircleCheck } from '@element-plus/icons-vue'
import { dorisClusterApi } from '@/api/doris'
import { tableApi } from '@/api/table'
import { notifyError } from '@/utils/errorNotification'
import TextCodeEditor from '@/components/TextCodeEditor.vue'
import FavoriteButton from '@/components/FavoriteButton.vue'
import { personalObjectsApi, onFavoriteChanged } from '@/api/personalObjects'
import { normalizePositiveId, refKey } from '@/utils/objectLocation'
import {
  BATCH_SYNC_NODE_TYPE,
  buildBatchSyncConfigFromForm,
  buildTableSearchParams,
  createEmptyBatchSyncFormState,
  extractSingleDorisPartitionColumn,
  formatBatchSyncYaml,
  formatTwoPartTableName,
  getAllowedTargetTypes,
  getAvailableWriteModes,
  isAllowedSyncDirection,
  isBatchSyncSupportedDatasource,
  parseBatchSyncDefinition,
  parseDorisKeyColumns,
  splitTwoPartTableName,
  toBatchSyncFormState,
  validateBatchSyncConfigForSubmit
} from './batchSyncDefinition'
import {
  buildTaskPayload,
  buildTaskSaveSuccessMessage,
  createDefaultTaskModel,
  normalizeDolphinFlag,
  resolveTaskWorkflowId,
  shouldPromptUnboundWorkflowGuidance,
  syncTaskDatasourceType
} from './taskEditForm'

const dev = useDevelopment()
const { workflowApi, taskApi, canWrite, signal, space } = dev
const isSpaceAdmin = computed(() => resolveIsSpaceAdmin(dev))
const loadedNodeType = ref('')
const isSyncRestricted = computed(() => (
  !isSpaceAdmin.value
  && (isBatchSyncNode.value || loadedNodeType.value === BATCH_SYNC_NODE_TYPE)
))
const canEditForm = computed(() => Boolean(canWrite) && !isSyncRestricted.value)
const SqlEditor = defineAsyncComponent({
  loader: () => import('@/components/SqlEditor.vue'),
  suspensible: false
})

const props = defineProps({
  dolphinConfigId: {
    type: Number,
    default: null
  }
})

const emit = defineEmits(['saved', 'success', 'close'])

const router = useRouter()
const authStore = useAuthStore()

const visible = ref(false)
const deletedReference = ref(false)
const drawerOpening = ref(false)
let drawerOpenSeq = 0
const isEdit = ref(false)
const taskFavorite = ref(false)
const taskFavoriteReady = ref(false)
const taskObjectRef = computed(() => {
  const id = normalizePositiveId(form.task.id)
  const spaceId = normalizePositiveId(space?.id)
  return isEdit.value && id && spaceId ? { type: 'TASK', id, spaceId } : null
})
const unsubTaskFav = onFavoriteChanged(({ ref: changedRef, favorite: next }) => {
  if (taskObjectRef.value && refKey(changedRef) === refKey(taskObjectRef.value)) {
    taskFavorite.value = Boolean(next)
  }
})
onBeforeUnmount(() => unsubTaskFav?.())
const loading = ref(false)
const formRef = ref(null)
const sqlEditorRef = ref(null)
const lockedWorkflowId = ref(null)
const taskNameError = ref('')
const taskNameChecking = ref(false)
const originalTaskName = ref('')
const workflowOptions = ref([])
const isWriteTask = ref(false)
const contextDolphinConfigId = ref(null)
const openedFromRelatedTask = ref(false)
// Data Studio「存为任务」带来的执行目标（门户连接 + Schema）；仅用于展示与必填约束，不推断调度数据源
const queryTarget = ref(null)
const queryTargetLabel = computed(() => {
  const target = queryTarget.value
  if (!target) return ''
  const source = target.sourceName ? `${target.sourceName}（ID ${target.sourceId}）` : `连接 ID ${target.sourceId}`
  return target.dbName ? `${source} / ${target.dbName}` : source
})

const datasourceOptions = ref([])
const datasourceLoading = ref(false)
const datasourceError = ref('')
let datasourceSeq = 0
const isSpaceManager = computed(() => Boolean(authStore.isAdmin || space?.role === 'ADMIN'))
const selectedSpaceDatasource = computed(() => (
  datasourceOptions.value.find((item) => Number(item?.id) === Number(form.task.spaceDatasourceId)) || null
))
const goToSpaceDatasources = () => {
  const query = { tab: 'datasource' }
  if (space?.id) query.spaceId = space.id
  router.push({ path: '/settings', query })
}
const tableOptions = ref([])
const tableLoading = ref(false)
const tableOptionCache = reactive({})

const analysisLoading = ref(false)
const analysisError = ref('')
const sqlAnalysis = reactive({
  inputRefs: [],
  outputRefs: [],
  unmatched: [],
  ambiguous: []
})

const analysisReady = ref(false)

let tableSearchTimer = null
let taskNameCheckTimer = null
let sqlAnalyzeTimer = null
let analyzeSeq = 0
let pendingAnalysis = null
let releaseAnalysis = null

const form = reactive({
  task: createDefaultTaskModel(),
  inputTableIds: [],
  outputTableIds: [],
  batchSync: createEmptyBatchSyncFormState()
})

const batchSync = form.batchSync
const isBatchSyncNode = computed(() => (
  String(form.task.dolphinNodeType || '').trim().toUpperCase() === BATCH_SYNC_NODE_TYPE
))

const isScriptNode = computed(() => ['SHELL', 'PYTHON'].includes(form.task.dolphinNodeType))

const batchSyncEditorMode = ref('form')
const batchSyncCodeText = ref('')
const batchSyncCodeError = ref(null)

const portalDatasources = ref([])
const portalDatasourceLoading = ref(false)
const portalDatasourceError = ref('')
let portalDatasourceSeq = 0

const sourceTableOptions = ref([])
const sourceTableLoading = ref(false)
const sourceTableInfo = ref(null)
const sourceFields = ref([])
const sourceMetaLoading = ref(false)
const sourceMetaError = ref('')
let sourceTableSearchSeq = 0
let sourceTableMetaSeq = 0
let sourceTableSearchTimer = null

const targetTableOptions = ref([])
const targetTableLoading = ref(false)
const targetTableInfo = ref(null)
const targetFields = ref([])
const targetMetaLoading = ref(false)
const targetMetaError = ref('')
let targetTableSearchSeq = 0
let targetTableMetaSeq = 0
let targetTableSearchTimer = null

const batchSyncDatasourceOptions = computed(() => (
  portalDatasources.value.filter(isBatchSyncSupportedDatasource)
))

const selectedSourceCluster = computed(() => (
  batchSyncDatasourceOptions.value.find((item) => item.clusterName === batchSync.source.datasource) || null
))

const selectedTargetCluster = computed(() => (
  batchSyncDatasourceOptions.value.find((item) => item.clusterName === batchSync.target.datasource) || null
))

const selectedSourceEngineType = computed(() => (
  String(selectedSourceCluster.value?.sourceType || '').trim().toUpperCase()
))

const selectedTargetEngineType = computed(() => (
  String(selectedTargetCluster.value?.sourceType || '').trim().toUpperCase()
))

const batchSyncSourceDatasourceOptions = computed(() => batchSyncDatasourceOptions.value)

const batchSyncTargetDatasourceOptions = computed(() => {
  const allowedTargets = new Set(getAllowedTargetTypes(selectedSourceEngineType.value))
  return batchSyncDatasourceOptions.value.filter((item) => (
    allowedTargets.has(String(item.sourceType || '').trim().toUpperCase())
  ))
})

const isTargetMetaLoaded = computed(() => {
  const cluster = selectedTargetCluster.value
  const qualifiedTable = batchSync.target.table
  const info = targetTableInfo.value
  if (!cluster?.id || !qualifiedTable || !info) return false
  return Number(info.clusterId) === Number(cluster.id) && formatTwoPartTableName(info) === qualifiedTable
})

const selectedTargetTableModel = computed(() => (
  String(targetTableInfo.value?.tableModel || '').trim().toUpperCase()
))

const selectedTargetKeyColumns = computed(() => (
  parseDorisKeyColumns(targetTableInfo.value?.keyColumns)
))

const selectedTargetPartitionInfo = computed(() => (
  extractSingleDorisPartitionColumn(targetTableInfo.value?.partitionColumn)
))

const availableWriteModes = computed(() => (
  getAvailableWriteModes(selectedTargetEngineType.value, selectedTargetTableModel.value, {
    targetMetaLoaded: isTargetMetaLoaded.value
  })
))

const dorisTargetModelWarning = computed(() => {
  if (selectedTargetEngineType.value !== 'DORIS') {
    return ''
  }
  const model = selectedTargetTableModel.value
  if (!model) {
    return isTargetMetaLoaded.value
      ? `当前 Doris 目标表 ${batchSync.target.table} 缺少表模型元数据（tableModel），暂不支持选择写入模式，请先重新采集该表元数据`
      : ''
  }
  if (model === 'DUPLICATE') {
    if (batchSync.target.writeMode !== 'overwrite') {
      return 'Doris DUPLICATE 模型表仅支持切片覆盖（overwrite）写入模式（append 仅支持 UNIQUE 模型表），请切换为 overwrite 并指定切片列'
    }
  } else if (model !== 'UNIQUE') {
    return `Doris 目标仅支持 UNIQUE（append / overwrite）与 DUPLICATE（仅 overwrite）模型表，当前表模型为 ${model}`
  }

  if (isTargetMetaLoaded.value && batchSync.target.writeMode === 'overwrite') {
    const sliceCol = String(batchSync.target.partitionColumn || '').trim()
    if (model === 'UNIQUE') {
      const keyCols = selectedTargetKeyColumns.value
      if (keyCols.length === 0) {
        return `Doris UNIQUE 模型目标表 ${batchSync.target.table} 缺少 Unique Key 列元数据（keyColumns），请先重新采集该表元数据后再使用 overwrite`
      }
      if (sliceCol && !keyCols.some((col) => col.toLowerCase() === sliceCol.toLowerCase())) {
        return `Doris UNIQUE 模型目标表 ${batchSync.target.table} 使用 overwrite 模式时，切片列 ${sliceCol} 必须是该表 Unique Key 列之一（当前 Unique Key 列：${keyCols.join(', ')}）`
      }
    }
    const partInfo = selectedTargetPartitionInfo.value
    if (partInfo.partitioned) {
      if (!partInfo.singleColumn) {
        return `Doris 分区目标表 ${batchSync.target.table} 的分区定义为多列或表达式（${partInfo.raw}），不支持通过单切片列 overwrite 自动删除分区数据`
      }
      if (sliceCol && partInfo.singleColumn.toLowerCase() !== sliceCol.toLowerCase()) {
        return `Doris 分区目标表 ${batchSync.target.table} 使用 overwrite 模式时，切片列 ${sliceCol} 必须与表的分区列一致（当前分区列：${partInfo.singleColumn}）`
      }
    }
  }
  return ''
})

const dorisWriteModeHint = computed(() => {
  if (selectedTargetEngineType.value !== 'DORIS') {
    return ''
  }
  const model = selectedTargetTableModel.value
  const partInfo = isTargetMetaLoaded.value ? selectedTargetPartitionInfo.value : { partitioned: false, singleColumn: '', raw: '' }
  const partSuffix = partInfo.partitioned
    ? (partInfo.singleColumn
      ? `；分区表 overwrite 切片列须与分区列（${partInfo.singleColumn}）一致`
      : `；当前分区定义（${partInfo.raw}）为多列或表达式，不支持单切片列 overwrite`)
    : ''
  if (!model) {
    return isTargetMetaLoaded.value
      ? '当前 Doris 目标表缺少表模型元数据（tableModel），请先在元数据采集页面重新采集后再配置写入模式'
      : 'Doris 目标支持 Unique Key 表的追加（append）或切片覆盖（overwrite），Duplicate Key 表仅支持切片覆盖（overwrite）；不支持 upsert'
  }
  if (model === 'DUPLICATE') {
    return `当前 Doris 目标表为 Duplicate Key（DUPLICATE）模型，仅支持切片覆盖（overwrite），须指定切片列并配置工作流全局参数 biz_date${partSuffix}`
  }
  if (model === 'UNIQUE') {
    const keyCols = selectedTargetKeyColumns.value
    const keySuffix = keyCols.length > 0
      ? `；overwrite 切片列须为 Unique Key 列之一（${keyCols.join(', ')}）`
      : '；overwrite 需先重新采集 Unique Key 列元数据（keyColumns）'
    return `当前 Doris 目标表为 Unique Key（UNIQUE）模型，支持追加（append）与切片覆盖（overwrite），不支持 upsert${keySuffix}${partSuffix}`
  }
  return `当前 Doris 目标表为 ${model} 模型，不支持 SeaTunnel 同步写入；仅支持 Unique Key（append / overwrite）与 Duplicate Key（仅 overwrite）表`
})

const autoMatchedColumnPairs = computed(() => {
  const targetSet = new Set(targetFields.value.map((field) => field.fieldName).filter(Boolean))
  return sourceFields.value
    .map((field) => field.fieldName)
    .filter((name) => name && targetSet.has(name))
    .map((name) => ({ source: name, target: name }))
})

const effectiveMappedColumns = computed(() => {
  if (batchSync.columns.length > 0) {
    return batchSync.columns
      .filter((item) => item.source && item.target)
      .map((item) => ({ source: item.source.trim(), target: item.target.trim() }))
  }
  return autoMatchedColumnPairs.value
})

const sameNameMappedColumnOptions = computed(() => {
  const names = new Set()
  effectiveMappedColumns.value.forEach((item) => {
    if (item.source && item.source === item.target) {
      names.add(item.source)
    }
  })
  return [...names]
})

const mappedTargetColumnOptions = computed(() => {
  const names = new Set()
  if (effectiveMappedColumns.value.length > 0) {
    effectiveMappedColumns.value.forEach((item) => {
      if (item.target) names.add(item.target)
    })
  } else {
    targetFields.value.forEach((field) => {
      if (field?.fieldName) names.add(field.fieldName)
    })
  }
  return [...names]
})

const isCollectedTableRecord = (record) => (
  record?.isSynced === 1 || record?.isSynced === true
)

const buildBatchSyncSelectTableOptions = (rawOptions, selectedValue, tableInfo) => {
  const seen = new Set()
  const result = []
  const pushOption = (option) => {
    const value = formatTwoPartTableName(option)
    if (!value || seen.has(value)) return
    seen.add(value)
    const collected = isCollectedTableRecord(option)
    const comment = option?.tableComment ? ` (${option.tableComment})` : ''
    const disabledSuffix = collected ? '' : '（未采集物理元数据，不可用于 SeaTunnel 同步）'
    result.push({
      id: option?.id ?? null,
      value,
      label: `${value}${comment}${disabledSuffix}`,
      disabled: !collected,
      raw: option
    })
  }
  ;(rawOptions || []).forEach(pushOption)
  if (tableInfo) pushOption(tableInfo)
  if (selectedValue && !seen.has(selectedValue)) {
    result.push({ id: null, value: selectedValue, label: selectedValue, disabled: false, raw: null })
  }
  return result
}

const availableSourceTableOptions = computed(() => (
  buildBatchSyncSelectTableOptions(sourceTableOptions.value, batchSync.source.table, sourceTableInfo.value)
))

const availableTargetTableOptions = computed(() => (
  buildBatchSyncSelectTableOptions(targetTableOptions.value, batchSync.target.table, targetTableInfo.value)
))

const derivedSourceLineageText = computed(() => {
  const ds = String(batchSync.source.datasource || '').trim()
  const tbl = String(batchSync.source.table || '').trim()
  if (!ds && !tbl) return '未配置'
  return [ds, tbl].filter(Boolean).join(' / ')
})

const derivedTargetLineageText = computed(() => {
  const ds = String(batchSync.target.datasource || '').trim()
  const tbl = String(batchSync.target.table || '').trim()
  if (!ds && !tbl) return '未配置'
  return [ds, tbl].filter(Boolean).join(' / ')
})

const applyBatchSyncFormState = (next) => {
  const normalized = next || createEmptyBatchSyncFormState()
  batchSync.source.datasource = normalized.source.datasource
  batchSync.source.table = normalized.source.table
  batchSync.source.where = normalized.source.where
  batchSync.target.datasource = normalized.target.datasource
  batchSync.target.table = normalized.target.table
  batchSync.target.writeMode = normalized.target.writeMode
  batchSync.target.partitionColumn = normalized.target.partitionColumn
  batchSync.target.primaryKeys = [...normalized.target.primaryKeys]
  batchSync.columns = normalized.columns.map((item) => ({ ...item }))
  batchSync.settings.parallelism = normalized.settings.parallelism
  batchSync.settings.batchSize = normalized.settings.batchSize
}

const clearBatchSyncSide = (side) => {
  if (side === 'source') {
    sourceTableSearchSeq += 1
    sourceTableMetaSeq += 1
    if (sourceTableSearchTimer) {
      clearTimeout(sourceTableSearchTimer)
      sourceTableSearchTimer = null
    }
    sourceTableOptions.value = []
    sourceTableLoading.value = false
    sourceTableInfo.value = null
    sourceFields.value = []
    sourceMetaLoading.value = false
    sourceMetaError.value = ''
  } else {
    targetTableSearchSeq += 1
    targetTableMetaSeq += 1
    if (targetTableSearchTimer) {
      clearTimeout(targetTableSearchTimer)
      targetTableSearchTimer = null
    }
    targetTableOptions.value = []
    targetTableLoading.value = false
    targetTableInfo.value = null
    targetFields.value = []
    targetMetaLoading.value = false
    targetMetaError.value = ''
  }
}

const resetBatchSyncState = () => {
  portalDatasourceSeq += 1
  portalDatasourceLoading.value = false
  portalDatasourceError.value = ''
  clearBatchSyncSide('source')
  clearBatchSyncSide('target')
  applyBatchSyncFormState(createEmptyBatchSyncFormState())
  batchSyncEditorMode.value = 'form'
  batchSyncCodeText.value = ''
  batchSyncCodeError.value = null
}

const fetchPortalDatasources = async () => {
  const seq = ++portalDatasourceSeq
  portalDatasourceLoading.value = true
  portalDatasourceError.value = ''
  try {
    const res = await dorisClusterApi.list()
    if (seq !== portalDatasourceSeq || !visible.value) return
    portalDatasources.value = Array.isArray(res) ? res : []
  } catch (error) {
    if (seq !== portalDatasourceSeq || !visible.value) return
    console.error('获取门户数据源列表失败:', error)
    portalDatasources.value = []
    portalDatasourceError.value = '门户数据源加载失败，请稍后重试'
  } finally {
    if (seq === portalDatasourceSeq) portalDatasourceLoading.value = false
  }
}

const loadBatchSyncTableMetadata = async (side, tableId, expectedTableName = '') => {
  if (!tableId) return
  const isSource = side === 'source'
  const seq = isSource ? ++sourceTableMetaSeq : ++targetTableMetaSeq
  if (isSource) {
    sourceMetaLoading.value = true
    sourceMetaError.value = ''
  } else {
    targetMetaLoading.value = true
    targetMetaError.value = ''
  }

  try {
    const [detail, fields] = await Promise.all([
      tableApi.getById(tableId),
      tableApi.getFields(tableId)
    ])
    const currentSeq = isSource ? sourceTableMetaSeq : targetTableMetaSeq
    if (seq !== currentSeq || !visible.value || !isBatchSyncNode.value) return

    const activeFields = Array.isArray(fields)
      ? fields.filter((item) => item && item.fieldName && item.deleted !== 1)
      : []

    if (isSource) {
      sourceTableInfo.value = detail || null
      sourceFields.value = activeFields
      sourceMetaError.value = ''
    } else {
      targetTableInfo.value = detail || null
      targetFields.value = activeFields
      targetMetaError.value = ''
    }
  } catch (error) {
    const currentSeq = isSource ? sourceTableMetaSeq : targetTableMetaSeq
    if (seq !== currentSeq || !visible.value) return
    console.error(`加载${isSource ? '源' : '目标'}表元数据失败:`, error)
    const tableLabel = expectedTableName || (isSource ? batchSync.source.table : batchSync.target.table) || String(tableId)
    if (isSource) {
      sourceTableInfo.value = null
      sourceFields.value = []
      sourceMetaError.value = `加载源表 ${tableLabel} 元数据失败，请重试`
    } else {
      targetTableInfo.value = null
      targetFields.value = []
      targetMetaError.value = `加载目标表 ${tableLabel} 元数据失败，请重试`
    }
  } finally {
    const currentSeq = isSource ? sourceTableMetaSeq : targetTableMetaSeq
    if (seq === currentSeq) {
      if (isSource) sourceMetaLoading.value = false
      else targetMetaLoading.value = false
    }
  }
}

const searchBatchSyncTables = async (side, query) => {
  const isSource = side === 'source'
  const cluster = isSource ? selectedSourceCluster.value : selectedTargetCluster.value
  const params = buildTableSearchParams(cluster?.id, query, 30)
  const seq = isSource ? ++sourceTableSearchSeq : ++targetTableSearchSeq

  if (!params) {
    if (isSource) {
      sourceTableOptions.value = []
      sourceTableLoading.value = false
    } else {
      targetTableOptions.value = []
      targetTableLoading.value = false
    }
    return
  }

  if (isSource) sourceTableLoading.value = true
  else targetTableLoading.value = true

  try {
    const res = await tableApi.searchOptions(params)
    const currentSeq = isSource ? sourceTableSearchSeq : targetTableSearchSeq
    const activeCluster = isSource ? selectedSourceCluster.value : selectedTargetCluster.value
    if (seq !== currentSeq || !visible.value || !isBatchSyncNode.value || activeCluster?.id !== cluster.id) {
      return
    }
    const list = Array.isArray(res) ? res : []
    if (isSource) sourceTableOptions.value = list
    else targetTableOptions.value = list
  } catch (error) {
    const currentSeq = isSource ? sourceTableSearchSeq : targetTableSearchSeq
    if (seq !== currentSeq || !visible.value) return
    console.error(`搜索${isSource ? '源' : '目标'}表失败:`, error)
  } finally {
    const currentSeq = isSource ? sourceTableSearchSeq : targetTableSearchSeq
    if (seq === currentSeq) {
      if (isSource) sourceTableLoading.value = false
      else targetTableLoading.value = false
    }
  }
}

const handleSourceTableSearch = (query) => {
  if (sourceTableSearchTimer) clearTimeout(sourceTableSearchTimer)
  const keyword = String(query || '').trim()
  if (!keyword) {
    sourceTableSearchSeq += 1
    sourceTableOptions.value = []
    sourceTableLoading.value = false
    return
  }
  sourceTableSearchTimer = setTimeout(() => {
    searchBatchSyncTables('source', keyword)
  }, 200)
}

const handleTargetTableSearch = (query) => {
  if (targetTableSearchTimer) clearTimeout(targetTableSearchTimer)
  const keyword = String(query || '').trim()
  if (!keyword) {
    targetTableSearchSeq += 1
    targetTableOptions.value = []
    targetTableLoading.value = false
    return
  }
  targetTableSearchTimer = setTimeout(() => {
    searchBatchSyncTables('target', keyword)
  }, 200)
}

const handleBatchSyncSourceDatasourceChange = () => {
  batchSync.source.table = ''
  batchSync.columns = []
  batchSync.target.partitionColumn = ''
  clearBatchSyncSide('source')

  if (
    batchSync.target.datasource
    && selectedSourceEngineType.value
    && selectedTargetEngineType.value
    && !isAllowedSyncDirection(selectedSourceEngineType.value, selectedTargetEngineType.value)
  ) {
    batchSync.target.datasource = ''
    batchSync.target.table = ''
    batchSync.target.writeMode = 'append'
    batchSync.target.partitionColumn = ''
    batchSync.target.primaryKeys = []
    clearBatchSyncSide('target')
  }
}

const handleBatchSyncTargetDatasourceChange = () => {
  batchSync.target.table = ''
  batchSync.target.partitionColumn = ''
  batchSync.target.primaryKeys = []
  batchSync.columns = []
  clearBatchSyncSide('target')

  if (!availableWriteModes.value.includes(batchSync.target.writeMode)) {
    batchSync.target.writeMode = availableWriteModes.value[0] || 'append'
  }
}

const handleSourceTableChange = (tableValue) => {
  sourceTableMetaSeq += 1
  sourceTableInfo.value = null
  sourceFields.value = []
  sourceMetaError.value = ''
  if (!tableValue) return
  const matched = availableSourceTableOptions.value.find((opt) => opt.value === tableValue)
  if (matched?.disabled) {
    batchSync.source.table = ''
    ElMessage.warning('该源表尚未采集物理元数据，不可用于 SeaTunnel 同步')
    return
  }
  if (matched?.id) {
    loadBatchSyncTableMetadata('source', matched.id, tableValue)
  }
}

const handleTargetTableChange = (tableValue) => {
  targetTableMetaSeq += 1
  targetTableInfo.value = null
  targetFields.value = []
  targetMetaError.value = ''
  if (!tableValue) return
  const matched = availableTargetTableOptions.value.find((opt) => opt.value === tableValue)
  if (matched?.disabled) {
    batchSync.target.table = ''
    ElMessage.warning('该目标表尚未采集物理元数据，不可用于 SeaTunnel 同步')
    return
  }
  if (matched?.id) {
    loadBatchSyncTableMetadata('target', matched.id, tableValue)
  }
}

const handleWriteModeChange = (mode) => {
  if (mode !== 'overwrite') {
    batchSync.target.partitionColumn = ''
  }
  if (mode !== 'upsert') {
    batchSync.target.primaryKeys = []
  }
}

const fillSameNameColumns = () => {
  batchSync.columns = autoMatchedColumnPairs.value.map((pair) => ({ ...pair }))
}

const addColumnMappingRow = () => {
  batchSync.columns.push({ source: '', target: '' })
}

const removeColumnMappingRow = (index) => {
  batchSync.columns.splice(index, 1)
}

const clearColumnMappings = () => {
  batchSync.columns = []
}

const doesLoadedSideMatchSelection = (side) => {
  const isSource = side === 'source'
  const cluster = isSource ? selectedSourceCluster.value : selectedTargetCluster.value
  const qualifiedTable = isSource ? batchSync.source.table : batchSync.target.table
  const info = isSource ? sourceTableInfo.value : targetTableInfo.value
  if (!cluster?.id || !qualifiedTable || !info) return false
  return Number(info.clusterId) === Number(cluster.id) && formatTwoPartTableName(info) === qualifiedTable
}

const hydrateBatchSyncSideByName = async (side) => {
  const isSource = side === 'source'
  const cluster = isSource ? selectedSourceCluster.value : selectedTargetCluster.value
  const qualifiedTable = isSource ? batchSync.source.table : batchSync.target.table

  // 立即清理旧表详情、字段与旧错误，防止异步完成前由旧元数据参与校验或展示
  if (isSource) {
    sourceTableMetaSeq += 1
    sourceTableInfo.value = null
    sourceFields.value = []
    sourceMetaError.value = ''
  } else {
    targetTableMetaSeq += 1
    targetTableInfo.value = null
    targetFields.value = []
    targetMetaError.value = ''
  }

  if (!cluster?.id || !qualifiedTable) {
    clearBatchSyncSide(side)
    return
  }

  const { dbName, tableName } = splitTwoPartTableName(qualifiedTable)
  if (!tableName) {
    if (isSource) sourceMetaLoading.value = false
    else targetMetaLoading.value = false
    return
  }

  const searchSeq = isSource ? ++sourceTableSearchSeq : ++targetTableSearchSeq
  if (isSource) sourceMetaLoading.value = true
  else targetMetaLoading.value = true

  try {
    const params = { clusterId: cluster.id, keyword: tableName, limit: 30 }
    if (dbName) params.dbName = dbName
    const res = await tableApi.searchOptions(params)
    const currentSeq = isSource ? sourceTableSearchSeq : targetTableSearchSeq
    const activeCluster = isSource ? selectedSourceCluster.value : selectedTargetCluster.value
    const activeTable = isSource ? batchSync.source.table : batchSync.target.table
    if (
      searchSeq !== currentSeq
      || !visible.value
      || !isBatchSyncNode.value
      || activeCluster?.id !== cluster.id
      || activeTable !== qualifiedTable
    ) {
      return
    }
    const list = Array.isArray(res) ? res : []
    if (isSource) sourceTableOptions.value = list
    else targetTableOptions.value = list

    const exact = list.find((item) => formatTwoPartTableName(item) === qualifiedTable)
    if (exact?.id) {
      await loadBatchSyncTableMetadata(side, exact.id, qualifiedTable)
    } else {
      if (isSource) {
        sourceMetaError.value = `未在数据源 ${cluster.clusterName} 下找到表 ${qualifiedTable}`
        sourceMetaLoading.value = false
      } else {
        targetMetaError.value = `未在数据源 ${cluster.clusterName} 下找到表 ${qualifiedTable}`
        targetMetaLoading.value = false
      }
    }
  } catch (error) {
    const currentSeq = isSource ? sourceTableSearchSeq : targetTableSearchSeq
    if (searchSeq !== currentSeq || !visible.value) return
    console.error(`解析${isSource ? '源' : '目标'}表元数据失败:`, error)
    if (isSource) {
      sourceTableInfo.value = null
      sourceFields.value = []
      sourceMetaError.value = `加载源表 ${qualifiedTable} 元数据失败，请重试`
      sourceMetaLoading.value = false
    } else {
      targetTableInfo.value = null
      targetFields.value = []
      targetMetaError.value = `加载目标表 ${qualifiedTable} 元数据失败，请重试`
      targetMetaLoading.value = false
    }
  }
}

const syncChangedSidesOnCodeUpdate = (prevSource, prevTarget) => {
  if (
    batchSync.source.datasource !== prevSource.datasource
    || batchSync.source.table !== prevSource.table
  ) {
    clearBatchSyncSide('source')
  }
  if (
    batchSync.target.datasource !== prevTarget.datasource
    || batchSync.target.table !== prevTarget.table
  ) {
    clearBatchSyncSide('target')
  }
}

const handleBatchSyncCodeInput = (nextText) => {
  batchSyncCodeText.value = nextText
  const parsed = parseBatchSyncDefinition(nextText)
  if (parsed.ok) {
    const prevSource = { datasource: batchSync.source.datasource, table: batchSync.source.table }
    const prevTarget = { datasource: batchSync.target.datasource, table: batchSync.target.table }
    batchSyncCodeError.value = null
    applyBatchSyncFormState(toBatchSyncFormState(parsed.value))
    syncChangedSidesOnCodeUpdate(prevSource, prevTarget)
  } else {
    batchSyncCodeError.value = parsed.error
  }
}

const handleBatchSyncModeSwitch = async (nextMode) => {
  if (nextMode === batchSyncEditorMode.value) return
  if (nextMode === 'code') {
    const config = buildBatchSyncConfigFromForm(batchSync)
    batchSyncCodeText.value = formatBatchSyncYaml(config)
    batchSyncCodeError.value = null
    batchSyncEditorMode.value = 'code'
    return
  }

  const parsed = parseBatchSyncDefinition(batchSyncCodeText.value)
  if (!parsed.ok) {
    batchSyncCodeError.value = parsed.error
    notifyError(`定义存在语法或结构错误（第 ${parsed.error.line} 行第 ${parsed.error.col} 列），请修正后再切换`)
    return
  }

  const prevSource = { datasource: batchSync.source.datasource, table: batchSync.source.table }
  const prevTarget = { datasource: batchSync.target.datasource, table: batchSync.target.table }
  batchSyncCodeError.value = null
  applyBatchSyncFormState(toBatchSyncFormState(parsed.value))
  syncChangedSidesOnCodeUpdate(prevSource, prevTarget)
  batchSyncEditorMode.value = 'form'

  const tasks = []
  if (!doesLoadedSideMatchSelection('source') || sourceMetaError.value) {
    tasks.push(hydrateBatchSyncSideByName('source'))
  }
  if (!doesLoadedSideMatchSelection('target') || targetMetaError.value) {
    tasks.push(hydrateBatchSyncSideByName('target'))
  }
  await Promise.all(tasks)
}

const fetchWorkflowOptions = async () => {
  try {
    const res = await workflowApi.list({ pageNum: 1, pageSize: 200 })
    workflowOptions.value = res.records || []
  } catch (error) {
    console.error('获取工作流列表失败:', error)
  }
}

const fetchDatasourceOptions = async () => {
  const seq = ++datasourceSeq
  datasourceLoading.value = true
  datasourceError.value = ''
  datasourceOptions.value = []
  try {
    const res = await taskApi.fetchSpaceDatasources(space?.id)
    if (seq !== datasourceSeq || !visible.value) return
    datasourceOptions.value = Array.isArray(res) ? res : []
    if (!isEdit.value && !form.task.spaceDatasourceId && queryTarget.value?.sourceId != null) {
      const matched = datasourceOptions.value.find(
        (item) => Number(item?.clusterId) === Number(queryTarget.value.sourceId)
      )
      if (matched?.id != null) {
        form.task.spaceDatasourceId = matched.id
      }
    }
  } catch (error) {
    if (seq !== datasourceSeq || !visible.value) return
    console.error('获取空间数据源失败:', error)
    datasourceError.value = '空间数据源加载失败，请稍后重试'
  } finally {
    if (seq === datasourceSeq) datasourceLoading.value = false
  }
}

const outputTableRule = [{ type: 'array', required: true, min: 1, message: '请选择至少一个输出表', trigger: 'change' }]

const rules = computed(() => {
  const baseRules = {
    'task.taskName': [{ required: true, message: '请输入任务名称', trigger: 'blur' }]
  }

  if (isBatchSyncNode.value) {
    if (batchSyncEditorMode.value === 'code') {
      return baseRules
    }
    return {
      ...baseRules,
      'batchSync.source.datasource': [{ required: true, message: '请选择源数据源', trigger: 'change' }],
      'batchSync.source.table': [{ required: true, message: '请选择源表', trigger: 'change' }],
      'batchSync.target.datasource': [{ required: true, message: '请选择目标数据源', trigger: 'change' }],
      'batchSync.target.table': [{ required: true, message: '请选择目标表', trigger: 'change' }],
      'batchSync.target.writeMode': [{ required: true, message: '请选择写入模式', trigger: 'change' }],
      ...(batchSync.target.writeMode === 'overwrite'
        ? { 'batchSync.target.partitionColumn': [{ required: true, message: '请指定切片列', trigger: 'change' }] }
        : {}),
      ...(batchSync.target.writeMode === 'upsert'
        ? { 'batchSync.target.primaryKeys': [{ type: 'array', required: true, min: 1, message: '请选择至少一个主键列', trigger: 'change' }] }
        : {})
    }
  }

  const nonBatchSyncBase = {
    ...baseRules,
    outputTableIds: outputTableRule
  }

  if (form.task.dolphinNodeType === 'SQL') {
    return {
      ...nonBatchSyncBase,
      'task.spaceDatasourceId': [{ required: true, message: '请选择数据源', trigger: 'change' }],
      'task.taskSql': [{ required: true, message: 'SQL 脚本不能为空', trigger: 'blur' }]
    }
  }

  if (isScriptNode.value) {
    return {
      ...baseRules,
      'task.taskSql': [{ required: true, message: '脚本内容不能为空', trigger: 'blur' }]
    }
  }

  return nonBatchSyncBase
})

const availableTableOptions = computed(() => {
  const seen = new Set()
  const result = []

  const append = (option) => {
    if (!option || !option.id || seen.has(option.id)) return
    result.push(option)
    seen.add(option.id)
  }

  tableOptions.value.forEach(append)
  ;[...(form.inputTableIds || []), ...(form.outputTableIds || [])].forEach((id) => {
    const cached = tableOptionCache[id]
    if (cached) append(cached)
  })

  return result
})

const analysisSummary = computed(() => {
  const refs = [...(sqlAnalysis.inputRefs || []), ...(sqlAnalysis.outputRefs || [])]
  let matched = 0
  let ambiguous = 0
  let unmatched = 0

  refs.forEach((item) => {
    const status = String(item?.matchStatus || '')
    if (status === 'matched') matched += 1
    else if (status === 'ambiguous') ambiguous += 1
    else if (status === 'unmatched') unmatched += 1
  })

  return { matched, ambiguous, unmatched }
})

const matchedTableIds = (refs) => [...new Set(refs
  .filter((item) => item?.matchStatus === 'matched' && item?.chosenTable?.tableId)
  .map((item) => item.chosenTable.tableId))]

const suggestedInputs = computed(() => matchedTableIds(sqlAnalysis.inputRefs))
const suggestedOutputs = computed(() => matchedTableIds(sqlAnalysis.outputRefs))

const lineageDiff = computed(() => {
  const added = []
  const removed = []
  for (const [label, selected, suggested, refs] of [
    ['输入表', form.inputTableIds, suggestedInputs.value, sqlAnalysis.inputRefs],
    ['输出表', form.outputTableIds, suggestedOutputs.value, sqlAnalysis.outputRefs]
  ]) {
    const name = (id) => tableOptionCache[id]?.qualifiedName
      || refs.find((item) => item.chosenTable?.tableId === id)?.rawName || String(id)
    const selectedSet = new Set(selected)
    const suggestedSet = new Set(suggested)
    added.push(...suggested.filter((id) => !selectedSet.has(id)).map((id) => `${label} ${name(id)}`))
    removed.push(...[...selectedSet].filter((id) => !suggestedSet.has(id)).map((id) => `${label} ${name(id)}`))
  }
  return { added, removed }
})

const hasLineageDiff = computed(() => analysisReady.value
  && (lineageDiff.value.added.length > 0 || lineageDiff.value.removed.length > 0))

const canReAnalyze = computed(() => {
  const sqlText = String(form.task.taskSql || '').trim()
  return visible.value && form.task.dolphinNodeType === 'SQL' && !!sqlText && !analysisLoading.value
})

const sqlHighlights = computed(() => {
  const highlights = []
  const collect = (items = []) => {
    items.forEach((item) => {
      ;(item?.spans || []).forEach((span) => {
        const from = Number(span?.from)
        const to = Number(span?.to)
        if (!Number.isFinite(from) || !Number.isFinite(to) || to <= from) return
        highlights.push({ from, to, status: item?.matchStatus || 'matched' })
      })
    })
  }

  collect(sqlAnalysis.inputRefs)
  collect(sqlAnalysis.outputRefs)
  return highlights
})

const formatTableOptionLabel = (option) => {
  if (!option) return ''
  const pieces = [option.tableName || '']
  const meta = []

  const sourceMeta = [option.clusterName, option.sourceType].filter(Boolean).join('/')
  if (sourceMeta) meta.push(sourceMeta)
  if (option.layer) meta.push(option.layer)
  if (option.dbName) meta.push(option.dbName)

  if (meta.length) pieces.push(`(${meta.join(' / ')})`)
  return pieces.join(' ')
}

const upsertTableOptions = (items = []) => {
  items.forEach((item) => {
    if (item && item.id) {
      tableOptionCache[item.id] = item
    }
  })
}

const fetchTableOptions = async (keyword) => {
  if (!keyword) {
    tableOptions.value = []
    return
  }

  tableLoading.value = true
  try {
    const result = await tableApi.searchOptions({ keyword, limit: 20 })
    const list = Array.isArray(result) ? result : []
    tableOptions.value = list
    upsertTableOptions(list)
  } catch (error) {
    console.error('远程搜索表失败:', error)
  } finally {
    tableLoading.value = false
  }
}

const handleTableSearch = (query) => {
  const keyword = query ? query.trim() : ''
  if (tableSearchTimer) clearTimeout(tableSearchTimer)
  if (!keyword) {
    tableOptions.value = []
    return
  }
  tableSearchTimer = setTimeout(() => {
    fetchTableOptions(keyword)
  }, 300)
}

const ensureTableOptionsLoaded = async (ids = []) => {
  const uniqueIds = [...new Set(ids)].filter((id) => id && !tableOptionCache[id])
  if (!uniqueIds.length) return

  try {
    const tables = await Promise.all(uniqueIds.map(async (id) => {
      try {
        return await tableApi.getById(id)
      } catch (error) {
        // 保留任务已有的关联 ID，单表拒绝不影响其他选项的展示。
        if (error.response?.status === 403) return null
        throw error
      }
    }))
    const options = tables.filter(Boolean).map((table) => ({
      id: table.id,
      tableName: table.tableName,
      tableComment: table.tableComment,
      layer: table.layer,
      dbName: table.dbName,
      clusterId: table.clusterId,
      qualifiedName: table.dbName && table.tableName ? `${table.dbName}.${table.tableName}` : table.tableName
    }))
    upsertTableOptions(options)
  } catch (error) {
    console.error('加载表选项失败:', error)
  }
}

const setTableSelections = (inputIds = [], outputIds = []) => {
  form.inputTableIds = [...new Set((inputIds || []).filter(Boolean))]
  form.outputTableIds = [...new Set((outputIds || []).filter(Boolean))]
}

const clearSqlAnalysis = () => {
  analysisReady.value = false
  analysisLoading.value = false
  analysisError.value = ''
  sqlAnalysis.inputRefs = []
  sqlAnalysis.outputRefs = []
  sqlAnalysis.unmatched = []
  sqlAnalysis.ambiguous = []
}

const cancelPendingAnalyze = () => {
  analyzeSeq += 1
  releaseAnalysis?.()
  releaseAnalysis = null
  pendingAnalysis = null
  analysisReady.value = false
  if (sqlAnalyzeTimer) {
    clearTimeout(sqlAnalyzeTimer)
    sqlAnalyzeTimer = null
  }
  analysisLoading.value = false
}

const runSqlAnalyze = async (sqlText, autoApply, seq) => {
  analysisLoading.value = true
  analysisReady.value = false
  analysisError.value = ''

  try {
    const result = await taskApi.analyzeSqlTables({
      sql: sqlText,
      nodeType: form.task.dolphinNodeType
    })

    if (seq !== analyzeSeq || !visible.value) return

    sqlAnalysis.inputRefs = Array.isArray(result?.inputRefs) ? result.inputRefs : []
    sqlAnalysis.outputRefs = Array.isArray(result?.outputRefs) ? result.outputRefs : []
    sqlAnalysis.unmatched = Array.isArray(result?.unmatched) ? result.unmatched : []
    sqlAnalysis.ambiguous = Array.isArray(result?.ambiguous) ? result.ambiguous : []

    analysisReady.value = true
    if (autoApply && !form.task.lineageManual) {
      const inputs = suggestedInputs.value.length ? suggestedInputs.value : form.inputTableIds
      const outputs = suggestedOutputs.value.length ? suggestedOutputs.value : form.outputTableIds
      setTableSelections(inputs, outputs)
      void ensureTableOptionsLoaded([...inputs, ...outputs])
    }
  } catch (error) {
    if (seq !== analyzeSeq || !visible.value) return
    console.error('SQL 解析失败:', error)
    analysisError.value = error?.message || 'SQL 解析失败'
    sqlAnalysis.inputRefs = []
    sqlAnalysis.outputRefs = []
    sqlAnalysis.unmatched = []
    sqlAnalysis.ambiguous = []
  }
}

const startSqlAnalyze = (sqlText, autoApply = true) => {
  const seq = ++analyzeSeq
  const invalidated = new Promise((resolve) => { releaseAnalysis = resolve })
  pendingAnalysis = Promise.race([runSqlAnalyze(sqlText, autoApply, seq), invalidated]).finally(() => {
    if (seq === analyzeSeq) {
      analysisLoading.value = false
      pendingAnalysis = null
      releaseAnalysis = null
    }
  })
}

const scheduleSqlAnalyze = () => {
  cancelPendingAnalyze()
  clearSqlAnalysis()
  const sqlText = String(form.task.taskSql || '').trim()
  if (!visible.value || form.task.dolphinNodeType !== 'SQL' || !sqlText) return

  sqlAnalyzeTimer = setTimeout(() => {
    sqlAnalyzeTimer = null
    startSqlAnalyze(sqlText)
  }, 600)
}

const handleReAnalyzeClick = () => {
  if (!canReAnalyze.value) return
  cancelPendingAnalyze()
  startSqlAnalyze(String(form.task.taskSql).trim(), false)
}

const waitForSqlAnalyze = async (openSeq) => {
  while (visible.value && openSeq === drawerOpenSeq) {
    if (sqlAnalyzeTimer) {
      cancelPendingAnalyze()
      startSqlAnalyze(String(form.task.taskSql).trim())
    }
    if (!pendingAnalysis) return
    await pendingAnalysis
  }
}

const applyMatchedSuggestions = () => {
  if (!hasLineageDiff.value) return
  const inputs = suggestedInputs.value
  const outputs = suggestedOutputs.value
  setTableSelections(inputs, outputs)
  void ensureTableOptionsLoaded([...inputs, ...outputs])
  ElMessage.success('已应用 SQL 解析建议')
}

const analysisStatusText = (status) => {
  if (status === 'matched') return '命中'
  if (status === 'ambiguous') return '歧义'
  if (status === 'unmatched') return '未识别'
  return '未知'
}

const formatAnalyzeTarget = (item) => {
  if (!item) return '-'
  if (item.matchStatus === 'matched' && item.chosenTable) {
    const c = item.chosenTable
    const source = [c.clusterName, c.sourceType].filter(Boolean).join('/')
    const dbTable = [c.dbName, c.tableName].filter(Boolean).join('.')
    return [source, dbTable].filter(Boolean).join(' / ')
  }
  if (item.matchStatus === 'ambiguous') {
    return `候选 ${Array.isArray(item.candidates) ? item.candidates.length : 0} 个`
  }
  return '未匹配到平台元数据'
}

const focusAnalyzeRef = (item) => {
  const first = item?.spans?.[0]
  if (!first) return
  sqlEditorRef.value?.scrollToRange?.(first.from, first.to)
}

const goToMetadataSync = () => {
  if (!authStore.isAdmin) return
  const query = {}
  if (queryTarget.value?.sourceId) query.sourceId = queryTarget.value.sourceId
  if (queryTarget.value?.dbName) query.database = queryTarget.value.dbName
  window.open(router.resolve({ path: '/metadata-sync', query }).href, '_blank', 'noopener')
}

const activeWorkflowDolphinConfigId = computed(() => {
  const workflowId = Number(form.task.workflowId)
  if (!Number.isFinite(workflowId)) {
    return null
  }
  const workflow = workflowOptions.value.find(item => Number(item?.id) === workflowId)
  return workflow?.dolphinConfigId || null
})

const effectiveDolphinConfigId = computed(() => (
  props.dolphinConfigId
  || contextDolphinConfigId.value
  || activeWorkflowDolphinConfigId.value
  || null
))

const open = async (id = null, initialData = {}) => {
  deletedReference.value = false
  loadedNodeType.value = ''
  const seq = ++drawerOpenSeq
  drawerOpening.value = true
  try {
    visible.value = true
    loading.value = false
    isEdit.value = !!id
    taskFavorite.value = false
    contextDolphinConfigId.value = initialData.dolphinConfigId || null

    resetForm()
    queryTarget.value = !id && initialData.queryTarget?.sourceId ? { ...initialData.queryTarget } : null
    openedFromRelatedTask.value = Boolean(initialData.relation && initialData.tableId)
    lockedWorkflowId.value = null
    if (initialData.workflowId) {
      form.task.workflowId = initialData.workflowId
      lockedWorkflowId.value = initialData.workflowId
    }
    if (!id && initialData.dolphinNodeType) {
      form.task.dolphinNodeType = String(initialData.dolphinNodeType).trim().toUpperCase()
    }
    await fetchWorkflowOptions()
    if (seq !== drawerOpenSeq || !visible.value) return
    if (!id) {
      if (isBatchSyncNode.value) {
        await fetchPortalDatasources()
        batchSyncCodeText.value = formatBatchSyncYaml(buildBatchSyncConfigFromForm(batchSync))
      } else {
        await fetchDatasourceOptions()
      }
    }
    if (seq !== drawerOpenSeq || !visible.value) return

    if (id) {
      try {
        const taskData = (await taskApi.getById(id)) || {}
        if (seq !== drawerOpenSeq || !visible.value) return
        Object.assign(form.task, taskData)
        loadedNodeType.value = String(taskData.dolphinNodeType || '').trim().toUpperCase()
        form.task.lineageManual = Number(taskData.lineageManual) === 1 ? 1 : 0
        form.task.dolphinFlag = normalizeDolphinFlag(taskData.dolphinFlag)
        originalTaskName.value = form.task.taskName
        const refObj = taskObjectRef.value
        if (refObj) {
          Promise.resolve().then(() => personalObjectsApi.recordVisit(refObj)).catch(() => {})
          taskFavoriteReady.value = false
          personalObjectsApi.getState(refObj).then((state) => {
            if (seq !== drawerOpenSeq || !visible.value) return
            if (state) taskFavorite.value = Boolean(state.favorite)
            taskFavoriteReady.value = true
          }).catch(() => { if (seq === drawerOpenSeq) taskFavoriteReady.value = true })
        }

        if (isBatchSyncNode.value) {
          applyBatchSyncFormState(toBatchSyncFormState(taskData.syncConfig))
          batchSyncCodeText.value = formatBatchSyncYaml(
            taskData.syncConfig || buildBatchSyncConfigFromForm(batchSync)
          )
          batchSyncCodeError.value = null
          batchSyncEditorMode.value = 'form'

          const [, lineage] = await Promise.all([
            fetchPortalDatasources(),
            taskApi.getTaskLineage(id).catch(() => ({ inputTableIds: [], outputTableIds: [] }))
          ])
          if (seq !== drawerOpenSeq || !visible.value) return

          deletedReference.value = !!lineage?.deletedReference
          const inputIds = Array.isArray(lineage?.inputTableIds) ? lineage.inputTableIds : []
          const outputIds = Array.isArray(lineage?.outputTableIds) ? lineage.outputTableIds : []
          setTableSelections(inputIds, outputIds)

          await Promise.all([
            inputIds[0] ? loadBatchSyncTableMetadata('source', inputIds[0]) : hydrateBatchSyncSideByName('source'),
            outputIds[0] ? loadBatchSyncTableMetadata('target', outputIds[0]) : hydrateBatchSyncSideByName('target')
          ])
          if (seq !== drawerOpenSeq || !visible.value) return
        } else {
          await fetchDatasourceOptions()
          if (seq !== drawerOpenSeq || !visible.value) return

          const lineage = await taskApi.getTaskLineage(id)
          if (seq !== drawerOpenSeq || !visible.value) return
          deletedReference.value = !!lineage?.deletedReference
          const inputIds = Array.isArray(lineage.inputTableIds) ? lineage.inputTableIds : []
          const outputIds = Array.isArray(lineage.outputTableIds) ? lineage.outputTableIds : []
          setTableSelections(inputIds, outputIds)

          await ensureTableOptionsLoaded([...inputIds, ...outputIds])
          if (seq !== drawerOpenSeq || !visible.value) return
        }
      } catch (error) {
        if (seq !== drawerOpenSeq || signal?.aborted) return
        console.error(error)
        if (!form.task.id) return handleClose()
      }
    } else {
      if (initialData.taskSql) form.task.taskSql = initialData.taskSql
      if (initialData.taskName) form.task.taskName = initialData.taskName
      if (initialData.taskDesc) form.task.taskDesc = initialData.taskDesc

      if (initialData.relation && initialData.tableId) {
        const tableId = Number(initialData.tableId)
        if (Number.isFinite(tableId)) {
          await ensureTableOptionsLoaded([tableId])
          if (seq !== drawerOpenSeq || !visible.value) return
          if (initialData.relation === 'write') {
            setTableSelections([], [tableId])
            isWriteTask.value = true
            const tableInfo = tableOptionCache[tableId]
            if (tableInfo?.tableName) {
              form.task.taskName = tableInfo.tableName
            }
          } else if (initialData.relation === 'read') {
            setTableSelections([tableId], [])
          }
        }
      }
    }

    scheduleSqlAnalyze()
  } finally {
    if (seq === drawerOpenSeq) drawerOpening.value = false
  }
}

const safeResetOnClose = () => {
  drawerOpenSeq++
  drawerOpening.value = false
  datasourceSeq++
  datasourceLoading.value = false
  portalDatasourceSeq++
  portalDatasourceLoading.value = false
  clearBatchSyncSide('source')
  clearBatchSyncSide('target')
  cancelPendingAnalyze()
  if (tableSearchTimer) {
    clearTimeout(tableSearchTimer)
    tableSearchTimer = null
  }
  if (taskNameCheckTimer) {
    clearTimeout(taskNameCheckTimer)
    taskNameCheckTimer = null
  }
  taskNameChecking.value = false
  loading.value = false
  clearSqlAnalysis()
}

const handleBeforeClose = (done) => {
  try {
    safeResetOnClose()
  } catch (error) {
    console.error('关闭任务抽屉时发生异常，已强制关闭:', error)
  } finally {
    done()
  }
}

const handleClose = () => {
  try {
    safeResetOnClose()
  } catch (error) {
    console.error('点击取消时重置状态失败:', error)
  }
  visible.value = false
}

const handleDrawerClosed = () => {
  emit('close')
}

const checkTaskName = async (taskName) => {
  if (!taskName) {
    taskNameError.value = ''
    return
  }

  try {
    taskNameChecking.value = true
    const excludeId = isEdit.value ? form.task.id : null
    const exists = await taskApi.checkTaskName(taskName, excludeId)
    taskNameError.value = exists ? '任务名称已存在' : ''
  } catch (error) {
    console.error('检查任务名称失败:', error)
    taskNameError.value = '检查失败，请稍后重试'
  } finally {
    taskNameChecking.value = false
  }
}

const handleTaskNameInput = () => {
  taskNameError.value = ''
  if (isEdit.value && form.task.taskName === originalTaskName.value) {
    return
  }

  if (taskNameCheckTimer) clearTimeout(taskNameCheckTimer)
  taskNameCheckTimer = setTimeout(async () => {
    await checkTaskName(form.task.taskName)
  }, 500)
}

const handleTaskNameBlur = () => {
  if (taskNameCheckTimer) {
    clearTimeout(taskNameCheckTimer)
    taskNameCheckTimer = null
  }
  checkTaskName(form.task.taskName)
}

const promptWorkflowPublishAfterSave = async (workflowId, options = {}) => {
  if (!workflowId) {
    if (!shouldPromptUnboundWorkflowGuidance(workflowId, options)) return
    try {
      await ElMessageBox.confirm(
        '任务已创建，但尚未绑定工作流。如需进入 Dolphin 调度，请到数据开发 → 任务页面将任务加入工作流，发布后再上线。',
        '任务尚未进入工作流',
        {
          type: 'warning',
          confirmButtonText: '去任务',
          cancelButtonText: '稍后处理'
        }
      )
      if (!signal?.aborted) router.push({ path: '/tasks', query: { spaceId: space.id } })
    } catch (error) {
      // 用户选择稍后处理。
    }
    return
  }

  try {
    await ElMessageBox.confirm(
      '请跳转到工作流页面，将工作流发布到 Dolphin。',
      '工作流有变化',
      {
        type: 'warning',
        confirmButtonText: '去发布',
        cancelButtonText: '稍后处理'
      }
    )
    if (!signal?.aborted) router.push({ path: `/workflows/${workflowId}`, query: { spaceId: space.id, publishHint: '1' } })
  } catch (error) {
    // 用户选择稍后处理。
  }
}

const handleSave = async () => {
  if (!canEditForm.value || !formRef.value || drawerOpening.value || loading.value) return

  if (taskNameError.value) {
    notifyError('请解决任务名称重复问题')
    return
  }

  const openSeq = drawerOpenSeq
  loading.value = true
  try {
    await waitForSqlAnalyze(openSeq)
    if (openSeq !== drawerOpenSeq || !visible.value || signal?.aborted) return

    let syncConfigToSubmit = null
    if (isBatchSyncNode.value) {
      if (batchSyncEditorMode.value === 'code') {
        const parsed = parseBatchSyncDefinition(batchSyncCodeText.value)
        if (!parsed.ok) {
          batchSyncCodeError.value = parsed.error
          notifyError(`同步定义存在错误（第 ${parsed.error.line} 行第 ${parsed.error.col} 列）：${parsed.error.message}`)
          return
        }
        batchSyncCodeError.value = null
        applyBatchSyncFormState(toBatchSyncFormState(parsed.value))
        syncConfigToSubmit = parsed.value
      } else {
        syncConfigToSubmit = buildBatchSyncConfigFromForm(batchSync)
      }
    }

    try {
      await formRef.value.validate()
    } catch {
      return
    }

    if (isBatchSyncNode.value) {
      if (batchSyncEditorMode.value === 'form') {
        if (sourceMetaLoading.value || targetMetaLoading.value) {
          ElMessage.warning('表元数据正在加载中，请等待加载完成后再保存')
          return
        }
        if (sourceMetaError.value || targetMetaError.value) {
          notifyError(sourceMetaError.value || targetMetaError.value)
          return
        }
      }
      const sourceCluster = batchSyncDatasourceOptions.value.find(
        (item) => item.clusterName === syncConfigToSubmit?.source?.datasource
      )
      const targetCluster = batchSyncDatasourceOptions.value.find(
        (item) => item.clusterName === syncConfigToSubmit?.target?.datasource
      )
      const targetLoaded = batchSyncEditorMode.value === 'form' && isTargetMetaLoaded.value
      const validationError = validateBatchSyncConfigForSubmit(syncConfigToSubmit, {
        sourceType: sourceCluster?.sourceType || '',
        targetType: targetCluster?.sourceType || '',
        targetMetaLoaded: targetLoaded,
        targetTableModel: targetLoaded ? targetTableInfo.value?.tableModel : '',
        targetKeyColumns: targetLoaded ? targetTableInfo.value?.keyColumns : '',
        targetPartitionColumn: targetLoaded ? targetTableInfo.value?.partitionColumn : '',
        sourceIsSynced: batchSyncEditorMode.value === 'form' ? sourceTableInfo.value?.isSynced : undefined,
        targetIsSynced: batchSyncEditorMode.value === 'form' ? targetTableInfo.value?.isSynced : undefined
      })
      if (validationError) {
        notifyError(validationError)
        return
      }
    }

    const taskPayload = buildTaskPayload({
      ...form.task,
      syncConfig: isBatchSyncNode.value ? syncConfigToSubmit : null
    })
    const payload = isBatchSyncNode.value
      ? { task: taskPayload }
      : {
          task: taskPayload,
          inputTableIds: form.inputTableIds,
          outputTableIds: form.outputTableIds
        }

    let savedTask = null
    if (isEdit.value) {
      savedTask = await taskApi.update(form.task.id, payload)
    } else {
      savedTask = await taskApi.create(payload)
    }

    if (openSeq !== drawerOpenSeq || signal?.aborted) return
    savedTask?.warnings?.forEach((warning) => ElMessage.warning(warning))
    if (isBatchSyncNode.value && savedTask?.syncConfig) {
      form.task.syncConfig = savedTask.syncConfig
      applyBatchSyncFormState(toBatchSyncFormState(savedTask.syncConfig))
      batchSyncCodeText.value = formatBatchSyncYaml(savedTask.syncConfig)
      batchSyncCodeError.value = null
    }

    const workflowId = resolveTaskWorkflowId(savedTask, payload, form.task)
    const saveOptions = { fromRelatedTask: openedFromRelatedTask.value }
    ElMessage.success(buildTaskSaveSuccessMessage(isEdit.value, workflowId, saveOptions))

    visible.value = false
    emit('saved')
    emit('success')
    await promptWorkflowPublishAfterSave(workflowId, saveOptions)
  } catch (error) {
    console.error(error)
  } finally {
    if (openSeq === drawerOpenSeq) loading.value = false
  }
}

const resetForm = () => {
  form.task = createDefaultTaskModel()
  resetBatchSyncState()

  setTableSelections([], [])
  tableOptions.value = []
  taskNameError.value = ''
  originalTaskName.value = ''
  isWriteTask.value = false
  openedFromRelatedTask.value = false
  queryTarget.value = null
  cancelPendingAnalyze()
  clearSqlAnalysis()
}

const handleNodeTypeChange = async (newType) => {
  if (newType !== 'SQL') {
    form.task.spaceDatasourceId = null
    form.task.datasourceName = ''
    form.task.datasourceType = null
    clearSqlAnalysis()
  }
  if (newType === BATCH_SYNC_NODE_TYPE) {
    form.task.taskSql = ''
    batchSyncEditorMode.value = 'form'
    batchSyncCodeError.value = null
    batchSyncCodeText.value = formatBatchSyncYaml(buildBatchSyncConfigFromForm(batchSync))
    await fetchPortalDatasources()
  } else {
    form.task.syncConfig = null
    resetBatchSyncState()
    if (newType === 'SQL' && !datasourceOptions.value.length && !datasourceLoading.value) {
      await fetchDatasourceOptions()
    }
  }
  if (!['SQL', 'SHELL', 'PYTHON'].includes(newType)) {
    form.task.taskSql = ''
  }

  scheduleSqlAnalyze()
}

watch(
  [() => form.task.taskSql, () => form.task.dolphinNodeType],
  () => {
    if (!drawerOpening.value) scheduleSqlAnalyze()
  },
  { flush: 'sync' }
)

onBeforeUnmount(() => {
  drawerOpenSeq++
  datasourceSeq++
  portalDatasourceSeq++
  clearBatchSyncSide('source')
  clearBatchSyncSide('target')
  cancelPendingAnalyze()
  if (tableSearchTimer) clearTimeout(tableSearchTimer)
  if (taskNameCheckTimer) clearTimeout(taskNameCheckTimer)
})

defineExpose({
  open,
  batchSync,
  batchSyncCodeText
})
</script>

<style scoped>
.task-drawer-header {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
}
.query-target {
  display: flex;
  flex-direction: column;
  line-height: 20px;
}
.query-target-value {
  color: var(--el-text-color-primary);
}
.query-target-hint {
  width: 100%;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.sql-input :deep(.el-textarea__inner) {
  font-family: 'Menlo', 'Monaco', 'Courier New', monospace;
  font-size: 13px;
  line-height: 1.6;
  background-color: #fafafa;
  color: #333;
  padding: 12px;
}

.sql-input :deep(.el-textarea__inner):focus {
  background-color: #fff;
  border-color: #409eff;
}

.sql-workbench {
  width: 100%;
  height: 392px;
  display: flex;
  gap: 12px;
  align-items: stretch;
}

.sql-codemirror {
  flex: 1;
  min-width: 0;
  height: 100%;
  min-height: 0;
  border: 1px solid var(--el-border-color-light);
  border-radius: 6px;
  overflow: hidden;
  background: #fff;
}

.sql-analysis-panel {
  width: 332px;
  flex: 0 0 332px;
  border: 1px solid var(--el-border-color);
  border-radius: 8px;
  background: #fff;
  padding: 10px;
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
}

.sql-analysis-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.analysis-heading {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.sql-analysis-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
}

.sql-analysis-stats {
  margin-top: 8px;
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.sql-analysis-stats strong {
  color: var(--el-text-color-primary);
  font-weight: 600;
}

.analysis-alert {
  margin-top: 8px;
}

.analysis-error {
  margin-top: 8px;
  color: var(--el-color-danger);
  font-size: 12px;
}

.analysis-grid {
  margin-top: 10px;
  display: grid;
  gap: 10px;
  flex: 1;
  min-height: 0;
  max-height: 390px;
  overflow: auto;
  padding-right: 2px;
  scrollbar-width: thin;
  scrollbar-color: var(--el-scrollbar-bg-color, #a8abb2) transparent;
}

.analysis-grid::-webkit-scrollbar {
  width: 10px;
  height: 10px;
}

.analysis-grid::-webkit-scrollbar-track {
  background-color: transparent;
}

.analysis-grid::-webkit-scrollbar-thumb {
  background-color: var(--el-scrollbar-bg-color, #a8abb2);
  border-radius: 10px;
}

.analysis-grid::-webkit-scrollbar-thumb:hover {
  background-color: var(--el-scrollbar-hover-bg-color, #909399);
}

.analysis-grid::-webkit-scrollbar-corner {
  background-color: transparent;
}

.analysis-group {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  padding: 8px;
  background: #fff;
}

.analysis-group :deep(.el-empty) {
  padding: 6px 0;
}

.analysis-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  margin-bottom: 6px;
}

.analysis-item {
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  padding: 8px;
  margin-bottom: 6px;
  cursor: pointer;
  background: #fff;
  transition: border-color 0.16s ease;
}

.analysis-item:last-child {
  margin-bottom: 0;
}

.analysis-item:hover {
  border-color: var(--el-border-color);
}

.analysis-state {
  display: inline-block;
  font-size: 11px;
  color: var(--el-text-color-secondary);
  margin-bottom: 4px;
}

.analysis-raw {
  display: block;
  color: var(--el-text-color-primary);
  font-family: 'JetBrains Mono', 'Menlo', 'Monaco', 'Courier New', monospace;
  font-size: 12px;
  line-height: 1.45;
  word-break: break-all;
}

.analysis-target {
  display: block;
  margin-top: 4px;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.35;
  word-break: break-all;
}

@media (max-width: 1520px) {
  .sql-workbench {
    height: auto;
    flex-direction: column;
  }

  .sql-codemirror {
    height: 320px;
    min-height: 320px;
  }

  .sql-analysis-panel {
    width: 100%;
    flex: 1 1 auto;
    height: auto;
    min-height: 300px;
  }

  .analysis-grid {
    max-height: 320px;
  }
}

.error-text {
  width: 100%;
  color: #f56c6c;
  font-size: 12px;
  margin-top: 4px;
}

.hint-text {
  color: #909399;
  font-size: 12px;
  margin-top: 4px;
  line-height: 1.45;
}

.batch-sync-mode-bar {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.batch-sync-section-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--el-text-color-primary);
  margin: 18px 0 10px 24px;
  padding-bottom: 6px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.ds-option-meta {
  float: right;
  color: #8492a6;
  font-size: 12px;
  margin-left: 10px;
}

.batch-sync-inline-alert {
  margin-top: 8px;
}

.column-mapping-block {
  width: 100%;
}

.column-mapping-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.column-mapping-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.column-mapping-rows {
  margin-top: 8px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.column-mapping-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.mapping-arrow {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.batch-sync-settings-wrap {
  width: 100%;
  container-type: inline-size;
}

.batch-sync-settings-grid {
  width: 100%;
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 16px;
}

.batch-sync-setting-field {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

@container (max-width: 420px) {
  .batch-sync-settings-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}

.setting-label {
  color: var(--el-text-color-regular);
  font-size: 13px;
  white-space: nowrap;
}

.batch-sync-code-panel {
  width: 100%;
}

.batch-sync-code-editor {
  height: 360px;
}

.error-icon {
  color: #f56c6c;
}

.success-icon {
  color: #67c23a;
}

.is-loading {
  animation: rotating 2s linear infinite;
}

@keyframes rotating {
  0% { transform: rotate(0deg); }
  100% { transform: rotate(360deg); }
}
</style>
