import { useCallback, useEffect, useId, useMemo, useRef, useState } from 'react'
import type { PointerEvent as ReactPointerEvent } from 'react'
import { ApiError } from './api'
import { formatTime } from './dashboard'
import {
  FLOWER_TOOLS,
  fetchProject,
  formatClock,
  formatCount,
  formatDuration,
  outcomeInfo,
  pad2,
  plural,
  roleTitle,
} from './project'
import type { ProjectResponse, ProjectRun, ProjectStep } from './project'
import { ErrorState, LoadingState } from './ui'
import './project.css'

const FLOWER_LIMIT = 6
const POLL_INTERVAL_MS = 5000
const COLLAPSED_ROWS = 25
const TOOLTIP_GAP = 12
const TOOLTIP_MAX_WIDTH = 264
const PERIOD_OPTIONS = [
  { days: 1, label: 'Сутки' },
  { days: 7, label: '7 дней' },
  { days: 30, label: '30 дней' },
  { days: 0, label: 'Всё время' },
] as const

const KNOWN_TOOLS = new Set<string>(FLOWER_TOOLS)
const TOOL_LABELS: Record<string, string> = {
  shell: 'shell',
  read: 'read',
  edit: 'edit',
  write: 'write',
  grep: 'grep',
  skill: 'skill',
  other: 'прочие',
}

type StepGeometry = {
  index: number
  step: ProjectStep
  petalPath: string
  toolClass: string
  filament: { x1: number; y1: number; x2: number; y2: number; x: number; y: number } | null
  beads: Array<{ toolClass: string; x: number; y: number }>
  dot: { x: number; y: number } | null
}

type TipState = {
  runId: string
  stepIndex: number
  x: number
  y: number
  anchor: Element | null
  offsetX: number
  offsetY: number
}

function errorMessage(err: unknown, fallback: string): string {
  if (err instanceof Error && err.message) {
    return err.message
  }
  return fallback
}

function toolSlug(tool: string): string {
  return KNOWN_TOOLS.has(tool) ? tool : 'other'
}

function polar(angle: number, radius: number): { x: number; y: number } {
  return { x: Math.cos(angle) * radius, y: Math.sin(angle) * radius }
}

function round(value: number): number {
  return Math.round(value * 10) / 10
}

function petalPath(angle: number, r0: number, r1: number): string {
  const ca = Math.cos(angle)
  const sa = Math.sin(angle)
  const px = -sa
  const py = ca
  const bx = ca * r0
  const by = sa * r0
  const tx = ca * r1
  const ty = sa * r1
  const width = Math.max(4, r1 * 0.2)
  const middle = r0 + (r1 - r0) * 0.62
  const c1x = ca * middle + px * width * 1.25
  const c1y = sa * middle + py * width * 1.25
  const c2x = ca * middle - px * width * 1.25
  const c2y = sa * middle - py * width * 1.25
  return `M${round(bx)} ${round(by)} Q${round(c1x)} ${round(c1y)} ${round(tx)} ${round(ty)} Q${round(c2x)} ${round(c2y)} ${round(bx)} ${round(by)} Z`
}

// Общая шкала лепестков проекта: радиус растёт как корень из токенов шага.
function buildGeometry(steps: ProjectStep[], maxOut: number, maxThought: number): {
  geometry: StepGeometry[]
  radius: number
} {
  const count = steps.length
  const geometry: StepGeometry[] = []
  let maxExtent = 0
  const startAngle = -Math.PI / 2 - (Math.PI / Math.max(count, 1)) * 2
  for (let index = 0; index < count; index += 1) {
    const step = steps[index]
    const angle = startAngle + (2 * Math.PI * index) / Math.max(count, 1)
    const rLeaf = maxOut > 0 ? 38 + 116 * Math.sqrt(step.output_tokens / maxOut) : 38
    const rThought =
      maxThought > 0
        ? 38 + 116 * Math.sqrt((step.output_tokens + step.reasoning_tokens) / maxThought)
        : 38
    const firstTool = step.tools[0]
    const toolClass = `t-${firstTool ? toolSlug(firstTool) : 'other'}`
    let extent = rLeaf
    let filament: StepGeometry['filament'] = null
    if (step.reasoning_tokens > 0 && rThought > rLeaf + 3) {
      const from = polar(angle, rLeaf)
      const to = polar(angle, rThought)
      filament = {
        x1: round(from.x),
        y1: round(from.y),
        x2: round(to.x),
        y2: round(to.y),
        x: round(to.x),
        y: round(to.y),
      }
      extent = Math.max(extent, rThought)
    }
    const beads: StepGeometry['beads'] = []
    let dot: StepGeometry['dot'] = null
    if (step.tools.length > 0) {
      step.tools.forEach((tool, beadIndex) => {
        const bead = polar(angle, rLeaf + 6 + beadIndex * 4.8)
        beads.push({
          toolClass: `b-${toolSlug(tool)}`,
          x: round(bead.x),
          y: round(bead.y),
        })
        extent = Math.max(extent, rLeaf + 6 + beadIndex * 4.8 + 2.2)
      })
    } else {
      const position = polar(angle, rLeaf + 3)
      dot = { x: round(position.x), y: round(position.y) }
      extent = Math.max(extent, rLeaf + 6)
    }
    maxExtent = Math.max(maxExtent, extent)
    geometry.push({
      index,
      step,
      petalPath: petalPath(angle, 38, rLeaf),
      toolClass,
      filament,
      beads,
      dot,
    })
  }
  return { geometry, radius: Math.max(maxExtent + 14, 60) }
}

