import { describe, it, expect } from 'vitest'
import {
  getWorkflowStatusType,
  getWorkflowStatusText,
  getOperationText,
  getPublishRecordStatusType,
  getPublishRecordStatusText,
  formatDateTime,
  formatLog,
  hasUnpublishedWorkflowDraft,
} from '../workflowDisplay'

describe('workflow status/text mappers', () => {
  it('map known keys and fall back gracefully', () => {
    expect(getWorkflowStatusType('online')).toBe('success')
    expect(getWorkflowStatusType('unknown')).toBe('info')
    expect(getWorkflowStatusText('draft')).toBe('草稿')
    expect(getWorkflowStatusText('weird')).toBe('weird')
    expect(getWorkflowStatusText(undefined)).toBe('-')

    expect(getOperationText('deploy')).toBe('部署')

    expect(getPublishRecordStatusType('success')).toBe('success')
    expect(getPublishRecordStatusType('failed')).toBe('danger')
    expect(getPublishRecordStatusType('unknown')).toBe('info')
    expect(getPublishRecordStatusText('pending')).toBe('进行中')
    expect(getPublishRecordStatusText('unknown')).toBe('unknown')
    expect(getPublishRecordStatusText(undefined)).toBe('-')
  })
})

describe('formatDateTime', () => {
  it('formats a timestamp, dash for empty', () => {
    expect(formatDateTime('2026-06-18T07:30:00')).toBe('2026-06-18 07:30:00')
    expect(formatDateTime(null)).toBe('-')
    expect(formatDateTime('')).toBe('-')
  })
})

describe('formatLog', () => {
  it('flattens a JSON object, passes through plain text, dash for empty', () => {
    expect(formatLog('')).toBe('-')
    expect(formatLog('{"a":1,"b":2}')).toBe('a: 1, b: 2')
    expect(formatLog('plain message')).toBe('plain message')
    expect(formatLog('{bad json')).toBe('{bad json')
  })
})

describe('hasUnpublishedWorkflowDraft', () => {
  it('returns true only when currentVersionId differs from lastPublishedVersionId', () => {
    expect(hasUnpublishedWorkflowDraft({ currentVersionId: 12, lastPublishedVersionId: 10 })).toBe(true)
    expect(hasUnpublishedWorkflowDraft({ currentVersionId: 10, lastPublishedVersionId: 10 })).toBe(false)
    expect(hasUnpublishedWorkflowDraft({ currentVersionId: 10, lastPublishedVersionId: null })).toBe(false)
    expect(hasUnpublishedWorkflowDraft({ currentVersionId: null, lastPublishedVersionId: 10 })).toBe(false)
    expect(hasUnpublishedWorkflowDraft(null)).toBe(false)
  })
})
