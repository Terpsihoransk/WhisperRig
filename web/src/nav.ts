export type PageId =
  | 'dashboard'
  | 'server'
  | 'pc'
  | 'docker'
  | 'dispatcher'
  | 'youtrack'
  | 'opencode'
  | 'jarvis'
  | 'agents'
  | 'leads'
  | 'settings'
  | 'project'

export const NAV_ITEMS: ReadonlyArray<{ id: PageId; index: string; label: string }> = [
  { id: 'dashboard', index: '01', label: 'Дашборд' },
  { id: 'server', index: '02', label: 'Сервер' },
  { id: 'pc', index: '03', label: 'ПК' },
  { id: 'docker', index: '04', label: 'Docker' },
  { id: 'dispatcher', index: '05', label: 'Диспетчер' },
  { id: 'youtrack', index: '06', label: 'YouTrack' },
  { id: 'opencode', index: '07', label: 'OpenCode' },
  { id: 'jarvis', index: '08', label: 'Джарвис' },
  { id: 'agents', index: '09', label: 'Агенты' },
  { id: 'leads', index: '10', label: 'Лиды' },
  { id: 'settings', index: '11', label: 'Настройки' },
]
