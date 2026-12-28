import './pc.css'
import { useCallback, useEffect, useState } from 'react'
import { ApiError, apiFetch } from './api'
import { formatBytes, formatNumber, formatPercent, formatTime, formatUptime } from './dashboard'
import type { PcContainer, PcOverview, PcService } from './pc'
import type { ActionResult, Confirmation, ServerCatalog } from './server'
import {
  ConfirmDialog,
  DangerZone,
  EmptyState,
  ErrorState,
  LoadingState,
  QuietStatus,
  SectionHero,
} from './ui'
import { Gauge, MetricCell } from './ServerPage'
import type { GaugeTone } from './ServerPage'

const PC_LEDE =
  'Данные Conky PC Widget по SSH: метрики тестового ПК, Docker-контейнеры, стенды, службы и питание ПК.'

function errorMessage(err: unknown, fallback: string): string {
  if (err instanceof ApiError || err instanceof Error) {
    return err.message || fallback
  }
  return fallback
}

function metricTone(value: number | null, warn: number, error: number): GaugeTone {
  if (value === null) {
    return 'off'
  }
  if (value >= error) {
    return 'error'
  }
  if (value >= warn) {
    return 'warn'
  }
  return 'ok'
}

function statusWord(tone: GaugeTone): string {
  switch (tone) {
    case 'ok':
      return 'Норма'
    case 'warn':
      return 'Внимание'
    case 'error':
      return 'Ошибка'
    default:
      return 'Нет данных'
  }
}

function formatCelsius(value: number | null): string {
  return value === null ? '—' : `${value.toFixed(0)} °C`
}

function splitBytes(bytes: number): { value: string; unit: string } {
  if (bytes >= 1024 ** 3) {
    return {
      value: new Intl.NumberFormat('ru-RU', { maximumFractionDigits: 1 }).format(bytes / 1024 ** 3),
      unit: 'ГиБ',
    }
  }
  if (bytes >= 1024 ** 2) {
    return {
      value: new Intl.NumberFormat('ru-RU', { maximumFractionDigits: 1 }).format(bytes / 1024 ** 2),
      unit: 'МиБ',
    }
  }
  return {
    value: new Intl.NumberFormat('ru-RU', { maximumFractionDigits: 1 }).format(bytes / 1024),
    unit: 'КиБ',
  }
}

function containerStatus(container: PcContainer): { tone: GaugeTone; label: string } {
  if (container.state !== 'running') {
    if (container.state === 'restarting') {
      return { tone: 'warn', label: 'Перезапускается' }
    }
    return { tone: 'off', label: 'Остановлен' }
  }
  if (container.health === 'unhealthy') {
    return { tone: 'error', label: 'Unhealthy' }
  }
  if (container.health === 'starting') {
    return { tone: 'warn', label: 'Проверка' }
  }
  if (container.health === 'healthy') {
    return { tone: 'ok', label: 'Запущен · healthy' }
  }
  return { tone: 'ok', label: 'Запущен' }
}

function serviceBadge(service: PcService): { tone: GaugeTone; label: string } {
  if (service.active) {
    return { tone: 'ok', label: 'Активна' }
  }
  if (service.state === 'activating' || service.state === 'reloading') {
    return { tone: 'warn', label: 'Запускается' }
  }
  if (service.state === 'failed') {
    return { tone: 'error', label: 'Ошибка' }
  }
  if (service.state === 'deactivating') {
    return { tone: 'warn', label: 'Останавливается' }
  }
  return { tone: 'off', label: 'Остановлена' }
}

