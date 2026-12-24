import { marked } from 'marked'
import DOMPurify from 'dompurify'

marked.setOptions({
  breaks: true,
  gfm: true,
})

export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) return '0 B'
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`
}

export function formatDateTime(iso: string | null | undefined): string {
  if (!iso) return '—'
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return iso
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}

export function formatShortTime(iso: string | null | undefined): string {
  if (!iso) return '—'
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return iso
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

export function formatDeptName(deptId: number | null | undefined): string {
  if (deptId == null) return '全局公开'
  if (deptId === 1) return '研发部'
  if (deptId === 2) return '产品部'
  return `部门 #${deptId}`
}

/**
 * 安全渲染普通 Markdown 原文（用于文档预览抽屉），经 DOMPurify 过滤防止 XSS。
 */
export function renderPlainMarkdown(markdown: string): string {
  if (!markdown) return ''
  const rawHtml = marked.parse(markdown, { async: false }) as string
  return DOMPurify.sanitize(rawHtml, {
    USE_PROFILES: { html: true },
  })
}

export function renderMarkdownWithCitations(markdown: string): string {
  if (!markdown) return ''
  const rawHtml = marked.parse(markdown, { async: false }) as string
  const sanitized = DOMPurify.sanitize(rawHtml, {
    USE_PROFILES: { html: true },
  })
  // Replace [1], [2] citation markers (outside HTML tags) with clickable inline citation chips
  return sanitized.replace(/(<[^>]+>)|\[(\d{1,2})\]/g, (_match, tag, num) => {
    if (tag) return tag
    return `<button type="button" class="citation-chip" data-citation-index="${num}" title="查看引用来源 [${num}]">${num}</button>`
  })
}
