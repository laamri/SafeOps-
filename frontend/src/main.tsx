import { createRoot } from 'react-dom/client';

import App from './App';
import { ErrorBoundary } from '@/components/error-boundary';
import { DIR, LOCALE, translate } from './i18n';

import './index.css';

document.documentElement.lang = LOCALE.slice(0, 2);
document.documentElement.dir = DIR;
document.title = translate('agency', 'app.title');

if (window.parent !== window && window.location.pathname === '/auth/return') {
  window.parent.postMessage(window.location.href, window.location.origin);
} else createRoot(document.getElementById('root')!, {
  // Keeps caught errors off reportError(), which would raise the dev overlay.
  onCaughtError: (error, errorInfo) => {
    console.error(error, errorInfo.componentStack);
  },
}).render(
  <ErrorBoundary>
    <App />
  </ErrorBoundary>,
);