function BloomSvg({
  run,
  maxOut,
  maxThought,
  onTip,
  onTipEnd,
}: {
  run: ProjectRun
  maxOut: number
  maxThought: number
  onTip: (runId: string, stepIndex: number, anchor: Element, x: number, y: number) => void
  onTipEnd: (runId: string, stepIndex: number) => void
}) {
  const { geometry, radius } = useMemo(
    () => buildGeometry(run.steps, maxOut, maxThought),
    [run.steps, maxOut, maxThought],
  )
  const viewHalf = Math.ceil(radius + 10)
  const ring = radius
  const ticks = useMemo(() => {
    const items: Array<{ x1: number; y1: number; x2: number; y2: number }> = []
    for (let angle = 0; angle < 360; angle += 30) {
      const rad = (angle * Math.PI) / 180
      const inner = radius - (angle % 90 === 0 ? 8 : 4)
      const outer = radius + 4
      const from = polar(rad, inner)
      const to = polar(rad, outer)
      items.push({
        x1: round(from.x),
        y1: round(from.y),
        x2: round(to.x),
        y2: round(to.y),
      })
    }
    return items
  }, [radius])
  const outcome = outcomeInfo(run.outcome, run.active)
  const aria =
    `Запуск ${run.issue}, роль ${run.role}, ` +
    `${plural(run.steps_total, 'шаг', 'шага', 'шагов')} модели, ` +
    `${plural(run.tools_total, 'вызов', 'вызова', 'вызовов')} инструментов, ` +
    `${formatCount(run.output_tokens)} токенов ответа и ${formatCount(run.reasoning_tokens)} размышлений, ` +
    `исход ${outcome.text}`

  return (
    <svg
      className="bloom-svg"
      viewBox={`${-viewHalf} ${-viewHalf} ${viewHalf * 2} ${viewHalf * 2}`}
      role="img"
      aria-label={aria}
    >
      <title>{`${run.issue}, ${run.role}: цветок запуска`}</title>
      <circle className="ring" r={round(ring)} />
      {ticks.map((tick, index) => (
        <line key={index} className="tick" x1={tick.x1} y1={tick.y1} x2={tick.x2} y2={tick.y2} />
      ))}
      {geometry.map((item) => (
        <g
          key={item.index}
          className="bloom-step"
          aria-describedby="project-tooltip"
          aria-label={`Шаг ${item.index + 1} из ${run.steps_total}`}
          onPointerEnter={(event: ReactPointerEvent<SVGGElement>) =>
            onTip(run.log_name, item.index, event.currentTarget, event.clientX, event.clientY)
          }
          onPointerLeave={() => onTipEnd(run.log_name, item.index)}
        >
          <path className={`petal ${item.toolClass}`} d={item.petalPath} />
          {item.filament && (
            <>
              <line
                className="filament"
                x1={item.filament.x1}
                y1={item.filament.y1}
                x2={item.filament.x2}
                y2={item.filament.y2}
              />
              <circle className="filament-end" cx={item.filament.x} cy={item.filament.y} r="1.4" />
            </>
          )}
          {item.beads.map((bead, beadIndex) => (
            <circle
              key={beadIndex}
              className={`bead ${bead.toolClass}`}
              cx={bead.x}
              cy={bead.y}
              r="2.2"
            />
          ))}
          {item.dot && <circle className="step-dot" cx={item.dot.x} cy={item.dot.y} r="3.2" />}
        </g>
      ))}
      <circle className="hub" r="36" />
      <text className="id-text" x="0" y="6" textAnchor="middle">
        {run.issue}
      </text>
    </svg>
  )
}

