export type PcHost = {
  hostname: string
  os: string
  kernel: string
  uptime_seconds: number | null
  load_average: number[] | null
  cores: number | null
}

export type PcMemory = {
  used_bytes: number
  total_bytes: number
  percent: number
}

export type PcDisk = {
  mount: string
  used_bytes: number
  free_bytes: number
  total_bytes: number
  percent: number
}

export type PcTemperature = {
  label: string
  celsius: number | null
}

export type PcNetwork = {
  interface: string | null
  address: string | null
  wifi_ssid: string | null
  wifi_signal_percent: number | null
  rx_kib_per_s: number | null
  tx_kib_per_s: number | null
}

export type PcMetrics = {
  cpu_percent: number | null
  cpu_freq_ghz: number | null
  gpu_busy_percent: number | null
  gpu_vram_used_bytes: number | null
  gpu_vram_total_bytes: number | null
  memory: PcMemory | null
  swap: PcMemory | null
  disk: PcDisk | null
  temperatures: {
    cpu: PcTemperature
    gpu: PcTemperature
    disk: PcTemperature
  }
  network: PcNetwork
  errors: string[]
}

export type PcContainer = {
  name: string
  image: string
  state: string
  status: string
  health: 'healthy' | 'unhealthy' | 'starting' | null
  ports: string
  project: string | null
}

export type PcDocker = {
  error: string | null
  containers: PcContainer[]
  summary: {
    total: number
    running: number
    healthy: number
    unhealthy: number
    stopped: number
  }
}

export type PcStand = {
  project: string
  name: string
  port: number | null
  containers: string[]
  running: number
  total: number
}

export type PcService = {
  key: string
  label: string
  state: string | null
  active: boolean
  detail: string
}

export type PcServices = {
  error: string | null
  items: PcService[]
  failed_units: string[]
  failed_user_units: string[]
}

export type PcOverview = {
  generated_at: string
  error: string | null
  host: PcHost | null
  metrics: PcMetrics | null
  docker: PcDocker | null
  stands: PcStand[]
  services: PcServices | null
}
