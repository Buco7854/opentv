import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { applyTheme } from './preferences';
import { registerOpenTvWorker } from './pwa';
import { App } from './App';
import './index.css';

applyTheme();
registerOpenTvWorker();

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
);
