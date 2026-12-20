import { t } from '../i18n';

export const API_PREFIX = '/api/v1';

export interface ApiErrorBody {
  code?: string;
  message?: string;
  field?: string | null;
}

/** A failed API call with the structured error returned by the server. */
export class ApiError extends Error {
  constructor(
    message: string,
    readonly status: number,
    readonly code: string | null = null,
    readonly field: string | null = null,
    /** The decoded response is retained for typed errors such as auth challenges. */
    readonly body: unknown = null,
  ) {
    super(message);
    this.name = 'ApiError';
  }
}

export const TRANSPORT_STATUS = 0;

export const isTransportError = (error: unknown): error is ApiError =>
  error instanceof ApiError && error.status === TRANSPORT_STATUS;

export type AccessTokenProvider = () => string | null | Promise<string | null>;
export type UnauthorizedListener = () => void;
export type ForbiddenListener = () => void;
export interface RequestBehavior {
  /** Public authentication failures must not expire an already valid browser session. */
  broadcastAuthFailure?: boolean;
  timeoutMs?: number;
}

// Reads served entirely by OpenTV should fail promptly on an unreachable hub.
// Provider operations, uploads and mutations have separate budgets.
export const INTERACTIVE_READ_MS = 8_000;
export const DEFAULT_TIMEOUT_MS = 30_000;
export const PROVIDER_TIMEOUT_MS = 10 * 60_000;

// Calling a browser's native fetch as an object method can give it the wrong
// receiver and cause "Illegal invocation". The wrapper keeps injection easy
// for tests while always invoking the platform function through globalThis.
const browserFetch: typeof fetch = (input, init) => globalThis.fetch(input, init);

const isJson = (response: Response) =>
  (response.headers.get('content-type') ?? '').toLowerCase().includes('json');

const isEmpty = (response: Response) => response.headers.get('content-length') === '0';

function transportError(cause: unknown, budget: AbortSignal): ApiError {
  if (budget.aborted) return new ApiError(t('common.requestTimeout'), TRANSPORT_STATUS, 'timeout');
  if (cause instanceof DOMException && cause.name === 'AbortError') {
    return new ApiError(cause.message, TRANSPORT_STATUS, 'aborted');
  }
  return new ApiError(t('common.networkError'), TRANSPORT_STATUS, 'network');
}

/**
 * HTTP transport for the executable API.
 *
 * Authentication is intentionally a transport concern: the bearer provider is
 * installed once at composition instead of modifying every feature call.
 */
export class ApiHttpClient {
  private unauthorizedListeners = new Set<UnauthorizedListener>();
  private forbiddenListeners = new Set<ForbiddenListener>();

  constructor(
    private readonly fetchImpl: typeof fetch = browserFetch,
    private readonly accessToken?: AccessTokenProvider,
    private readonly useProxyCookies: () => boolean = () => false,
  ) {}

  onUnauthorized(listener: UnauthorizedListener): () => void {
    this.unauthorizedListeners.add(listener);
    return () => this.unauthorizedListeners.delete(listener);
  }

  onForbidden(listener: ForbiddenListener): () => void {
    this.forbiddenListeners.add(listener);
    return () => this.forbiddenListeners.delete(listener);
  }

  notifyUnauthorized() {
    this.unauthorizedListeners.forEach((listener) => listener());
  }

  endpoint(path: string): string {
    return `${API_PREFIX}${path}`;
  }

  async raw(
    path: string,
    init: RequestInit = {},
    behavior: RequestBehavior = {},
  ): Promise<Response> {
    const headers = new Headers(init.headers);
    const token = await this.accessToken?.();
    if (token) headers.set('Authorization', `Bearer ${token}`);
    const budget = AbortSignal.timeout(behavior.timeoutMs ?? DEFAULT_TIMEOUT_MS);
    const signal = init.signal ? AbortSignal.any([init.signal, budget]) : budget;
    let response: Response;
    try {
      response = await this.fetchImpl(this.endpoint(path), {
        ...init,
        credentials: this.useProxyCookies() ? 'same-origin' : 'omit',
        headers,
        signal,
      });
    } catch (cause) {
      throw transportError(cause, budget);
    }
    if ((response.status === 401 || response.status === 403)
        && behavior.broadcastAuthFailure !== false) {
      // A request can outlive the bearer that authorized it. In particular, another tab may
      // replace the session while this one is waiting for a response. Never let that old 401/403
      // invalidate or re-check the newer account.
      let stillCurrent = true;
      if (this.accessToken) {
        try {
          stillCurrent = await this.accessToken() === token;
        } catch {
          stillCurrent = false;
        }
      }
      if (stillCurrent && response.status === 401) {
        this.unauthorizedListeners.forEach((listener) => listener());
      } else if (stillCurrent && response.status === 403) {
        this.forbiddenListeners.forEach((listener) => listener());
      }
    }
    return response;
  }

