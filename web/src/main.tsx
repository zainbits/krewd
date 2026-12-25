import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { App } from './ui/App'
import { store } from './lib/store'
import { applyTheme, readChoice } from './lib/theme'
import { applyBlur, readBlur } from './lib/glass'
import { watchViewport } from './lib/device'
import './ui/kit/kit.css'
import './styles.css'

applyTheme(readChoice(), null)
applyBlur(readBlur())
watchViewport()
void store.start()
createRoot(document.getElementById('root')!).render(<StrictMode><App /></StrictMode>)
