export type PageId =
  | 'dashboard'
  | 'server'
  | 'docker'
  | 'dispatcher'
  | 'youtrack'
  | 'opencode'
  | 'jarvis'
  | 'agents'
  | 'settings'
  | 'project'

export const NAV_ITEMS: ReadonlyArray<{ id: PageId; index: string; label: string }> = [
  { id: 'dashboard', index: '01', label: 'Дашборд' },
  { id: 'server', index: '02', label: 'Сервер' },
  { id: 'docker', index: '03', label: 'Docker' },
  { id: 'dispatcher', index: '04', label: 'Диспетчер' },
  { id: 'youtrack', index: '05', label: 'YouTrack' },
  { id: 'opencode', index: '06', label: 'OpenCode' },
  { id: 'jarvis', index: '07', label: 'Джарвис' },
  { id: 'agents', index: '08', label: 'Агенты' },
  { id: 'settings', index: '09', label: 'Настройки' },
]