function BloomCard({
  run,
  index,
  project,
  maxOut,
  maxThought,
  onOpen,
  onTip,
  onTipEnd,
}: {
  run: ProjectRun
  index: number
  project: string
  maxOut: number
  maxThought: number
  onOpen: (run: ProjectRun) => void
  onTip: (runId: string, stepIndex: number, anchor: Element, x: number, y: number) => void
  onTipEnd: (runId: string, stepIndex: number) => void
}) {
  const outcome = outcomeInfo(run.outcome, run.active)
  const hasSteps = run.steps.length > 0
  const duration = run.active
    ? `идёт${run.elapsed_ms !== null ? `, ${formatDuration(run.elapsed_ms)}` : ''}`
    : formatDuration(run.duration_ms)
  const meta = [
    run.agent ?? 'агент не указан',
    run.user ?? 'пользователь не указан',
    `старт ${formatClock(run.started_at)}`,
    duration,
  ].join(', ')
  const roleLabel = `${run.role}: ${roleTitle(run.role)}`
  const ariaLabel = !hasSteps
    ? run.active
      ? `Открыть запуск ${run.issue}, роль ${run.role}: шагов пока нет, запуск идёт`
      : `Открыть запуск ${run.issue}, роль ${run.role}: шагов в логе нет`
    : `Открыть запуск ${run.issue}, роль ${run.role}: ${plural(
        run.steps_total,
        'шаг',
        'шага',
        'шагов',
      )}, ${plural(run.tools_total, 'вызов', 'вызова', 'вызовов')}, исход ${outcome.text}`
  return (
    <figure className="bloom-card">
      <button
        type="button"
        className="bloom-open"
        onClick={() => onOpen(run)}
        aria-label={ariaLabel}
      >
        {!hasSteps ? (
          <>
            <span className="bloom-seed" role={run.active ? 'status' : undefined}>
              <span>
                {run.active ? (
                  <>
                    Семя: шаги
                    <br />
                    появятся по мере
                    <br />
                    событий {run.issue}
                  </>
                ) : (
                  <>
                    Шагов в логе нет:
                    <br />
                    запуск {run.issue}
                    <br />
                    без событий OpenCode
                  </>
                )}
              </span>
            </span>
            {run.active && (
              <span
                className="progress"
                role="progressbar"
                aria-label={`Запуск ${run.issue} выполняется`}
                aria-valuemin={0}
                aria-valuemax={100}
              >
                <span className="progress__bar" />
              </span>
            )}
          </>
        ) : (
          <BloomSvg
            run={run}
            maxOut={maxOut}
            maxThought={maxThought}
            onTip={onTip}
            onTipEnd={onTipEnd}
          />
        )}
      </button>
      <figcaption className="stack stack--tight bloom-caption">
        <span className="bloom-meta">
          {pad2(index)} / {run.issue} / {project}
        </span>
        <span className={outcome.failure ? 'bloom-role bloom-role--failure' : 'bloom-role'}>
          {roleLabel}
          {outcome.failure ? ` · ${run.outcome ?? 'failure'}` : ''}
        </span>
        {run.summary && <span className="bloom-sub">{run.summary}</span>}
        <span className="bloom-meta">{meta}</span>
        <span className="bloom-meta">
          {plural(run.steps_total, 'шаг', 'шага', 'шагов')},{' '}
          {plural(run.tools_total, 'вызов', 'вызова', 'вызовов')} инструментов,{' '}
          {formatCount(run.total_tokens)} токенов
        </span>
        <span className="bloom-meta">
          ответ {formatCount(run.output_tokens)}, размышления {formatCount(run.reasoning_tokens)}
          {run.truncated ? ` · показаны первые ${run.steps.length} шагов` : ''}
        </span>
        {run.active && (
          <span className="bloom-meta">
            <span className="badge badge--accent">идёт</span>
          </span>
        )}
      </figcaption>
    </figure>
  )
}

function ShowMore({
  remaining,
  onMore,
  focusId,
}: {
  remaining: number
  onMore: () => void
  focusId: string
}) {
  if (remaining <= 0) {
    return null
  }
  const willDisappear = remaining <= COLLAPSED_ROWS
  return (
    <div className="project-more">
      <button
        type="button"
        className="btn"
        onClick={() => {
          onMore()
          if (willDisappear) {
            window.requestAnimationFrame(() => {
              const target = document.getElementById(focusId)
              if (target instanceof HTMLElement) {
                target.focus()
              }
            })
          }
        }}
      >
        Показать ещё {Math.min(COLLAPSED_ROWS, remaining)} из {remaining}
      </button>
    </div>
  )
}

