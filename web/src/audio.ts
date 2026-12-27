export const MAX_VOICE_SECONDS = 15
const TARGET_SAMPLE_RATE = 16000

function writeAscii(view: DataView, offset: number, text: string): void {
  for (let i = 0; i < text.length; i += 1) {
    view.setUint8(offset + i, text.charCodeAt(i))
  }
}

// Кодирует моно-сэмплы в WAV PCM 16 бит — такой формат принимает голосовой API Джарвиса.
export function encodeWav(samples: Float32Array, sampleRate: number): ArrayBuffer {
  const buffer = new ArrayBuffer(44 + samples.length * 2)
  const view = new DataView(buffer)
  writeAscii(view, 0, 'RIFF')
  view.setUint32(4, 36 + samples.length * 2, true)
  writeAscii(view, 8, 'WAVE')
  writeAscii(view, 12, 'fmt ')
  view.setUint32(16, 16, true)
  view.setUint16(20, 1, true)
  view.setUint16(22, 1, true)
  view.setUint32(24, sampleRate, true)
  view.setUint32(28, sampleRate * 2, true)
  view.setUint16(32, 2, true)
  view.setUint16(34, 16, true)
  writeAscii(view, 36, 'data')
  view.setUint32(40, samples.length * 2, true)
  let offset = 44
  for (let i = 0; i < samples.length; i += 1) {
    const clamped = Math.max(-1, Math.min(1, samples[i]))
    view.setInt16(offset, clamped < 0 ? clamped * 0x8000 : clamped * 0x7fff, true)
    offset += 2
  }
  return buffer
}

function mixDownTo16k(buffer: AudioBuffer): Float32Array {
  const channels = buffer.numberOfChannels
  const sourceRate = buffer.sampleRate
  const maxFrames = Math.min(buffer.length, Math.floor(MAX_VOICE_SECONDS * sourceRate))
  const ratio = sourceRate / TARGET_SAMPLE_RATE
  const length = Math.max(1, Math.floor(maxFrames / ratio))
  const output = new Float32Array(length)
  const channelData: Float32Array[] = []
  for (let c = 0; c < channels; c += 1) {
    channelData.push(buffer.getChannelData(c))
  }
  for (let i = 0; i < length; i += 1) {
    const start = Math.floor(i * ratio)
    const end = Math.min(maxFrames, Math.max(start + 1, Math.floor((i + 1) * ratio)))
    let sum = 0
    for (let j = start; j < end; j += 1) {
      let frame = 0
      for (let c = 0; c < channels; c += 1) {
        frame += channelData[c][j]
      }
      sum += frame / channels
    }
    output[i] = sum / (end - start)
  }
  return output
}

export async function recordingToWav(blob: Blob): Promise<Blob> {
  if (blob.size === 0) {
    throw new Error('Запись пустая. Попробуйте записать команду ещё раз.')
  }
  const AudioContextCtor: typeof AudioContext | undefined =
    window.AudioContext ??
    (window as typeof window & { webkitAudioContext?: typeof AudioContext }).webkitAudioContext
  if (!AudioContextCtor) {
    throw new Error('Браузер не умеет обрабатывать запись микрофона.')
  }
  const audioData = await blob.arrayBuffer()
  const context = new AudioContextCtor()
  try {
    const decoded = await context.decodeAudioData(audioData)
    const samples = mixDownTo16k(decoded)
    return new Blob([encodeWav(samples, TARGET_SAMPLE_RATE)], { type: 'audio/wav' })
  } catch {
    throw new Error('Не удалось обработать запись. Попробуйте записать команду ещё раз.')
  } finally {
    await context.close()
  }
}

export function base64ToBlob(base64: string, mime: string): Blob {
  const binary = window.atob(base64)
  const bytes = new Uint8Array(binary.length)
  for (let i = 0; i < binary.length; i += 1) {
    bytes[i] = binary.charCodeAt(i)
  }
  return new Blob([bytes], { type: mime || 'audio/wav' })
}
