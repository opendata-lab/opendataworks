import { ElMessageBox } from 'element-plus'
import { tableApi } from '@/api/table'
import { getActiveSpaceId } from '@/utils/spaceScope'
import { notifyError } from '@/utils/errorNotification'

export async function restoreTable(row, clusterId) {
  const spaceId = getActiveSpaceId()
  try {
    await tableApi.restore(row.id, clusterId)
    return row.originTableName || row.tableName.replace(/_deprecated_\d{14}$/, '')
  } catch (error) {
    if (error.response?.data?.code !== 409) {
      notifyError(error)
      return
    }
  }
  if (getActiveSpaceId() !== spaceId) return
  const answer = await ElMessageBox.prompt('原表名已被占用，请输入新表名', '恢复表', {
    inputValidator: value => /^[\p{L}\p{N}_]{1,100}$/u.test(value?.trim() || '') ||
      '新表名只能包含字母、数字或下划线，长度为 1–100'
  }).catch(() => null)
  if (!answer || getActiveSpaceId() !== spaceId) return
  const name = answer.value.trim()
  try {
    await tableApi.restore(row.id, clusterId, name)
    return name
  } catch (error) {
    notifyError(error)
  }
}
