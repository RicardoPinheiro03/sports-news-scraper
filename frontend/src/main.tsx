import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { createDemoNewsApi } from './api/demo';
import { createHttpNewsApi } from './api/http';
import { createHttpSessionApi } from './api/session';
import { App } from './App';
import './styles.css';
import './article.css';
import './account.css';

// Spring Security starts the Keycloak sign-in at this address.
const SIGN_IN_URL = '/oauth2/authorization/keycloak';

const demo = import.meta.env.MODE === 'demo';
const clock = () => new Date();
const api = demo ? createDemoNewsApi(clock) : createHttpNewsApi((...args) => fetch(...args));
const session = demo
  ? null
  : createHttpSessionApi(
      (...args) => fetch(...args),
      () => document.cookie,
    );

const root = document.getElementById('root');
if (!root) throw new Error('The page has no #root element');
createRoot(root).render(
  <StrictMode>
    <App
      api={api}
      clock={clock}
      signInUrl={demo ? null : SIGN_IN_URL}
      session={session}
      openPage={(address) => window.location.assign(address)}
      demo={demo}
    />
  </StrictMode>,
);