function RunDialog({
  run,
  project,
  onClose,
  onOpenLog,
  onOpenSession,
  onOpenIssue,
}: {
  run: ProjectRun
  project: string
  onClose: () => void
  onOpenLog: (logName: string) => void
  onOpenSession: (sessionId: string) => void
  onOpenIssue: (issue: string) => void
}) {
  const titleId = useId()
  const dialogRef = useRef<HTMLDivElement>(null)
  const closeRef = useRef<HTMLButtonElement>(null)
  const previousFocusRef = useRef<HTMLElement | null>(null)

  useEffect(() => {
    previousFocusRef.current =
      document.activeElement instanceof HTMLElement ? document.activeElement : null
    closeRef.current?.focus()
    return () => {
      const previous = previousFocusRef.current
      if (previous?.isConnected) {
        previous.focus()
      }
    }
  }, [])

  useEffect(() => {
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === 'Escape') {
        event.preventDefault()
        onClose()
        return
      }
      if (event.key !== 'Tab') {
        return
      }
      const dialog = dialogRef.current
      if (!dialog) {
        return
      }
      const focusable = Array.from(
        dialog.querySelectorAll<HTMLElement>(
          'button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), a[href], [tabindex]:not([tabindex="-1"])',
        ),
      )
      if (focusable.length === 0) {
        event.preventDefault()
        return
      }
      const first = focusable[0]
      const last = focusable[focusable.length - 1]
      const active = document.activeElement
      if (event.shiftKey) {
        if (active === first || !dialog.contains(active)) {
          event.preventDefault()
          last.focus()
        }
      } else if (active === last || !dialog.contains(active)) {
        event.preventDefault()
        first.focus()
      }
    }
    document.addEventListener('keydown', onKeyDown)
    return () => document.removeEventListener('keydown', onKeyDown)
  }, [onClose])

  const outcome = outcomeInfo(run.outcome, run.active)

  return (
    <div
      className="overlay"
      role="presentation"
      onMouseDown={(event) => {
        if (event.target === event.currentTarget) {
          onClose()
        }
      }}
    >
      <div
        ref={dialogRef}
        className="dialog project-run-dialog"
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
      >
        <div className="between">
          <h2 className="dialog__title" id={titleId}>
            Запуск {run.issue} · {run.role}
          </h2>
          <button
            ref={closeRef}
            type="button"
            className="btn btn--ghost btn--icon"
            onClick={onClose}
            aria-label="Закрыть"
          >
            <svg
              width="16"
              height="16"
              viewBox="0 0 24 24"
              aria-hidden="true"
              fill="none"
              stroke="currentColor"
              strokeWidth="1.8"
            >
              <path d="M6 6l12 12M18 6L6 18" />
            </svg>
          </button>
        </div>
        <div className="project-run-body">
          {run.summary && <p className="dialog__text">{run.summary}</p>}
          <div className="dialog__context project-run-facts">
            <div>
              <span className="project-fact__label">Проект</span>
              <span>{project}</span>
            </div>
            <div>
              <span className="project-fact__label">Роль</span>
              <span>
                {run.role}: {roleTitle(run.role)}
              </span>
            </div>
            <div>
              <span className="project-fact__label">Агент</span>
              <span>{run.agent ?? '—'}</span>
            </div>
            <div>
              <span className="project-fact__label">Пользователь</span>
              <span>{run.user ?? '—'}</span>
            </div>
            <div>
              <span className="project-fact__label">Старт</span>
              <span>{formatClock(run.started_at)}</span>
            </div>
            <div>
              <span className="project-fact__label">Длительность</span>
              <span>
                {run.active
                  ? `идёт${run.elapsed_ms !== null ? `, ${formatDuration(run.elapsed_ms)}` : ''}`
                  : formatDuration(run.duration_ms)}
              </span>
            </div>
            <div>
              <span className="project-fact__label">Исход</span>
              <span className={`badge badge--${outcome.tone}`}>{outcome.text}</span>
            </div>
            <div>
              <span className="project-fact__label">Лог</span>
              <span className="mono">{run.log_name}</span>
            </div>
            <div>
              <span className="project-fact__label">Сессия OpenCode</span>
              <span className="mono">{run.session_id ?? 'не указана'}</span>
            </div>
            <div>
              <span className="project-fact__label">Шаги</span>
              <span>
                {run.steps_total}, вызовов инструментов {run.tools_total}
              </span>
            </div>
            <div>
              <span className="project-fact__label">Токены</span>
              <span>
                ответ {formatCount(run.output_tokens)}, размышления{' '}
                {formatCount(run.reasoning_tokens)}, всего {formatCount(run.total_tokens)}
              </span>
            </div>
          </div>
        </div>
        <div className="dialog__actions project-run-actions">
          <button
            type="button"
            className="btn btn--primary"
            onClick={() => onOpenLog(run.log_name)}
          >
            Открыть лог в Диспетчере
          </button>
          <button type="button" className="btn" onClick={() => onOpenIssue(run.issue)}>
            Открыть задачу {run.issue} в YouTrack
          </button>
          <button
            type="button"
            className="btn"
            onClick={() => {
              if (run.session_id) {
                onOpenSession(run.session_id)
              }
            }}
            disabled={!run.session_id}
            title={run.session_id ? undefined : 'В логе не найден идентификатор сессии'}
          >
            Открыть сессию в OpenCode
          </button>
        </div>
      </div>
    </div>
  )
}

