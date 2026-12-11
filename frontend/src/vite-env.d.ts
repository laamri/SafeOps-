/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** Origin of the api-gateway when it is not the app's own origin (default: same origin, /api proxied). */
  readonly VITE_API_BASE_URL?: string;
  /** Keycloak, as the browser reaches it. */
  readonly VITE_KEYCLOAK_URL?: string;
  readonly VITE_KEYCLOAK_REALM?: string;
  readonly VITE_KEYCLOAK_CLIENT_ID?: string;
}

interface ImportMeta {
  readonly env: ImportMetaEnv;
}
