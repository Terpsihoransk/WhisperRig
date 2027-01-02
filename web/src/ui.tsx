import { useEffect, useId, useRef, useState } from 'react'
import type { ReactNode } from 'react'
import { THEME_LABELS } from './theme'
import type { Theme } from './theme'

export type StatusTone = 'ok' | 'warn' | 'error' | 'off' | 'accent' | 'cyan'

export function ThemeToggle({
  theme,
  onChange,
}: {
  theme: Theme
  onChange: (theme: Theme) => void
}) {
  return (
    <label className="theme-picker" title="Тема оформления">
      <span className="visually-hidden">Тема оформления</span>
      <svg
        width="16"
        height="16"
        viewBox="0 0 24 24"
        aria-hidden="true"
        fill="none"
        stroke="currentColor"
        strokeWidth="1.8"
      >
        <circle cx="12" cy="12" r="4" />
        <path d="M12 2v2M12 20v2M4.9 4.9l1.4 1.4M17.7 17.7l1.4 1.4M2 12h2M20 12h2M4.9 19.1l1.4-1.4M17.7 6.3l1.4-1.4" />
      </svg>
      <select
        value={theme}
        onChange={(event) => onChange(event.target.value as Theme)}
        aria-label="Тема оформления"
      >
        {(Object.keys(THEME_LABELS) as Theme[]).map((value) => (
          <option key={value} value={value}>
            {THEME_LABELS[value]}
          </option>
        ))}
      </select>
    </label>
  )
}

export function LoadingState({ label }: { label: string }) {
  return (
    <div className="state state--start" role="status" aria-live="polite">
      <span className="skeleton skeleton--title" />
      <span className="skeleton skeleton--wide" />
      <span className="skeleton skeleton--line" />
      <span className="skeleton skeleton--wide" />
      <p className="field__hint">{label}</p>
    </div>
  )
}

export function EmptyState({ title, text }: { title: string; text?: string }) {
  return (
    <div className="state state--compact">
      <p className="state__title">{title}</p>
      {text && <p className="state__text">{text}</p>}
    </div>
  )
}

export function ErrorState({
  title,
  text,
  actionLabel,
  onAction,
  busy,
}: {
  title: string
  text: string
  actionLabel?: string
  onAction?: () => void
  busy?: boolean
}) {
  return (
    <div className="state state--compact" role="alert">
      <svg
        className="state__icon"
        width="40"
        height="40"
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        strokeWidth="1.6"
        aria-hidden="true"
      >
        <circle cx="12" cy="12" r="9" />
        <path d="M12 7v6M12 16.5v.5" />
      </svg>
      <p className="state__title">{title}</p>
      <p className="state__text">{text}</p>
      {actionLabel && onAction && (
        <div className="state__actions">
          <button type="button" className="btn btn--primary" onClick={onAction} disabled={busy}>
            {actionLabel}
          </button>
        </div>
      )}
    </div>
  )
}

export function OfflineBanner({ staleText }: { staleText?: string }) {
  return (
    <div className="banner banner--warn" role="status">
      <span className="badge badge--warn">Переподключение</span>
      <span className="banner__text">
        <strong>Связь прервана.</strong> Идёт переподключение к потоку обновлений.
        {staleText ? ` ${staleText}` : ''}
      </span>
    </div>
  )
}

export type ToastMessage = {
  id: number
  tone: 'ok' | 'error'
  text: string
}

export function Toast({ toast, onDismiss }: { toast: ToastMessage; onDismiss: () => void }) {
  return (
    <div
      className={toast.tone === 'error' ? 'toast toast--error shell-toast' : 'toast shell-toast'}
      role={toast.tone === 'error' ? 'alert' : 'status'}
    >
      <span className="banner__text">{toast.text}</span>
      <button
        type="button"
        className="btn btn--ghost btn--icon"
        onClick={onDismiss}
        aria-label="Закрыть уведомление"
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
  )
}

export function SectionHero({
  title,
  lede,
  fact,
  metric,
  meta,
  actions,
}: {
  title: string
  lede?: string
  fact?: ReactNode
  metric?: { value: ReactNode; label: string; ariaLabel?: string }
  meta?: ReactNode
  actions?: ReactNode
}) {
  return (
    <header className="section-hero">
      <div className="section-hero__text">
        <h1>{title}</h1>
        {lede && <p className="section-hero__lede">{lede}</p>}
        {fact && <div className="section-hero__fact">{fact}</div>}
        {meta && <p className="section-hero__meta">{meta}</p>}
      </div>
      {(metric || actions) && (
        <div className="section-hero__side">
          {metric && (
            <div className="section-hero__metric">
              <p className="head-metric" aria-label={metric.ariaLabel}>
                {metric.value}
              </p>
              <p className="head-metric__cap">{metric.label}</p>
            </div>
          )}
          {actions && <div className="section-hero__actions">{actions}</div>}
        </div>
      )}
    </header>
  )
}

export function QuietStatus({
  tone,
  children,
  className,
}: {
  tone: StatusTone
  children: ReactNode
  className?: string
}) {
  return (
    <span className={className ? `quiet-status quiet-status--${tone} ${className}` : `quiet-status quiet-status--${tone}`}>
      <span className="quiet-status__dot" aria-hidden="true" />
      <span className="quiet-status__label">{children}</span>
    </span>
  )
}

export function DangerZone({
  title = 'Опасные действия',
  hint,
  children,
}: {
  title?: string
  hint?: string
  children: ReactNode
}) {
  return (
    <details className="danger-zone">
      <summary className="danger-zone__summary">
        <span className="danger-zone__title">{title}</span>
        {hint && <span className="danger-zone__hint">{hint}</span>}
      </summary>
      <div className="danger-zone__body">{children}</div>
    </details>
  )
}

