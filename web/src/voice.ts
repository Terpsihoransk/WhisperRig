import { apiFetch } from './api'

export type JarvisVoiceAudio = {
  mime: string
  format?: string
  base64: string
}

export type JarvisVoiceResponse = {
  ok: boolean
  user: string
  person: string
  text: string
  handled: boolean
  answer: string | null
  audio: JarvisVoiceAudio | null
  message?: string
}

export function sendJarvisVoice(audio: Blob, synthesize: boolean): Promise<JarvisVoiceResponse> {
  const form = new FormData()
  form.append('audio', audio, 'command.wav')
  form.append('synthesize', synthesize ? 'true' : 'false')
  return apiFetch<JarvisVoiceResponse>('/api/v1/jarvis/voice', {
    method: 'POST',
    body: form,
  })
}
