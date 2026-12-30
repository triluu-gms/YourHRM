import '@ant-design/v5-patch-for-react-19';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import 'antd/dist/reset.css';
import { App } from './app/App';
import { captureInstallPrompt, registerServiceWorker } from './shared/pwa';

// PWA (SAAS-P2C-12): keep the install prompt for later; the service worker caches static files only.
captureInstallPrompt();
registerServiceWorker();

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
);
