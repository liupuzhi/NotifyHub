import type { ChannelType } from './types'

const MOBILE_REGEX = /^1[3-9]\d{9}$/
const EMAIL_REGEX = /^[\w.+-]+@[\w-]+(\.[\w-]+)+$/
const PLACEHOLDER_REGEX = /\$\{([^{}]*)\}/g

export function isValidReceiver(channelType: ChannelType, receiver: string): boolean {
  const trimmed = receiver.trim()
  if (channelType === 'EMAIL') {
    return EMAIL_REGEX.test(trimmed)
  }
  return MOBILE_REGEX.test(trimmed)
}

export function maskReceiver(receiver: string | null | undefined): string {
  if (!receiver) return '—'
  const trimmed = receiver.trim()
  if (MOBILE_REGEX.test(trimmed)) {
    return `${trimmed.slice(0, 3)}****${trimmed.slice(-4)}`
  }
  const atIndex = trimmed.indexOf('@')
  if (atIndex > 0) {
    const local = trimmed.slice(0, atIndex)
    const domain = trimmed.slice(atIndex)
    const prefix = local.slice(0, Math.min(2, local.length))
    return `${prefix}***${domain}`
  }
  if (trimmed.length <= 4) return '****'
  return `${trimmed.slice(0, 2)}****${trimmed.slice(-2)}`
}

export function extractPlaceholders(content: string): string[] {
  if (!content) return []
  const seen = new Set<string>()
  const result: string[] = []
  const regex = new RegExp(PLACEHOLDER_REGEX.source, 'g')
  let match: RegExpExecArray | null
  while ((match = regex.exec(content)) !== null) {
    const key = match[1]?.trim()
    if (key && !seen.has(key)) {
      seen.add(key)
      result.push(key)
    }
  }
  return result
}

export function renderTemplatePreview(content: string, params: Record<string, string>): string {
  if (!content) return ''
  return content.replace(PLACEHOLDER_REGEX, (full, rawKey: string) => {
    const key = rawKey.trim()
    if (!key) return full
    const value = params[key]
    return value !== undefined && value !== '' ? value : full
  })
}

export function estimateSmsSegments(content: string): number {
  if (!content) return 0
  if (content.length <= 70) return 1
  return Math.ceil(content.length / 67)
}

export function maxSmsCharsForSegments(maxSegments: number): number {
  return maxSegments <= 1 ? 70 : maxSegments * 67
}

export function formatDateTime(value: string | null | undefined): string {
  if (!value) return '—'
  const normalized = value.replace('T', ' ')
  return normalized.length > 19 ? normalized.slice(0, 19) : normalized
}

export function formatTimeOnly(value: string | Date | null | undefined): string {
  if (!value) return '—'
  if (value instanceof Date) {
    const pad = (n: number) => String(n).padStart(2, '0')
    return `${pad(value.getHours())}:${pad(value.getMinutes())}:${pad(value.getSeconds())}`
  }
  const normalized = value.replace('T', ' ')
  return normalized.length >= 19 ? normalized.slice(11, 19) : normalized
}

export function formatNumber(n: number | null | undefined): string {
  if (n === null || n === undefined || Number.isNaN(n)) return '0'
  return n.toLocaleString('en-US')
}

export function formatCompactNumber(n: number): string {
  if (n >= 10000) return `${(n / 1000).toFixed(1)}k`
  return n.toLocaleString('en-US')
}

export function generateBizId(prefix = 'PLAY'): string {
  const rand = Math.random().toString(16).slice(2, 10)
  return `${prefix}_${Date.now().toString(36).toUpperCase()}_${rand.toUpperCase()}`
}

export function buildSampleCsv(placeholders: string[]): string {
  const headers = ['receiver', ...placeholders]
  const sampleValues = (idx: number) =>
    placeholders.map((key) => {
      const lower = key.toLowerCase()
      if (lower.includes('code') || lower.includes('otp')) return String(100000 + idx * 12345).slice(0, 6)
      if (lower.includes('name') || lower.includes('user')) return `测试用户${idx}`
      if (lower.includes('url') || lower.includes('link')) return `https://example.com/p/${idx}`
      return `${key}_${idx}`
    })

  const rows = [
    headers.join(','),
    ['13800138001', ...sampleValues(1)].join(','),
    ['13800138002', ...sampleValues(2)].join(','),
    ['13800138003', ...sampleValues(3)].join(','),
  ]
  return rows.join('\n') + '\n'
}

export interface CsvPreviewRow {
  lineNo: number
  raw: string
  receiver: string | null
  params: Record<string, string>
  valid: boolean
  reason?: string
}

export interface CsvPreviewResult {
  mode: 'HEADER' | 'KEY_VALUE' | 'EMPTY'
  headers: string[]
  rows: CsvPreviewRow[]
  truncatedBytes: boolean
}

/**
 * 轻量本地前 10KB 预检（兼容 BatchLineParser 的带表头 CSV 与无表头 key=value 双模式），
 * 100MB 大文件仅切前 10KB，避免浏览器 OOM。
 */
export async function previewBatchFile(
  file: File,
  requiredPlaceholders: string[]
): Promise<CsvPreviewResult> {
  const MAX_BYTES = 10 * 1024
  const slice = file.slice(0, MAX_BYTES)
  const text = await slice.text()
  const truncatedBytes = file.size > MAX_BYTES

  const lines = text
    .replace(/^\uFEFF/, '')
    .split(/\r?\n/)
    .map((l) => l.trim())
    .filter((l) => l.length > 0 && !l.startsWith('#'))

  if (lines.length === 0) {
    return { mode: 'EMPTY', headers: [], rows: [], truncatedBytes }
  }

  const firstTokens = lines[0].split(',').map((t) => t.trim())
  const isHeaderMode = firstTokens[0].toLowerCase() === 'receiver'
  const headers = isHeaderMode ? firstTokens : ['receiver', ...requiredPlaceholders]
  const dataLines = isHeaderMode ? lines.slice(1, 11) : lines.slice(0, 10)

  const rows: CsvPreviewRow[] = dataLines.map((raw, idx) => {
    const lineNo = isHeaderMode ? idx + 2 : idx + 1
    const parts = raw.split(',').map((p) => p.trim())
    const receiver = parts[0] || ''
    const params: Record<string, string> = {}

    if (isHeaderMode) {
      for (let i = 1; i < headers.length; i++) {
        if (parts[i] !== undefined && parts[i] !== '') {
          params[headers[i]] = parts[i]
        }
      }
    } else {
      for (let i = 1; i < parts.length; i++) {
        const eqIdx = parts[i].indexOf('=')
        if (eqIdx > 0) {
          params[parts[i].slice(0, eqIdx).trim()] = parts[i].slice(eqIdx + 1).trim()
        }
      }
    }

    if (!isValidReceiver('SMS', receiver)) {
      return { lineNo, raw, receiver, params, valid: false, reason: '手机号格式不合法' }
    }
    const missing = requiredPlaceholders.filter((k) => !params[k])
    if (missing.length > 0) {
      return {
        lineNo,
        raw,
        receiver,
        params,
        valid: false,
        reason: `缺失占位符: ${missing.join(', ')}`,
      }
    }
    return { lineNo, raw, receiver, params, valid: true }
  })

  return {
    mode: isHeaderMode ? 'HEADER' : 'KEY_VALUE',
    headers,
    rows,
    truncatedBytes,
  }
}
