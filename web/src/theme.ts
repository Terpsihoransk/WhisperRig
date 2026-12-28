import { useCallback, useEffect, useState } from 'react'

export type Theme = 'dark' | 'light' | 'warm'

export const THEME_LABELS: Record<Theme, string> = {
  dark: 'Тихий лес',
  light: 'Светлая',
  warm: 'Тёплый уголь',
}

const STORAGE_KEY = 'whisperrig.theme'

export function readStoredTheme(): Theme {
  try {
    const stored = window.localStorage.getItem(STORAGE_KEY)
    if (stored === 'dark' || stored === 'light' || stored === 'warm') {
      return stored
    }
  } catch {
    // localStorage может быть недоступен в приватном режиме — работаем с темой по умолчанию.
  }
  return 'dark'
}

export function applyTheme(theme: Theme): void {
  document.documentElement.dataset.mode = theme
  const meta = document.querySelector<HTMLMetaElement>('meta[name="theme-color"]')
  if (meta) {
    const background = getComputedStyle(document.documentElement).getPropertyValue('--bg').trim()
    if (background) {
      meta.content = background
    }
  }
}

export function useTheme(): { theme: Theme; setTheme: (theme: Theme) => void } {
  const [theme, setTheme] = useState<Theme>(() => readStoredTheme())

  useEffect(() => {
    applyTheme(theme)
    try {
      window.localStorage.setItem(STORAGE_KEY, theme)
    } catch {
      // Без сохранения тема всё равно переключится до перезагрузки страницы.
    }
  }, [theme])

  const changeTheme = useCallback((next: Theme) => {
    setTheme(next)
  }, [])

  return { theme, setTheme: changeTheme }
}