  async json<T>(
    path: string,
    init?: RequestInit,
    behavior?: RequestBehavior,
  ): Promise<T> {
    const response = await this.raw(path, init, behavior);
    if (!response.ok) throw await this.toError(response);
    if (response.status === 204 || isEmpty(response)) return null as T;
    if (!isJson(response)) {
      throw new ApiError(t('common.unexpectedResponse'), response.status, 'unexpected_response');
    }
    try {
      return await response.json() as T;
    } catch (cause) {
      // The response headers can arrive before a stalled body times out.
      if (cause instanceof DOMException && cause.name === 'TimeoutError') {
        throw new ApiError(t('common.requestTimeout'), TRANSPORT_STATUS, 'timeout');
      }
      throw cause;
    }
  }

  socketUrl(path: string, token?: string): string {
    const protocol = location.protocol === 'https:' ? 'wss:' : 'ws:';
    const url = new URL(`${protocol}//${location.host}${this.endpoint(path)}`);
    if (token) url.searchParams.set('ws_token', token);
    return url.toString();
  }

  private async toError(response: Response): Promise<ApiError> {
    let message = `HTTP ${response.status}`;
    let code: string | null = null;
    let field: string | null = null;
    let body: unknown = null;
    try {
      body = await response.json();
      const errorBody = body as ApiErrorBody;
      message = errorBody.message || message;
      code = errorBody.code ?? null;
      field = errorBody.field ?? null;
    } catch {
      // Non-JSON upstream failures retain their useful HTTP status.
    }
    return new ApiError(message, response.status, code, field, body);
  }
}

export const ACCESS_TOKEN_STORAGE_KEY = 'opentv.accessToken';
let volatileAccessToken: string | null = null;

export function browserAccessToken(): string | null {
  try {
    const stored = localStorage.getItem(ACCESS_TOKEN_STORAGE_KEY);
    volatileAccessToken = stored;
    return stored;
  } catch {
    return volatileAccessToken;
  }
}

export function setBrowserAccessToken(token: string | null) {
  volatileAccessToken = token;
  try {
    if (token) localStorage.setItem(ACCESS_TOKEN_STORAGE_KEY, token);
    else localStorage.removeItem(ACCESS_TOKEN_STORAGE_KEY);
  } catch {
    // Storage-disabled browsers retain the session for this page lifetime only.
  }
}

// The tab remembers a working proxy session across redirects. An explicit
// "without cookies" choice also suppresses automatic discovery in this tab.
const PROXY_COOKIES_KEY = 'opentv.proxyCookies';
let volatileProxyCookies: boolean | undefined;

function proxyCookieChoice(): boolean | undefined {
  if (volatileProxyCookies !== undefined) return volatileProxyCookies;
  try {
    const stored = sessionStorage.getItem(PROXY_COOKIES_KEY);
    return stored == null ? undefined : stored === '1';
  } catch { return undefined; }
}

export function proxyCookiesEnabled(): boolean {
  return proxyCookieChoice() === true;
}

export function setProxyCookiesEnabled(enabled: boolean) {
  try {
    sessionStorage.setItem(PROXY_COOKIES_KEY, enabled ? '1' : '0');
    volatileProxyCookies = undefined;
  } catch {
    volatileProxyCookies = enabled;
  }
}

function isStartupReply(input: string, response: Response, body: unknown): boolean {
  if (!body || typeof body !== 'object') return false;
  if (input === API_PREFIX + '/auth/capabilities') {
    return response.ok && 'bootstrapRequired' in body && typeof body.bootstrapRequired === 'boolean'
      && 'passwordEnabled' in body && typeof body.passwordEnabled === 'boolean';
  }
  if (response.status === 401) return 'code' in body && body.code === 'unauthenticated';
  return response.ok && 'id' in body && typeof body.id === 'string'
    && 'playlistIds' in body && Array.isArray(body.playlistIds);
}

// Some SSO gateways accept the page navigation but reject cookie-free API
// reads. Probe once on startup only, with the original bearer and time budget.
const fetchBrowserApi: typeof fetch = async (input, init) => {
  const response = await browserFetch(input, init);
  if (response.status !== 419 || init?.credentials !== 'omit' || (init.method ?? 'GET') !== 'GET'
      || (input !== API_PREFIX + '/auth/capabilities' && input !== API_PREFIX + '/auth/me')
      || proxyCookieChoice() === false || init.signal?.aborted) return response;

  try {
    const retry = await browserFetch(input, {
      ...init, credentials: 'same-origin', mode: 'same-origin', redirect: 'error',
    });
    // A redirect, login HTML or proxy 401 must not replace the original
    // recovery screen or cause the saved OpenTV session to be discarded.
    if (!isJson(retry) || (!retry.ok && retry.status !== 401)) return response;
    if (!isStartupReply(input, retry, await retry.clone().json()) || proxyCookieChoice() === false) return response;
    void response.body?.cancel().catch(() => {});
    setProxyCookiesEnabled(true);
    return retry;
  } catch (cause) {
    if (init.signal?.aborted) throw cause;
    return response;
  }
};

export const browserApiHttp = new ApiHttpClient(fetchBrowserApi, browserAccessToken, proxyCookiesEnabled);

export const jsonBody = (method: 'POST' | 'PUT' | 'PATCH', body: unknown): RequestInit => ({
  method,
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify(body),
});

export const post = (body: unknown) => jsonBody('POST', body);
export const put = (body: unknown) => jsonBody('PUT', body);