function PcGauges({ data }: { data: PcOverview }) {
  const metrics = data.metrics
  const host = data.host
  if (!metrics || !host) {
    return null
  }
  const memory = metrics.memory
  const disk = metrics.disk
  const swap = metrics.swap
  const network = metrics.network
  const cpuTemp = metrics.temperatures.cpu.celsius
  const gpuTemp = metrics.temperatures.gpu.celsius
  const diskTemp = metrics.temperatures.disk.celsius

  const cpuTone = metricTone(metrics.cpu_percent, 80, 95)
  const gpuTone = metricTone(metrics.gpu_busy_percent, 80, 95)
  const memoryTone = metricTone(memory?.percent ?? null, 80, 90)
  const diskTone = metricTone(disk?.percent ?? null, 80, 90)
  const tempTone = metricTone(cpuTemp, 70, 85)

  const memoryUsed = memory ? splitBytes(memory.used_bytes) : null
  const memoryTotal = memory ? splitBytes(memory.total_bytes) : null
  const diskUsed = disk ? splitBytes(disk.used_bytes) : null
  const diskTotal = disk ? splitBytes(disk.total_bytes) : null

  const vramCaption =
    metrics.gpu_vram_used_bytes !== null && metrics.gpu_vram_total_bytes !== null
      ? `${formatBytes(metrics.gpu_vram_used_bytes)} из ${formatBytes(metrics.gpu_vram_total_bytes)}`
      : 'VRAM недоступна'

  const load = host.load_average
    ? host.load_average.map((item) => item.toFixed(2)).join(' / ')
    : '—'
  const netLabel = network.interface
    ? network.wifi_ssid
      ? `Wi-Fi ${network.wifi_ssid}${network.wifi_signal_percent !== null ? ` · ${network.wifi_signal_percent}%` : ''}`
      : `сеть ${network.interface}`
    : 'сеть недоступна'

  return (
    <section className="panel metrics-panel" aria-labelledby="pc-gauges-title">
      <div className="panel__head">
        <h2 className="panel__title" id="pc-gauges-title">
          Приборы
        </h2>
        <span className="panel__meta">
          {host.os} · ядро {host.kernel} · снимок {formatTime(data.generated_at)} UTC+7
        </span>
      </div>
      <div className="gauges">
        <Gauge
          title="CPU"
          value={metrics.cpu_percent === null ? '—' : formatNumber(metrics.cpu_percent, 0)}
          unit="% загрузки"
          caption={`${host.cores ?? '—'} ядер · ${metrics.cpu_freq_ghz === null ? 'частота —' : `${metrics.cpu_freq_ghz.toFixed(2)} GHz`}`}
          percent={metrics.cpu_percent}
          tone={cpuTone}
          ariaLabel={
            metrics.cpu_percent === null
              ? 'Загрузка CPU: нет данных'
              : `Загрузка CPU: ${statusWord(cpuTone)}, ${formatNumber(metrics.cpu_percent, 1)}%; ${host.cores ?? '—'} ядер`
          }
        />
        <Gauge
          title="GPU"
          value={metrics.gpu_busy_percent === null ? '—' : formatNumber(metrics.gpu_busy_percent, 0)}
          unit="% загрузки"
          caption={`GPU ${formatCelsius(gpuTemp)} · VRAM ${vramCaption}`}
          percent={metrics.gpu_busy_percent}
          tone={gpuTone}
          ariaLabel={
            metrics.gpu_busy_percent === null
              ? 'Загрузка GPU: нет данных'
              : `Загрузка GPU: ${statusWord(gpuTone)}, ${formatNumber(metrics.gpu_busy_percent, 1)}%; VRAM ${vramCaption}`
          }
        />
        <Gauge
          title="Память"
          value={memoryUsed?.value ?? '—'}
          unit={
            memoryUsed && memoryTotal
              ? `${memoryUsed.unit} из ${memoryTotal.value} ${memoryTotal.unit}`
              : 'нет данных'
          }
          caption={
            memory
              ? `свободно ${formatBytes(Math.max(0, memory.total_bytes - memory.used_bytes))} · подкачка ${
                  swap ? `${formatBytes(swap.used_bytes)} из ${formatBytes(swap.total_bytes)}` : '—'
                }`
              : 'Метрика памяти недоступна'
          }
          percent={memory?.percent ?? null}
          tone={memoryTone}
          ariaLabel={
            memory
              ? `Память: ${statusWord(memoryTone)}, занято ${formatBytes(memory.used_bytes)} из ${formatBytes(memory.total_bytes)}, ${formatPercent(memory.percent)}`
              : 'Память: нет данных'
          }
        />
        <Gauge
          title="Диск"
          value={diskUsed?.value ?? '—'}
          unit={
            diskUsed && diskTotal
              ? `${diskUsed.unit} из ${diskTotal.value} ${diskTotal.unit}`
              : 'нет данных'
          }
          caption={
            disk
              ? `свободно ${formatBytes(disk.free_bytes)} · занято ${formatPercent(disk.percent)}`
              : 'Метрика диска недоступна'
          }
          percent={disk?.percent ?? null}
          tone={diskTone}
          ariaLabel={
            disk
              ? `Диск ${disk.mount}: ${statusWord(diskTone)}, занято ${formatBytes(disk.used_bytes)} из ${formatBytes(disk.total_bytes)}, ${formatPercent(disk.percent)}`
              : 'Диск: нет данных'
          }
        />
        <Gauge
          title="Температура CPU"
          value={cpuTemp === null ? '—' : formatNumber(cpuTemp, 0)}
          unit="°C · шкала 0–100"
          caption={`GPU ${formatCelsius(gpuTemp)} · диск ${formatCelsius(diskTemp)}`}
          percent={cpuTemp}
          tone={tempTone}
          ariaLabel={
            cpuTemp === null
              ? 'Температура CPU: нет данных'
              : `Температура CPU: ${statusWord(tempTone)}, ${formatNumber(cpuTemp, 1)} °C; GPU ${formatCelsius(gpuTemp)}, диск ${formatCelsius(diskTemp)}`
          }
        />
      </div>
      <div className="metric-strip" aria-label="Текущие показатели ПК">
        <MetricCell value={load} label="нагрузка за 1, 5 и 15 мин" />
        <MetricCell value={formatUptime(host.uptime_seconds)} label="uptime ПК" />
        <MetricCell
          value={metrics.cpu_freq_ghz === null ? '—' : `${metrics.cpu_freq_ghz.toFixed(2)} GHz`}
          label="частота CPU"
        />
        <MetricCell
          value={
            network.rx_kib_per_s === null
              ? '—'
              : `↓ ${formatNumber(network.rx_kib_per_s)} · ↑ ${formatNumber(network.tx_kib_per_s)} KiB/s`
          }
          label={`${netLabel}${network.address ? ` · ${network.address}` : ''}`}
        />
        <MetricCell
          value={
            metrics.gpu_vram_used_bytes === null
              ? '—'
              : `${formatBytes(metrics.gpu_vram_used_bytes)}${
                  metrics.gpu_vram_total_bytes === null
                    ? ''
                    : ` из ${formatBytes(metrics.gpu_vram_total_bytes)}`
                }`
          }
          label="VRAM видеокарты"
        />
        <MetricCell
          value={swap ? `${formatBytes(swap.used_bytes)} из ${formatBytes(swap.total_bytes)}` : '—'}
          label="подкачка"
        />
      </div>
      {metrics.errors.length > 0 && (
        <p className="tile-error" role="alert">
          Нет части метрик: {metrics.errors.join('; ')}
        </p>
      )}
    </section>
  )
}

