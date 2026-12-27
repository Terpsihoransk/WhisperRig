import { useCallback, useEffect, useState } from 'react'

export type Theme = 'dark' | 'light'

const STORAGE_KEY = 'whisperrig.theme'

export function readStoredTheme(): Theme {
  try {
    const stored = window.localStorage.getItem(STORAGE_KEY)
    if (stored === 'dark' || stored === 'light') {
      return stored
    }
  } catch {
    // localStorage может быть недоступен в приватном режиме — работаем с темой по умолчанию.
  }
  return 'dark'
}

export function applyTheme(theme: Theme): void {
  document.documentElement.dataset.mode = theme
}

export function useTheme(): { theme: Theme; toggleTheme: () => void } {
  const [theme, setTheme] = useState<Theme>(() => readStoredTheme())

  useEffect(() => {
    applyTheme(theme)
  }, [theme])

  const toggleTheme = useCallback(() => {
    setTheme((current) => {
      const next: Theme = current === 'dark' ? 'light' : 'dark'
      try {
        window.localStorage.setItem(STORAGE_KEY, next)
      } catch {
        // Без сохранения тема всё равно переключится до перезагрузки страницы.
      }
      applyTheme(next)
      return next
    })
  }, [])

  return { theme, toggleTheme }
}