export type SelectOption = { value: string; label: string }

export function SelectField({
  label,
  value,
  options,
  onChange,
  id,
  disabled = false,
  className,
  ariaLabel,
}: {
  label?: string
  value: string
  options: SelectOption[]
  onChange: (value: string) => void
  id?: string
  disabled?: boolean
  className?: string
  ariaLabel?: string
}) {
  const autoId = useId()
  const selectId = id ?? autoId
  const selected = options.find((option) => option.value === value)
  return (
    <label className={className ? `field select-field ${className}` : 'field select-field'} htmlFor={selectId}>
      {label && <span className="field__label">{label}</span>}
      <select
        id={selectId}
        value={value}
        onChange={(event) => onChange(event.target.value)}
        disabled={disabled}
        aria-label={ariaLabel ?? (label ? undefined : 'Выбор')}
        title={selected?.label}
      >
        {options.map((option) => (
          <option key={option.value} value={option.value} title={option.label}>
            {option.label}
          </option>
        ))}
      </select>
    </label>
  )
}

export function Drawer({
  title,
  subtitle,
  onClose,
  children,
  className,
}: {
  title: string
  subtitle?: ReactNode
  onClose: () => void
  children: ReactNode
  className?: string
}) {
  const titleId = useId()
  const panelRef = useRef<HTMLDivElement>(null)
  const closeRef = useRef<HTMLButtonElement>(null)

  useEffect(() => {
    const previous = document.activeElement instanceof HTMLElement ? document.activeElement : null
    const previousOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    closeRef.current?.focus()
    return () => {
      document.body.style.overflow = previousOverflow
      if (previous?.isConnected) {
        previous.focus()
      }
    }
  }, [])

  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (document.querySelector('.overlay .dialog')) {
        return
      }
      if (event.key === 'Escape') {
        onClose()
        return
      }
      if (event.key !== 'Tab') {
        return
      }
      const panel = panelRef.current
      if (!panel) {
        return
      }
      const focusable = Array.from(
        panel.querySelectorAll<HTMLElement>(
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
        if (active === first || !panel.contains(active)) {
          event.preventDefault()
          last.focus()
        }
      } else if (active === last || !panel.contains(active)) {
        event.preventDefault()
        first.focus()
      }
    }
    document.addEventListener('keydown', onKeyDown)
    return () => document.removeEventListener('keydown', onKeyDown)
  }, [onClose])

  return (
    <div
      className="drawer-backdrop"
      role="presentation"
      onMouseDown={(event) => {
        if (event.target === event.currentTarget) {
          onClose()
        }
      }}
    >
      <aside
        ref={panelRef}
        className={className ? `drawer ${className}` : 'drawer'}
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
      >
        <header className="drawer__header">
          <div className="drawer__heading">
            <h2 className="drawer__title" id={titleId}>
              {title}
            </h2>
            {subtitle && <p className="drawer__subtitle">{subtitle}</p>}
          </div>
          <button
            ref={closeRef}
            type="button"
            className="btn btn--ghost"
            onClick={onClose}
            aria-label="Закрыть панель"
          >
            Закрыть
          </button>
        </header>
        <div className="drawer__body">{children}</div>
      </aside>
    </div>
  )
}

export function ConfirmDialog({
  title,
  text,
  context,
  confirmLabel,
  cancelLabel = 'Отмена',
  danger = false,
  requireWord,
  busy = false,
  className,
  onConfirm,
  onCancel,
}: {
  title: string
  text: string
  context?: ReactNode
  confirmLabel: string
  cancelLabel?: string
  danger?: boolean
  requireWord?: string
  busy?: boolean
  className?: string
  onConfirm: (word: string) => void
  onCancel: () => void
}) {
  const titleId = useId()
  const textId = useId()
  const dialogRef = useRef<HTMLDivElement>(null)
  const cancelRef = useRef<HTMLButtonElement>(null)
  const [word, setWord] = useState('')

  useEffect(() => {
    const previous = document.activeElement instanceof HTMLElement ? document.activeElement : null
    cancelRef.current?.focus()
    return () => {
      if (previous?.isConnected) {
        previous.focus()
      }
    }
  }, [])

  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape' && !busy) {
        onCancel()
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
  }, [busy, onCancel])

  const wordOk = !requireWord || word.trim().toLowerCase() === requireWord.toLowerCase()

  return (
    <div
      className="overlay"
      role="presentation"
      onMouseDown={(event) => {
        if (event.target === event.currentTarget && !busy) {
          onCancel()
        }
      }}
    >
      <div
        ref={dialogRef}
        className={className ? `dialog ${className}` : 'dialog'}
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={textId}
      >
        <h2 className="dialog__title" id={titleId}>
          {title}
        </h2>
        <p className="dialog__text" id={textId}>
          {text}
        </p>
        {context && <div className="dialog__context">{context}</div>}
        {requireWord && (
          <div className="dialog__context">
            <label className="field" htmlFor={`${titleId}-word`}>
              <span className="field__label">
                Введите слово «{requireWord}», чтобы подтвердить
              </span>
              <input
                id={`${titleId}-word`}
                type="text"
                value={word}
                onChange={(event) => setWord(event.target.value)}
                autoComplete="off"
                autoCapitalize="characters"
                disabled={busy}
              />
            </label>
          </div>
        )}
        <div className="dialog__actions">
          <button
            ref={cancelRef}
            type="button"
            className="btn"
            onClick={onCancel}
            disabled={busy}
          >
            {cancelLabel}
          </button>
          <button
            type="button"
            className={danger ? 'btn btn--danger' : 'btn btn--primary'}
            onClick={() => onConfirm(word)}
            disabled={busy || !wordOk}
          >
            {confirmLabel}
          </button>
        </div>
      </div>
    </div>
  )
}