export function PcPage() {
  const [data, setData] = useState<PcOverview | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [catalog, setCatalog] = useState<ServerCatalog | null>(null)
  const [dialog, setDialog] = useState<{
    action: string
    label: string
    description: string
  } | null>(null)
  const [pending, setPending] = useState<Confirmation | null>(null)
  const [busy, setBusy] = useState(false)
  const [actionError, setActionError] = useState('')
  const [actionResult, setActionResult] = useState<{ ok: boolean; message: string } | null>(null)

  const load = useCallback(async (fresh: boolean) => {
    setLoading(true)
    try {
      const next = await apiFetch<PcOverview>(`/api/v1/pc/overview${fresh ? '?fresh=1' : ''}`)
      if (next.error) {
        setData(null)
        setError(next.error)
      } else {
        setData(next)
        setError('')
      }
    } catch (err) {
      setError(errorMessage(err, 'Не удалось загрузить данные ПК'))
    } finally {
      setLoading(false)
    }
  }, [])

  const loadCatalog = useCallback(async () => {
    try {
      setCatalog(await apiFetch<ServerCatalog>('/api/v1/server/actions'))
    } catch {
      setCatalog(null)
    }
  }, [])

  useEffect(() => {
    // Первичная загрузка снимка ПК при открытии вкладки и автообновление раз в 15 с.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void load(false)
    void loadCatalog()
    const timer = window.setInterval(() => {
      void load(false)
    }, 15000)
    return () => window.clearInterval(timer)
  }, [load, loadCatalog])

  function openAction(action: string, label: string, description: string) {
    setActionError('')
    setActionResult(null)
    setDialog({ action, label, description })
  }

  async function requestConfirmation() {
    if (!dialog) {
      return
    }
    setBusy(true)
    setActionError('')
    setActionResult(null)
    try {
      const data = await apiFetch<Confirmation>('/api/v1/server/actions/request', {
        method: 'POST',
        body: JSON.stringify({ action: dialog.action }),
      })
      setPending(data)
      setDialog(null)
    } catch (err) {
      setActionError(errorMessage(err, 'Не удалось запросить подтверждение'))
      setDialog(null)
    } finally {
      setBusy(false)
    }
  }

  async function confirmAction(word: string) {
    if (!pending) {
      return
    }
    setBusy(true)
    setActionError('')
    try {
      const body: { confirmation_id: string; word?: string } = {
        confirmation_id: pending.confirmation_id,
      }
      if (pending.requires_word) {
        body.word = word
      }
      const result = await apiFetch<ActionResult>('/api/v1/server/actions/confirm', {
        method: 'POST',
        body: JSON.stringify(body),
      })
      setActionResult({ ok: result.status === 'ok', message: result.message })
      setPending(null)
      if (result.status === 'ok') {
        window.setTimeout(() => {
          void load(true)
        }, 5000)
      }
    } catch (err) {
      setActionError(errorMessage(err, 'Не удалось выполнить действие'))
      setPending(null)
    } finally {
      setBusy(false)
    }
  }

  const pcReboot = catalog?.pc?.reboot
  const pcShutdown = catalog?.pc?.shutdown
  const pendingWord = pending
    ? pcReboot?.action === pending.action
      ? pcReboot.word
      : pcShutdown?.action === pending.action
        ? pcShutdown.word
        : ''
    : ''

  const services = data?.services?.items ?? []
  const activeServices = services.filter((item) => item.active).length
  const totalServices = services.length
  const docker = data?.docker
  const containers = docker?.containers ?? []
  const summary = docker?.summary
  const stands = data?.stands ?? []
  const host = data?.host

  return (
    <div className="server-page">
      <SectionHero
        title={host ? `ПК ${host.hostname}` : 'ПК'}
        lede={PC_LEDE}
        meta={
          host
            ? `${host.os} · ядро ${host.kernel} · uptime ${formatUptime(host.uptime_seconds)}`
            : 'ssh pc · Conky PC Widget'
        }
        metric={
          totalServices > 0
            ? {
                value: (
                  <>
                    {activeServices}
                    <small>/{totalServices}</small>
                  </>
                ),
                label: 'служб активно',
                ariaLabel: `${activeServices} из ${totalServices} служб ПК активны`,
              }
            : undefined
        }
        actions={
          <button
            type="button"
            className="btn btn--primary"
            onClick={() => void load(true)}
            disabled={loading}
          >
            {loading ? 'Обновляем…' : 'Обновить'}
          </button>
        }
      />

      {error && (
        <p className="banner banner--error" role="alert">
          <span className="banner__text">{error}</span>
        </p>
      )}
      {actionError && (
        <p className="banner banner--error" role="alert">
          <span className="banner__text">{actionError}</span>
        </p>
      )}
      {actionResult && (
        <p
          className={actionResult.ok ? 'banner banner--ok' : 'banner banner--error'}
          role="status"
        >
          <span className="banner__text">{actionResult.message}</span>
        </p>
      )}

      {loading && !data ? (
        <section className="panel">
          <LoadingState label="Загрузка данных ПК…" />
        </section>
      ) : !data ? (
        <section className="panel">
          <ErrorState
            title="ПК недоступен"
            text={error || 'Снимок ПК ещё не получен.'}
            actionLabel="Повторить"
            onAction={() => void load(true)}
            busy={loading}
          />
        </section>
      ) : (
        <>
          <PcGauges data={data} />

          <div className="grid-2">
            <section className="panel" aria-labelledby="pc-stand-title">
              <div className="panel__head">
                <h2 className="panel__title" id="pc-stand-title">
                  Стенды
                </h2>
                <span className="panel__meta">compose-проекты stand-*</span>
              </div>
              {stands.length === 0 ? (
                <EmptyState title="Стендов нет" text="Запущенных compose-проектов stand-* на ПК нет." />
              ) : (
                <ul className="data-list">
                  {stands.map((stand) => (
                    <li className="data-row" key={stand.project}>
                      <span className="data-row__main">
                        <span className="svc-name">{stand.name}</span>
                        <span className="badge badge--off">{stand.project}</span>
                        <span className="svc-desc">{stand.containers.join(', ')}</span>
                      </span>
                      <span className="data-row__end">
                        {stand.port ? `127.0.0.1:${stand.port}` : 'порт не опубликован'} ·{' '}
                        {stand.running}/{stand.total}
                      </span>
                    </li>
                  ))}
                </ul>
              )}
            </section>

            <section className="panel" aria-labelledby="pc-services-title">
              <div className="panel__head">
                <h2 className="panel__title" id="pc-services-title">
                  Службы
                </h2>
                <span className="panel__meta">systemd · только чтение</span>
              </div>
              {data.services?.error && (
                <p className="tile-error" role="alert">
                  {data.services.error}
                </p>
              )}
              {services.length === 0 ? (
                <p className="muted">Службы недоступны.</p>
              ) : (
                <ul className="svc-list">
                  {services.map((service) => {
                    const badge = serviceBadge(service)
                    return (
                      <li className="svc-row" key={service.key}>
                        <span className="svc-row__id">
                          <span>
                            <span className="svc-name">{service.label}</span>
                            <span className="svc-desc">{service.detail}</span>
                          </span>
                        </span>
                        <span className="pc-service__status">
                          <QuietStatus tone={badge.tone}>{badge.label}</QuietStatus>
                        </span>
                      </li>
                    )
                  })}
                </ul>
              )}
            </section>
          </div>

          <section className="panel" aria-labelledby="pc-containers-title">
            <div className="panel__head">
              <h2 className="panel__title" id="pc-containers-title">
                Контейнеры
              </h2>
              <span className="panel__meta">
                {summary
                  ? `docker ps · ${summary.running} из ${summary.total} запущены · остановлено ${summary.stopped}`
                  : 'docker ps'}
              </span>
            </div>
            {docker?.error && (
              <p className="tile-error" role="alert">
                {docker.error}
              </p>
            )}
            {!docker?.error && containers.length === 0 ? (
              <EmptyState title="Контейнеров нет" text="Docker на ПК запущен, но контейнеров нет." />
            ) : !docker?.error ? (
              <ul className="data-list">
                {containers.map((container) => {
                  const status = containerStatus(container)
                  return (
                    <li className="data-row pc-container" key={container.name}>
                      <span className="data-row__main">
                        <span className="svc-name">{container.name}</span>
                        {container.project && (
                          <span className="badge badge--off">{container.project}</span>
                        )}
                        <span className="svc-desc">{container.image}</span>
                      </span>
                      <span className="pc-container__end">
                        <span className="docker-row__ports" title={container.ports || undefined}>
                          {container.ports || 'порты не опубликованы'}
                        </span>
                        <QuietStatus tone={status.tone}>{status.label}</QuietStatus>
                      </span>
                    </li>
                  )
                })}
              </ul>
            ) : null}
            <p className="field__hint">
              Данные ПК собираются по SSH теми же источниками, что и Conky PC Widget; действия с
              контейнерами и службами ПК из панели недоступны.
            </p>
          </section>

          {(pcReboot || pcShutdown) && (
            <DangerZone title="Питание ПК" hint="перезагрузка · выключение · ввод слова">
              <p className="muted small">
                Команды выполняются на ПК по SSH через {pcReboot?.delay_seconds ?? 2} с после
                подтверждения, требуют ввода слова и записываются в журнал действий. После
                выключения ПК вернётся в работу только при физическом включении.
              </p>
              <div className="cluster">
                {pcReboot && (
                  <button
                    type="button"
                    className="btn"
                    disabled={busy}
                    onClick={() =>
                      openAction(
                        pcReboot.action,
                        'Перезагрузить ПК?',
                        `Перезагрузить ПК через ${pcReboot.delay_seconds ?? 2} с после подтверждения? Потребуется ввести слово «${pcReboot.word}».`,
                      )
                    }
                  >
                    {pcReboot.label}
                  </button>
                )}
                {pcShutdown && (
                  <button
                    type="button"
                    className="btn btn--danger"
                    disabled={busy}
                    onClick={() =>
                      openAction(
                        pcShutdown.action,
                        'Выключить ПК?',
                        `Выключить ПК через ${pcShutdown.delay_seconds ?? 2} с после подтверждения? Потребуется ввести слово «${pcShutdown.word}».`,
                      )
                    }
                  >
                    {pcShutdown.label}
                  </button>
                )}
              </div>
            </DangerZone>
          )}
        </>
      )}

      {dialog && (
        <ConfirmDialog
          title={dialog.label}
          text={dialog.description}
          className="dialog--compact"
          confirmLabel={busy ? 'Запрос…' : 'Продолжить'}
          busy={busy}
          onCancel={() => setDialog(null)}
          onConfirm={() => {
            void requestConfirmation()
          }}
        />
      )}

      {pending && (
        <ConfirmDialog
          title={`Подтверждение: ${pending.label}`}
          text={`Одноразовое подтверждение действует до ${formatTime(pending.expires_at)}`}
          className="dialog--compact"
          context={<span>Действие входит в белый список и записывается в журнал.</span>}
          confirmLabel={busy ? 'Выполняем…' : 'Подтвердить'}
          danger={pending.action === pcShutdown?.action}
          requireWord={pending.requires_word ? pendingWord : undefined}
          busy={busy}
          onCancel={() => setPending(null)}
          onConfirm={(word) => {
            void confirmAction(word)
          }}
        />
      )}
    </div>
  )
}
