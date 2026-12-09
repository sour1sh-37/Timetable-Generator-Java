import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import './index.css'
import App from './App.tsx'
import { initTheme } from './utils/themeManager'
import { ExperienceModeProvider } from './context/ExperienceModeContext'

// Initialize saved theme & accent early before render
initTheme();

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <ExperienceModeProvider>
      <App />
    </ExperienceModeProvider>
  </StrictMode>,
)
