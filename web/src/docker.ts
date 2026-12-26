export type DockerHealth = 'healthy' | 'unhealthy' | 'starting' | null

export type DockerContainer = {
  name: string
  image: string
  state: string
  status: string
  health: DockerHealth
  ports: string
}

export type DockerContainersResponse = {
  error: string | null
  containers: DockerContainer[]
}

export type DockerLogsResponse = {
  container: string
  lines: string[]
  error: string | null
}
