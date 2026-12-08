import { reactive } from 'vue'

// Value viewer state per result set, keyed by query tab + result index.
// The viewer is closed until a cell is opened or the toolbar toggle is used.
const CLOSED = Object.freeze({ open: false, rowIndex: 0, columnKey: '', mode: 'cell' })

export function useValueViewer() {
  const states = reactive({})

  const keyOf = (tabId, resultIndex) => `${tabId}::${resultIndex}`

  const getViewer = (tabId, resultIndex) => states[keyOf(tabId, resultIndex)] || CLOSED

  const updateViewer = (tabId, resultIndex, patch) => {
    const key = keyOf(tabId, resultIndex)
    states[key] = { ...(states[key] || CLOSED), ...patch }
  }

  // Payload shape shared by the grid's cell-dblclick and task 3's open-viewer:
  // { rowIndex, columnKey, mode? }.
  const openViewer = (tabId, resultIndex, payload = {}) => {
    const patch = { open: true }
    if (Number.isInteger(payload.rowIndex)) patch.rowIndex = payload.rowIndex
    if (payload.columnKey != null) patch.columnKey = String(payload.columnKey)
    if (payload.mode === 'cell' || payload.mode === 'row') patch.mode = payload.mode
    else if (payload.columnKey != null) patch.mode = 'cell'
    updateViewer(tabId, resultIndex, patch)
  }

  // Selection follow: only moves an already open viewer, never opens it.
  const followSelection = (tabId, resultIndex, payload = {}) => {
    if (!getViewer(tabId, resultIndex).open) return
    const patch = {}
    if (Number.isInteger(payload.rowIndex)) patch.rowIndex = payload.rowIndex
    if (payload.columnKey != null) patch.columnKey = String(payload.columnKey)
    updateViewer(tabId, resultIndex, patch)
  }

  const closeViewer = (tabId, resultIndex) => updateViewer(tabId, resultIndex, { open: false })

  const toggleViewer = (tabId, resultIndex) => {
    if (getViewer(tabId, resultIndex).open) closeViewer(tabId, resultIndex)
    else openViewer(tabId, resultIndex)
  }

  return { getViewer, updateViewer, openViewer, followSelection, closeViewer, toggleViewer }
}
