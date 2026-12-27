import { Fragment } from 'react'
import type { ReactNode } from 'react'

const INLINE_RE = /(`[^`]+`|\*\*[^*]+\*\*|\[[^\]]+\]\([^)\s]+\))/g
const HEADING_RE = /^(#{1,6})\s+(.+)$/
const UL_RE = /^\s*[-*]\s+(.+)$/
const OL_RE = /^\s*\d+[.)]\s+(.+)$/

function renderInline(text: string, keyPrefix: string): ReactNode[] {
  const parts = text.split(INLINE_RE)
  return parts.filter((part) => part !== '').map((part, index) => {
    const key = `${keyPrefix}-${index}`
    if (part.startsWith('`') && part.endsWith('`') && part.length > 2) {
      return <code key={key}>{part.slice(1, -1)}</code>
    }
    if (part.startsWith('**') && part.endsWith('**') && part.length > 4) {
      return <strong key={key}>{part.slice(2, -2)}</strong>
    }
    const link = /^\[([^\]]+)\]\(([^)\s]+)\)$/.exec(part)
    if (link) {
      const [, label, href] = link
      if (/^https?:\/\//i.test(href)) {
        return (
          <a key={key} href={href} target="_blank" rel="noreferrer">
            {label}
          </a>
        )
      }
      return <Fragment key={key}>{label}</Fragment>
    }
    return <Fragment key={key}>{part}</Fragment>
  })
}

function startsBlock(line: string): boolean {
  return (
    line.trim() === '' ||
    /^```/.test(line) ||
    HEADING_RE.test(line) ||
    UL_RE.test(line) ||
    OL_RE.test(line) ||
    /^\s*>\s?/.test(line) ||
    /^\s*(---+|\*\*\*+)\s*$/.test(line)
  )
}

/**
 * Безопасный рендер Markdown без dangerouslySetInnerHTML: заголовки, списки, код, цитаты и ссылки.
 */
export function MarkdownView({ text, className }: { text: string; className?: string }) {
  const lines = text.replace(/\r\n/g, '\n').split('\n')
  const blocks: ReactNode[] = []
  let index = 0
  let blockKey = 0

  while (index < lines.length) {
    const line = lines[index]

    if (line.trim() === '') {
      index += 1
      continue
    }

    if (line.trimStart().startsWith('```')) {
      const code: string[] = []
      index += 1
      while (index < lines.length && !lines[index].trimStart().startsWith('```')) {
        code.push(lines[index])
        index += 1
      }
      if (index < lines.length) {
        index += 1
      }
      blocks.push(
        <pre key={`code-${blockKey++}`} className="ag-md__code">
          <code>{code.join('\n')}</code>
        </pre>,
      )
      continue
    }

    const heading = HEADING_RE.exec(line)
    if (heading) {
      const level = Math.min(heading[1].length + 2, 6)
      const Tag = `h${level}` as 'h3' | 'h4' | 'h5' | 'h6'
      blocks.push(
        <Tag key={`h-${blockKey++}`} className="ag-md__heading">
          {renderInline(heading[2], `h-${blockKey}`)}
        </Tag>,
      )
      index += 1
      continue
    }

    if (UL_RE.test(line)) {
      const items: string[] = []
      while (index < lines.length) {
        const match = UL_RE.exec(lines[index])
        if (!match) {
          break
        }
        items.push(match[1])
        index += 1
      }
      blocks.push(
        <ul key={`ul-${blockKey++}`} className="ag-md__list">
          {items.map((item, itemIndex) => (
            <li key={itemIndex}>{renderInline(item, `ul-${blockKey}-${itemIndex}`)}</li>
          ))}
        </ul>,
      )
      continue
    }

    if (OL_RE.test(line)) {
      const items: string[] = []
      while (index < lines.length) {
        const match = OL_RE.exec(lines[index])
        if (!match) {
          break
        }
        items.push(match[1])
        index += 1
      }
      blocks.push(
        <ol key={`ol-${blockKey++}`} className="ag-md__list">
          {items.map((item, itemIndex) => (
            <li key={itemIndex}>{renderInline(item, `ol-${blockKey}-${itemIndex}`)}</li>
          ))}
        </ol>,
      )
      continue
    }

    if (/^\s*>\s?/.test(line)) {
      const quote: string[] = []
      while (index < lines.length && /^\s*>\s?/.test(lines[index])) {
        quote.push(lines[index].replace(/^\s*>\s?/, ''))
        index += 1
      }
      blocks.push(
        <blockquote key={`quote-${blockKey++}`} className="ag-md__quote">
          {renderInline(quote.join(' '), `quote-${blockKey}`)}
        </blockquote>,
      )
      continue
    }

    if (/^\s*(---+|\*\*\*+)\s*$/.test(line)) {
      blocks.push(<hr key={`hr-${blockKey++}`} className="ag-md__hr" />)
      index += 1
      continue
    }

    const paragraph: string[] = [line.trim()]
    index += 1
    while (index < lines.length && !startsBlock(lines[index])) {
      paragraph.push(lines[index].trim())
      index += 1
    }
    blocks.push(
      <p key={`p-${blockKey++}`} className="ag-md__p">
        {renderInline(paragraph.join(' '), `p-${blockKey}`)}
      </p>,
    )
  }

  return <div className={className ? `ag-md ${className}` : 'ag-md'}>{blocks}</div>
}
