import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import App from './App'
import { applyTheme, readStoredTheme } from './theme'
import './fonts.css'
import './tokens.css'
import './base.css'
import './components.css'
import './styles.css'
import './agents.css'
import './leads.css'

applyTheme(readStoredTheme())

const rootElement = document.getElementById('root')
if (!rootElement) {
  throw new Error('Не найден корневой элемент приложения')
}

createRoot(rootElement).render(
  <StrictMode>
    <App />
  </StrictMode>,
)
