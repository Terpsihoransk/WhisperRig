export type VoicePhase = 'idle' | 'starting' | 'recording'

export type VoiceErrorSource = 'request' | 'recorder'

export type VoiceStartHandlers = {
  onPhaseChange: (phase: VoicePhase) => void
  onRecorded: (blob: Blob) => void
  onError: (error: unknown, source: VoiceErrorSource) => void
}

export type VoiceEnvironment = {
  /** Запрос доступа к микрофону (`navigator.mediaDevices.getUserMedia`). */
  requestStream: () => Promise<MediaStream>
  /** MediaRecorder под полученный поток. */
  createRecorder: (stream: MediaStream) => MediaRecorder
  /** Предел длины записи: дальше она останавливается сама. */
  maxSeconds: number
  /** Вызывается, если поток пришёл после отмены запроса и будет закрыт без записи. */
  onStreamDiscarded?: (stream: MediaStream) => void
  setTimer?: (handler: () => void, milliseconds: number) => number
  clearTimer?: (handle: number) => void
}

export type VoiceRecorder = {
  /** Начать запись. Пока висит запрос микрофона или идёт запись, вызов игнорируется. */
  start: (handlers: VoiceStartHandlers) => void
  /** Остановить запись: готовый фрагмент уйдёт в `onRecorded`. */
  stop: () => void
  /** Разрешить запись после появления экрана. */
  attach: () => void
  /** Уход с экрана: запись прекращается, микрофон освобождается, ответ на висящий запрос отбрасывается. */
  dispose: () => void
}

function stopTracks(stream: MediaStream | null): void {
  stream?.getTracks().forEach((track) => track.stop())
}

/**
 * Жизненный цикл записи с микрофона: поток, MediaRecorder и таймер автостопа.
 * Держит не больше одного запроса микрофона и записи за раз, а после `dispose`
 * не даёт начать запись и освобождает дорожки, даже если разрешение пришло позже.
 */
export function createVoiceRecorder(environment: VoiceEnvironment): VoiceRecorder {
  const schedule =
    environment.setTimer ??
    ((handler: () => void, milliseconds: number) => window.setTimeout(handler, milliseconds))
  const cancel = environment.clearTimer ?? ((handle: number) => window.clearTimeout(handle))

  let phase: VoicePhase = 'idle'
  let attached = false
  // Номер попытки: ответ getUserMedia с устаревшим номером отбрасывается.
  let attempt = 0
  let stream: MediaStream | null = null
  let recorder: MediaRecorder | null = null
  let chunks: Blob[] = []
  let timer: number | null = null
  let handlers: VoiceStartHandlers | null = null

  function setPhase(next: VoicePhase): void {
    phase = next
    handlers?.onPhaseChange(next)
  }

  function clearStopTimer(): void {
    if (timer !== null) {
      cancel(timer)
      timer = null
    }
  }

  function release(): void {
    clearStopTimer()
    const active = stream
    stream = null
    recorder = null
    stopTracks(active)
  }

  function detach(current: MediaRecorder): void {
    current.ondataavailable = null
    current.onstop = null
    current.onerror = null
  }

  function handleStop(current: MediaRecorder): void {
    if (recorder !== current) {
      return
    }
    const recorded = new Blob(chunks, { type: current.mimeType || 'audio/webm' })
    chunks = []
    release()
    setPhase('idle')
    handlers?.onRecorded(recorded)
  }

  async function openMicrophone(pending: number): Promise<void> {
    let opened: MediaStream
    try {
      opened = await environment.requestStream()
    } catch (error) {
      if (pending !== attempt) {
        return
      }
      setPhase('idle')
      handlers?.onError(error, 'request')
      return
    }
    if (pending !== attempt) {
      // Экран уже покинули или запись отменили: поток сразу освобождаем, запись не начинаем.
      stopTracks(opened)
      environment.onStreamDiscarded?.(opened)
      return
    }
    let current: MediaRecorder | null = null
    try {
      const created = environment.createRecorder(opened)
      current = created
      stream = opened
      recorder = created
      chunks = []
      created.ondataavailable = (event) => {
        if (event.data.size > 0) {
          chunks.push(event.data)
        }
      }
      created.onerror = (event) => {
        detach(created)
        chunks = []
        release()
        setPhase('idle')
        handlers?.onError(event, 'recorder')
      }
      created.onstop = () => handleStop(created)
      created.start()
    } catch (error) {
      if (current) {
        detach(current)
      }
      chunks = []
      release()
      stopTracks(opened)
      setPhase('idle')
      handlers?.onError(error, 'recorder')
      return
    }
    setPhase('recording')
    timer = schedule(() => stop(), environment.maxSeconds * 1000)
  }

  function start(next: VoiceStartHandlers): void {
    if (!attached || phase !== 'idle') {
      return
    }
    handlers = next
    attempt += 1
    setPhase('starting')
    void openMicrophone(attempt)
  }

  function stop(): void {
    clearStopTimer()
    const current = recorder
    if (current && current.state !== 'inactive') {
      current.stop()
      return
    }
    attempt += 1
    release()
    setPhase('idle')
  }

  function attach(): void {
    attached = true
  }

  function dispose(): void {
    attached = false
    attempt += 1
    const current = recorder
    if (current) {
      // Обработчики отцепляем: запись, начатую до ухода со страницы, уже не отправляем.
      detach(current)
      if (current.state !== 'inactive') {
        current.stop()
      }
    }
    handlers = null
    release()
    phase = 'idle'
  }

  return { start, stop, attach, dispose }
}
