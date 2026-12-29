import test from 'node:test'
import assert from 'node:assert/strict'
import { createVoiceRecorder } from '../src/voiceRecording.ts'

function makeStream() {
  const tracks = [
    {
      readyState: 'live',
      stop() {
        this.readyState = 'ended'
      },
    },
  ]
  return { tracks, getTracks: () => tracks }
}

function makeRecorder(stream) {
  const recorder = {
    stream,
    state: 'inactive',
    mimeType: 'audio/webm;codecs=opus',
    ondataavailable: null,
    onerror: null,
    onstop: null,
    startCalls: 0,
    stopCalls: 0,
    start() {
      recorder.startCalls += 1
      recorder.state = 'recording'
    },
    stop() {
      recorder.stopCalls += 1
      recorder.state = 'inactive'
      // Браузер зовёт onstop асинхронно — контроллер не должен зависеть от этого.
      recorder.onstop?.()
    },
  }
  return recorder
}

function deferred() {
  let resolve
  let reject
  const promise = new Promise((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

function makeTimers() {
  const scheduled = new Map()
  let nextId = 1
  return {
    scheduled,
    setTimer(handler, milliseconds) {
      const id = nextId
      nextId += 1
      scheduled.set(id, { handler, milliseconds })
      return id
    },
    clearTimer(id) {
      scheduled.delete(id)
    },
    fire(id) {
      const entry = scheduled.get(id)
      scheduled.delete(id)
      entry.handler()
    },
  }
}

function makeRecordErrorEvent() {
  return new Error('recorder failed')
}

function flush() {
  return new Promise((resolve) => setImmediate(resolve))
}

function setup(overrides = {}) {
  const state = {
    requests: [],
    streams: [],
    recorders: [],
    phases: [],
    recorded: [],
    errors: [],
    timers: makeTimers(),
  }
  const voice = createVoiceRecorder({
    requestStream: () => {
      const request = deferred()
      state.requests.push(request)
      return request.promise
    },
    createRecorder:
      overrides.createRecorder ??
      ((stream) => {
        const recorder = makeRecorder(stream)
        state.recorders.push(recorder)
        return recorder
      }),
    maxSeconds: 15,
    setTimer: state.timers.setTimer,
    clearTimer: state.timers.clearTimer,
  })
  voice.attach()
  return {
    voice,
    state,
    start() {
      voice.start({
        onPhaseChange: (phase) => state.phases.push(phase),
        onRecorded: (blob) => state.recorded.push(blob),
        onError: (error, source) => state.errors.push({ error, source }),
      })
    },
    /** Отдаёт поток микрофона и дожидается обработки ответа getUserMedia. */
    async grant(index = 0) {
      const stream = makeStream()
      state.streams.push(stream)
      state.requests[index].resolve(stream)
      await flush()
      return stream
    },
  }
}

function liveStates(stream) {
  return stream.tracks.map((track) => track.readyState)
}

test('двойной запуск во время запроса микрофона создаёт один поток и одну запись', async () => {
  const h = setup()
  h.start()
  h.start()
  h.start()
  assert.deepEqual(h.state.phases, ['starting'])
  assert.equal(h.state.requests.length, 1)

  const stream = await h.grant()
  assert.equal(h.state.recorders.length, 1)
  assert.deepEqual(h.state.phases, ['starting', 'recording'])

  h.voice.stop()
  assert.deepEqual(liveStates(stream), ['ended'])
  assert.equal(h.state.recorders[0].stopCalls, 1)
  assert.equal(h.state.recorded.length, 1)
})

test('после остановки записи не остаётся живых дорожек', async () => {
  const h = setup()
  h.start()
  const stream = await h.grant()
  h.voice.stop()
  assert.deepEqual(liveStates(stream), ['ended'])
  assert.deepEqual(h.state.phases, ['starting', 'recording', 'idle'])
})

test('уход со страницы во время запроса микрофона не запускает запись', async () => {
  const h = setup()
  h.start()
  h.voice.dispose()

  const stream = await h.grant()
  assert.equal(h.state.recorders.length, 0)
  assert.deepEqual(liveStates(stream), ['ended'])
  assert.deepEqual(h.state.recorded, [])
  assert.deepEqual(h.state.phases, ['starting'])
})

test('после ухода со страницы запись не начинается', () => {
  const h = setup()
  h.voice.dispose()
  h.start()
  assert.equal(h.state.requests.length, 0)
  assert.deepEqual(h.state.phases, [])
})

test('после повторного появления экрана запись снова доступна', async () => {
  const h = setup()
  h.voice.dispose()
  h.voice.attach()
  h.start()
  await h.grant()
  assert.equal(h.state.recorders.length, 1)
  assert.deepEqual(h.state.phases, ['starting', 'recording'])
})

test('запись останавливается сама по таймеру', async () => {
  const h = setup()
  h.start()
  const stream = await h.grant()
  const [timerId, entry] = [...h.state.timers.scheduled.entries()][0]
  assert.equal(entry.milliseconds, 15000)

  h.state.timers.fire(timerId)
  assert.equal(h.state.recorders[0].stopCalls, 1)
  assert.deepEqual(liveStates(stream), ['ended'])
  assert.equal(h.state.recorded.length, 1)
})

test('остановка во время запроса микрофона отменяет запись', async () => {
  const h = setup()
  h.start()
  h.voice.stop()

  const stream = await h.grant()
  assert.deepEqual(h.state.phases, ['starting', 'idle'])
  assert.equal(h.state.recorders.length, 0)
  assert.deepEqual(liveStates(stream), ['ended'])
})

test('после остановки можно записать снова', async () => {
  const h = setup()
  h.start()
  await h.grant()
  h.voice.stop()

  h.start()
  await h.grant(1)
  assert.equal(h.state.requests.length, 2)
  assert.equal(h.state.recorders.length, 2)
  assert.deepEqual(h.state.phases, ['starting', 'recording', 'idle', 'starting', 'recording'])
})

test('записанные пакеты уходят одним фрагментом', async () => {
  const h = setup()
  h.start()
  await h.grant()
  const recorder = h.state.recorders[0]
  recorder.ondataavailable({ data: new Blob(['часть']) })
  recorder.ondataavailable({ data: new Blob([]) })

  h.voice.stop()
  assert.equal(h.state.recorded.length, 1)
  assert.equal(h.state.recorded[0].type, 'audio/webm;codecs=opus')
  assert.equal(await h.state.recorded[0].text(), 'часть')
})

test('отказ в доступе к микрофону возвращает в idle и сообщает об ошибке', async () => {
  const h = setup()
  h.start()
  const denial = new Error('Разрешение не выдано')
  h.state.requests[0].reject(denial)
  await flush()

  assert.deepEqual(h.state.phases, ['starting', 'idle'])
  assert.equal(h.state.recorders.length, 0)
  assert.equal(h.state.errors.length, 1)
  assert.equal(h.state.errors[0].source, 'request')
  assert.equal(h.state.errors[0].error, denial)
})

test('уход со страницы во время записи освобождает микрофон и не отдаёт фрагмент', async () => {
  const h = setup()
  h.start()
  const stream = await h.grant()
  const recorder = h.state.recorders[0]
  recorder.ondataavailable({ data: new Blob(['часть']) })

  h.voice.dispose()
  assert.equal(recorder.stopCalls, 1)
  assert.deepEqual(liveStates(stream), ['ended'])
  // Браузер может дослать onstop уже после ухода со страницы — фрагмент не уходит.
  recorder.onstop?.()
  assert.deepEqual(h.state.recorded, [])
  assert.deepEqual(h.state.phases, ['starting', 'recording'])
})

test('сбой MediaRecorder освобождает микрофон и сообщает об ошибке записи', async () => {
  const h = setup()
  h.start()
  const stream = await h.grant()

  h.state.recorders[0].onerror(makeRecordErrorEvent())
  assert.deepEqual(h.state.phases, ['starting', 'recording', 'idle'])
  assert.deepEqual(liveStates(stream), ['ended'])
  assert.equal(h.state.errors.length, 1)
  assert.equal(h.state.errors[0].source, 'recorder')
})


test('отказ конструктора MediaRecorder освобождает поток и возвращает idle', async () => {
  const h = setup({
    createRecorder: () => {
      throw new Error('конструктор недоступен')
    },
  })
  h.start()
  const stream = await h.grant()

  assert.deepEqual(h.state.phases, ['starting', 'idle'])
  assert.deepEqual(liveStates(stream), ['ended'])
  assert.equal(h.state.errors.length, 1)
  assert.equal(h.state.errors[0].source, 'recorder')
  assert.deepEqual(h.state.recorded, [])
})

test('ошибка запуска MediaRecorder освобождает поток и возвращает idle', async () => {
  const h = setup({
    createRecorder: (stream) => {
      const recorder = makeRecorder(stream)
      recorder.start = () => {
        throw new Error('start failed')
      }
      return recorder
    },
  })
  h.start()
  const stream = await h.grant()

  assert.deepEqual(h.state.phases, ['starting', 'idle'])
  assert.deepEqual(liveStates(stream), ['ended'])
  assert.equal(h.state.errors.length, 1)
  assert.equal(h.state.errors[0].source, 'recorder')
  assert.deepEqual(h.state.recorded, [])
})

test('после onerror поздние dataavailable и stop не отдают обрезанный фрагмент', async () => {
  const h = setup()
  h.start()
  await h.grant()
  const recorder = h.state.recorders[0]
  const lateData = recorder.ondataavailable
  const lateStop = recorder.onstop
  recorder.ondataavailable({ data: new Blob(['часть']) })

  recorder.onerror(makeRecordErrorEvent())
  assert.equal(recorder.ondataavailable, null)
  assert.equal(recorder.onstop, null)
  assert.equal(recorder.onerror, null)
  lateData({ data: new Blob(['поздняя часть']) })
  lateStop()

  assert.deepEqual(h.state.recorded, [])
  assert.equal(h.state.errors.length, 1)
  assert.equal(h.state.errors[0].source, 'recorder')
  assert.deepEqual(h.state.phases, ['starting', 'recording', 'idle'])
})