export function ProjectPage({
  project,
  onBack,
  onOpenLog,
  onOpenSession,
  onOpenIssue,
  onUnauthorized,
}: {
  project: string
  onBack: () => void
  onOpenLog: (logName: string) => void
  onOpenSession: (sessionId: string) => void
  onOpenIssue: (issue: string) => void
  onUnauthorized: () => void
}) {
  const [days, setDays] = useState(1)
  const [data, setData] = useState<ProjectResponse | null>(null)
  const [loading, setLoading] = useState(true)
  const [refreshing, setRefreshing] = useState(false)
  const [error, setError] = useState('')
  const [selectedLog, setSelectedLog] = useState<string | null>(null)
  const [tip, setTip] = useState<TipState | null>(null)
  const [tableLimit, setTableLimit] = useState(COLLAPSED_ROWS)
  const [stepsLimit, setStepsLimit] = useState(COLLAPSED_ROWS)
  const [listLimit, setListLimit] = useState(COLLAPSED_ROWS)
  const [tipHeight, setTipHeight] = useState(0)
  const tipRef = useRef<HTMLDivElement | null>(null)
  const requestRef = useRef(0)
  const hasActiveRef = useRef(false)
  const tipVisible = tip !== null

  const load = useCallback(
    async (manual: boolean) => {
      const requestId = ++requestRef.current
      if (manual) {
        setRefreshing(true)
      }
      try {
        const result = await fetchProject(project, {
          days,
          limit: FLOWER_LIMIT,
          // Кэш обходим только по кнопке «Обновить» или пока идут запуски.
          fresh: manual || hasActiveRef.current,
        })
        if (requestId !== requestRef.current) {
          return
        }
        hasActiveRef.current = result.summary.active_runs > 0
        setData(result)
        setError('')
      } catch (err) {
        if (requestId !== requestRef.current) {
          return
        }
        if (err instanceof ApiError && err.status === 401) {
          onUnauthorized()
          return
        }
        setError(errorMessage(err, 'Не удалось загрузить запуски проекта'))
      } finally {
        if (requestId === requestRef.current) {
          setLoading(false)
          setRefreshing(false)
        }
      }
    },
    [project, days, onUnauthorized],
  )

  useEffect(() => {
    // Начальная загрузка периода; опрос ниже обновляет идущие запуски по событиям.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void load(false)
  }, [load])

  useEffect(() => {
    const timer = window.setInterval(() => {
      void load(false)
    }, POLL_INTERVAL_MS)
    return () => window.clearInterval(timer)
  }, [load])

  useEffect(() => {
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === 'Escape') {
        setSelectedLog(null)
        setTip(null)
      }
    }
    document.addEventListener('keydown', onKeyDown)
    return () => document.removeEventListener('keydown', onKeyDown)
  }, [])

  useEffect(() => {
    if (!tipVisible) {
      return
    }
    function reposition() {
      setTip((current) => {
        const anchor = current?.anchor
        if (!current || !anchor || !anchor.isConnected) {
          return current
        }
        const rect = anchor.getBoundingClientRect()
        return { ...current, x: rect.left + current.offsetX, y: rect.top + current.offsetY }
      })
    }
    window.addEventListener('scroll', reposition, true)
    window.addEventListener('resize', reposition)
    return () => {
      window.removeEventListener('scroll', reposition, true)
      window.removeEventListener('resize', reposition)
    }
  }, [tipVisible])

  useEffect(() => {
    const node = tipRef.current
    if (!node) {
      return
    }
    const observer = new ResizeObserver(() => {
      setTipHeight(node.offsetHeight)
    })
    observer.observe(node)
    return () => observer.disconnect()
  }, [tipVisible])

  function handlePeriodChange(value: number) {
    setDays(value)
    setData(null)
    setError('')
    setSelectedLog(null)
    setTip(null)
    setTableLimit(COLLAPSED_ROWS)
    setStepsLimit(COLLAPSED_ROWS)
    setListLimit(COLLAPSED_ROWS)
    setLoading(true)
  }

  function showTip(runId: string, stepIndex: number, anchor: Element, x: number, y: number) {
    const rect = anchor.getBoundingClientRect()
    setTip({
      runId,
      stepIndex,
      x,
      y,
      anchor,
      offsetX: x - rect.left,
      offsetY: y - rect.top,
    })
  }

  function hideTip(runId: string, stepIndex: number) {
    setTip((current) =>
      current && current.runId === runId && current.stepIndex === stepIndex ? null : current,
    )
  }

  const runs = useMemo(() => data?.runs ?? [], [data])
  const runByName = useMemo(() => new Map(runs.map((run) => [run.log_name, run])), [runs])
  useEffect(() => {
    if (!tip) {
      return
    }
    const target = runs.find((run) => run.log_name === tip.runId)
    if (!target || !target.steps[tip.stepIndex]) {
      // Очистка подсказки, если запуск исчез после опроса.
      // eslint-disable-next-line react-hooks/set-state-in-effect
      setTip(null)
    }
  }, [runs, tip])
  const flowerRuns = useMemo(() => runs.filter((run) => run.flower), [runs])
  const flowerIndex = useMemo(
    () => new Map(flowerRuns.map((run, index) => [run.log_name, index + 1])),
    [flowerRuns],
  )
  const maxOut = useMemo(
    () =>
      flowerRuns.reduce(
        (max, run) => run.steps.reduce((stepMax, step) => Math.max(stepMax, step.output_tokens), max),
        0,
      ),
    [flowerRuns],
  )
  const maxThought = useMemo(
    () =>
      flowerRuns.reduce(
        (max, run) =>
          run.steps.reduce(
            (stepMax, step) => Math.max(stepMax, step.output_tokens + step.reasoning_tokens),
            max,
          ),
        0,
      ),
    [flowerRuns],
  )

  const stepRows = useMemo(
    () =>
      flowerRuns.flatMap((run) =>
        run.steps.map((step, stepIndex) => ({ run, step, stepIndex })),
      ),
    [flowerRuns],
  )

  const selectedRun = selectedLog ? (runByName.get(selectedLog) ?? null) : null
  const tipRun = tip ? (runByName.get(tip.runId) ?? null) : null
  const tipStep = tip && tipRun ? (tipRun.steps[tip.stepIndex] ?? null) : null
  const canonical = data?.project ?? project
  const summary = data?.summary
  const periodLabel =
    PERIOD_OPTIONS.find((option) => option.days === days)?.label.toLowerCase() ?? `${days} дн.`
  const viewportWidth = typeof window === 'undefined' ? 1024 : window.innerWidth
  const viewportHeight = typeof window === 'undefined' ? 768 : window.innerHeight
  const tipBoxHeight = tipHeight || 140
  let tipLeft = TOOLTIP_GAP
  let tipTop = TOOLTIP_GAP
  if (tip) {
    tipLeft = Math.min(
      Math.max(TOOLTIP_GAP, tip.x + TOOLTIP_GAP),
      Math.max(TOOLTIP_GAP, viewportWidth - TOOLTIP_MAX_WIDTH - TOOLTIP_GAP),
    )
    const maxTop = Math.max(TOOLTIP_GAP, viewportHeight - tipBoxHeight - TOOLTIP_GAP)
    const above = tip.y - tipBoxHeight - TOOLTIP_GAP
    const below = tip.y + 16
    tipTop = Math.min(Math.max(TOOLTIP_GAP, above >= TOOLTIP_GAP ? above : below), maxTop)
  }

  return (
    <div className="project-page">
      <header className="page-head">
        <div className="page-head__text">
          <h1>Следы мышления</h1>
          <p className="page-lede">
            Проект {canonical} за период «{periodLabel}»
            {summary
              ? `: ${plural(summary.runs, 'запуск', 'запуска', 'запусков')}${
                  summary.active_runs > 0 ? `, ${summary.active_runs} идёт` : ''
                }, ${plural(summary.issues, 'задача', 'задачи', 'задач')}.`
              : '.'}{' '}
            Цветок собран из настоящих событий OpenCode: лепесток показывает шаг модели, длина
            означает токены ответа, нить означает размышления, бусины означают вызовы инструментов.
          </p>
        </div>
        {summary && (
          <div className="page-head__metric">
            <p
              className="head-metric"
              aria-label={`${plural(summary.steps, 'шаг', 'шага', 'шагов')} модели`}
            >
              {formatCount(summary.steps)}
            </p>
            <p className="head-metric__cap">
              шагов модели в {plural(summary.runs, 'запуске', 'запусках', 'запусках')}
            </p>
          </div>
        )}
      </header>

      {loading && !data ? (
        <section className="panel">
          <LoadingState label="Загрузка запусков проекта…" />
        </section>
      ) : error && !data ? (
        <section className="panel">
          <ErrorState
            title="Не удалось загрузить страницу проекта"
            text={error}
            actionLabel="Повторить"
            onAction={() => {
              setLoading(true)
              void load(false)
            }}
            busy={loading}
          />
        </section>
      ) : data ? (
        <>
          {error && (
            <p className="banner banner--error" role="alert">
              <span className="banner__text">{error}</span>
            </p>
          )}
          {data.error && data.runs.length > 0 && (
            <p className="banner banner--error" role="alert">
              <span className="banner__text">{data.error}</span>
            </p>
          )}
          {data.warnings.length > 0 && (
            <ul className="problem-list">
              {data.warnings.map((warning, index) => (
                <li key={index} className="problem problem-warning">
                  {warning}
                </li>
              ))}
            </ul>
          )}

          <div className="metric-strip" aria-label="Итоги проекта за период">
            <div className="metric-cell">
              <span className="metric-cell__value">{formatCount(summary?.runs ?? 0)}</span>
              <span className="metric-cell__label">
                запусков за период
                {summary && summary.active_runs > 0 ? `, ${summary.active_runs} идёт` : ''}
                {summary && summary.runs_all_time > summary.runs
                  ? ` · всего ${formatCount(summary.runs_all_time)}`
                  : ''}
              </span>
            </div>
            <div className="metric-cell">
              <span className="metric-cell__value">{formatCount(summary?.issues ?? 0)}</span>
              <span className="metric-cell__label">задач в ветвях</span>
            </div>
            <div className="metric-cell">
              <span className="metric-cell__value">{formatCount(summary?.steps ?? 0)}</span>
              <span className="metric-cell__label">шагов модели</span>
            </div>
            <div className="metric-cell">
              <span className="metric-cell__value">{formatCount(summary?.tools ?? 0)}</span>
              <span className="metric-cell__label">вызовов инструментов</span>
            </div>
            <div className="metric-cell">
              <span className="metric-cell__value">{formatCount(summary?.output_tokens ?? 0)}</span>
              <span className="metric-cell__label">токенов ответа</span>
            </div>
            <div className="metric-cell">
              <span className="metric-cell__value">
                {formatCount(summary?.reasoning_tokens ?? 0)}
              </span>
              <span className="metric-cell__label">токенов размышлений</span>
            </div>
          </div>

          <div className="project-toolbar">
            <label className="field project-period">
              <span className="field__label">Период</span>
              <select
                value={days}
                onChange={(event) => handlePeriodChange(Number(event.target.value))}
                aria-label="Период страницы проекта"
              >
                {PERIOD_OPTIONS.map((option) => (
                  <option key={option.days} value={option.days}>
                    {option.label}
                  </option>
                ))}
              </select>
            </label>
            <span className="muted small project-toolbar__note">
              Цветков на период: {FLOWER_LIMIT} (последние запуски), остальные — списком. Данные на{' '}
              {formatTime(data.generated_at)}.
            </span>
            <div className="button-row">
              <button type="button" className="btn" onClick={onBack}>
                К диспетчеру
              </button>
              <button
                type="button"
                className="btn"
                onClick={() => {
                  void load(true)
                }}
                disabled={refreshing}
              >
                {refreshing ? 'Обновляем…' : 'Обновить'}
              </button>
            </div>
          </div>

          {data.error && data.runs.length === 0 ? (
            <section className="panel">
              <ErrorState
                title="Не удалось загрузить запуски проекта"
                text={data.error}
                actionLabel="Повторить"
                onAction={() => {
                  void load(true)
                }}
                busy={refreshing}
              />
            </section>
          ) : data.runs.length === 0 ? (
            <section className="panel project-empty" aria-labelledby="project-empty-title">
              <div className="bloom-seed bloom-seed--empty" aria-hidden="true">
                <span className="bloom-seed__dot" />
              </div>
              <div className="stack stack--tight">
                <h2 id="project-empty-title">В проекте ещё нет запусков</h2>
                <p className="muted">
                  Когда диспетчер выполнит задачу проекта {canonical}, здесь появятся ветви задач и
                  цветки запусков из логов.
                </p>
              </div>
            </section>
          ) : (
            <>
              <p className="legend" aria-label="Легенда цветов инструментов">
                {[...FLOWER_TOOLS, 'other'].map((tool) => (
                  <span key={tool}>
                    <i className={`tool-${tool}`} aria-hidden="true" />
                    {TOOL_LABELS[tool] ?? tool}
                  </span>
                ))}
              </p>

              {data.branches.map((branch) => {
                const branchRuns = branch.runs
                  .map((name) => runByName.get(name))
                  .filter((run): run is ProjectRun => Boolean(run))
                const branchFlowers = branchRuns.filter((run) => run.flower)
                if (branchFlowers.length === 0) {
                  return null
                }
                const roles = Array.from(new Set(branchRuns.map((run) => run.role)))
                const activeRun = branchRuns.find((run) => run.active)
                const failures = branchRuns.filter(
                  (run) => outcomeInfo(run.outcome, false).failure,
                ).length
                const allOk =
                  branchRuns.length > 0 &&
                  branchRuns.every((run) => outcomeInfo(run.outcome, false).tone === 'ok')
                const stateText = activeRun
                  ? `идёт с ${formatClock(activeRun.started_at)}`
                  : failures > 0
                    ? `с ошибкой: ${failures}`
                    : allOk
                      ? 'все успешны'
                      : 'завершены'
                return (
                  <section
                    key={branch.issue}
                    className="panel project-branch"
                    aria-labelledby={`branch-${branch.issue}`}
                  >
                    <div className="section-head">
                      <h2 id={`branch-${branch.issue}`}>
                        Ветвь {branch.issue}
                        {branch.summary ? `: ${branch.summary}` : ''}
                      </h2>
                      <p>
                        {roles.join(' → ')};{' '}
                        {plural(branchRuns.length, 'запуск', 'запуска', 'запусков')}, {stateText}
                      </p>
                    </div>
                    <div className="bloom-grid">
                      {branchFlowers.map((run) => (
                        <BloomCard
                          key={run.log_name}
                          run={run}
                          index={flowerIndex.get(run.log_name) ?? 0}
                          project={canonical}
                          maxOut={maxOut}
                          maxThought={maxThought}
                          onOpen={(selected) => setSelectedLog(selected.log_name)}
                          onTip={showTip}
                          onTipEnd={hideTip}
                        />
                      ))}
                    </div>
                    <p className="field__hint">
                      Шкала общая для всех запусков проекта: радиус лепестка растёт как корень из
                      токенов ответа шага, длина нити определяется ответом и размышлениями.
                      Свечение и форма служат художественным приёмом, числа берутся только из
                      событий.
                    </p>
                  </section>
                )
              })}

              <section className="panel" aria-labelledby="project-table-title">
                <div className="panel__head">
                  <h2 className="panel__title" id="project-table-title" tabIndex={-1}>
                    Таблица запусков
                  </h2>
                  <span className="panel__meta">табличный дубль цветков по запускам</span>
                </div>
                <div className="table-wrap">
                  <table className="table table--stack">
                    <thead>
                      <tr>
                        <th>Задача</th>
                        <th>Роль</th>
                        <th>Агент</th>
                        <th>Время</th>
                        <th>Шагов</th>
                        <th>Вызовов</th>
                        <th>Ответ</th>
                        <th>Размышления</th>
                        <th>Исход</th>
                      </tr>
                    </thead>
                    <tbody>
                      {runs.slice(0, tableLimit).map((run) => {
                        const outcome = outcomeInfo(run.outcome, run.active)
                        return (
                          <tr key={run.log_name}>
                            <td data-label="Задача">
                              <strong>{run.issue}</strong>
                            </td>
                            <td data-label="Роль">{run.role}</td>
                            <td data-label="Агент">{run.agent ?? '—'}</td>
                            <td data-label="Время">
                              {run.active
                                ? `${formatClock(run.started_at)}, идёт`
                                : `${formatClock(run.started_at)}, ${formatClock(run.finished_at)}`}
                            </td>
                            <td data-label="Шагов" className="num">
                              {run.steps_total}
                            </td>
                            <td data-label="Вызовов" className="num">
                              {run.tools_total}
                            </td>
                            <td data-label="Ответ" className="num">
                              {formatCount(run.output_tokens)}
                            </td>
                            <td data-label="Размышления" className="num">
                              {formatCount(run.reasoning_tokens)}
                            </td>
                            <td data-label="Исход">
                              <span className={`badge badge--${outcome.tone}`}>{outcome.text}</span>
                            </td>
                          </tr>
                        )
                      })}
                    </tbody>
                  </table>
                </div>
                <ShowMore
                  remaining={runs.length - tableLimit}
                  onMore={() => setTableLimit((limit) => limit + COLLAPSED_ROWS)}
                  focusId="project-table-title"
                />
              </section>

              <section className="panel" aria-labelledby="project-steps-title">
                <div className="panel__head">
                  <h2 className="panel__title" id="project-steps-title" tabIndex={-1}>
                    Таблица шагов
                  </h2>
                  <span className="panel__meta">
                    шаги цветков для доступности: время, инструменты и токены
                  </span>
                </div>
                <div className="table-wrap">
                  <table className="table table--stack">
                    <thead>
                      <tr>
                        <th>Запуск</th>
                        <th>№ шага</th>
                        <th>Длительность</th>
                        <th>Инструменты</th>
                        <th>Вызовов</th>
                        <th>Ответ</th>
                        <th>Размышления</th>
                      </tr>
                    </thead>
                    <tbody>
                      {stepRows.slice(0, stepsLimit).map(({ run, step, stepIndex }) => {
                        const extraTools = step.tool_count - step.tools.length
                        const toolsText =
                          step.tool_count > 0
                            ? `${step.tools.join(', ') || 'прочее'}${extraTools > 0 ? ` (+${extraTools})` : ''}`
                            : 'без инструментов'
                        return (
                          <tr key={`${run.log_name}-${stepIndex}`}>
                            <td data-label="Запуск">
                              {run.issue} · {run.role}
                            </td>
                            <td data-label="№ шага" className="num">
                              {stepIndex + 1}
                            </td>
                            <td data-label="Длительность">{formatDuration(step.duration_ms)}</td>
                            <td data-label="Инструменты">{toolsText}</td>
                            <td data-label="Вызовов" className="num">
                              {step.tool_count}
                            </td>
                            <td data-label="Ответ" className="num">
                              {formatCount(step.output_tokens)}
                            </td>
                            <td data-label="Размышления" className="num">
                              {formatCount(step.reasoning_tokens)}
                            </td>
                          </tr>
                        )
                      })}
                      {stepRows.length === 0 && (
                        <tr>
                          <td colSpan={7} data-label="Шаги">
                            В цветках пока нет шагов модели.
                          </td>
                        </tr>
                      )}
                    </tbody>
                  </table>
                </div>
                <ShowMore
                  remaining={stepRows.length - stepsLimit}
                  onMore={() => setStepsLimit((limit) => limit + COLLAPSED_ROWS)}
                  focusId="project-steps-title"
                />
                {flowerRuns.some((run) => run.truncated) && (
                  <p className="field__hint">
                    У части запусков в таблице показаны первые{' '}
                    {flowerRuns.reduce(
                      (max, run) => (run.truncated ? Math.max(max, run.steps.length) : max),
                      0,
                    )}{' '}
                    шагов; полные итоги — в сводке и таблице запусков.
                  </p>
                )}
              </section>

              <section className="panel" aria-labelledby="project-list-title">
                <div className="panel__head">
                  <h2 className="panel__title" id="project-list-title" tabIndex={-1}>
                    Все запуски проекта списком
                  </h2>
                  <span className="panel__meta">
                    показываются {flowerRuns.length} цветков периода; остальные запуски остаются
                    списком
                  </span>
                </div>
                <ul className="data-list">
                  {runs.slice(0, listLimit).map((run) => {
                    const outcome = outcomeInfo(run.outcome, run.active)
                    return (
                      <li key={run.log_name} className="data-row project-run-row">
                        <button
                          type="button"
                          className="project-run-link"
                          onClick={() => setSelectedLog(run.log_name)}
                        >
                          <span className="data-row__main">
                            <span className="run-row__id">{run.issue}</span>
                            <span>{run.role}</span>
                            <span className="muted small">{run.agent ?? '—'}</span>
                            {run.active && <span className="badge badge--accent">идёт</span>}
                            {run.flower && <span className="badge badge--ok">цветок</span>}
                          </span>
                          <span className="data-row__end">
                            {run.active
                              ? `${formatClock(run.started_at)}, ${outcome.text}`
                              : `${formatClock(run.started_at)} … ${formatClock(run.finished_at)}, ${plural(
                                  run.steps_total,
                                  'шаг',
                                  'шага',
                                  'шагов',
                                )}`}
                          </span>
                        </button>
                      </li>
                    )
                  })}
                </ul>
                <ShowMore
                  remaining={runs.length - listLimit}
                  onMore={() => setListLimit((limit) => limit + COLLAPSED_ROWS)}
                  focusId="project-list-title"
                />
              </section>
            </>
          )}
        </>
      ) : null}

      {selectedRun && (
        <RunDialog
          run={selectedRun}
          project={canonical}
          onClose={() => setSelectedLog(null)}
          onOpenLog={onOpenLog}
          onOpenSession={onOpenSession}
          onOpenIssue={onOpenIssue}
        />
      )}

      {tip && tipRun && tipStep && (
        <div
          ref={tipRef}
          id="project-tooltip"
          className="project-tooltip"
          role="tooltip"
          style={{ left: tipLeft, top: tipTop }}
        >
          <strong>
            {tipRun.issue} · {tipRun.role} · шаг {tip.stepIndex + 1} из {tipRun.steps_total}
          </strong>
          <span>Время: {formatDuration(tipStep.duration_ms)}</span>
          <span>
            Инструмент:{' '}
            {tipStep.tool_count > 0
              ? `${tipStep.tools.join(', ') || 'прочее'}${
                  tipStep.tool_count > tipStep.tools.length
                    ? ` (+${tipStep.tool_count - tipStep.tools.length})`
                    : ''
                } · вызовов ${tipStep.tool_count}`
              : 'без инструментов'}
          </span>
          <span>
            Токены: ответ {formatCount(tipStep.output_tokens)}, размышления{' '}
            {formatCount(tipStep.reasoning_tokens)}
          </span>
        </div>
      )}
    </div>
  )
}
