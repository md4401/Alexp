import http from 'node:http';
import { makeAuthenticator, makeRateLimiter } from './auth.js';
import { mintClientSecret, UpstreamError } from './openai.js';

const SESSION_PATH = '/v1/realtime/session';

function send(res, status, body, extra = {}) {
  const data = JSON.stringify(body);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(data),
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
    ...extra,
  });
  res.end(data);
}

export function createApp(cfg, { fetchImpl = fetch, log = console } = {}) {
  const authenticate = makeAuthenticator(cfg.appTokens);
  const allow = makeRateLimiter(cfg.ratePerMinute);

  return http.createServer(async (req, res) => {
    const path = (req.url ?? '/').split('?')[0];
    try {
      if (path === '/healthz') {
        return req.method === 'GET' ? send(res, 200, { ok: true }) : send(res, 405, { error: 'method_not_allowed' });
      }
      if (path !== SESSION_PATH) return send(res, 404, { error: 'not_found' });
      if (req.method !== 'POST') return send(res, 405, { error: 'method_not_allowed' }, { Allow: 'POST' });

      const who = authenticate(req.headers.authorization);
      if (who < 0) {
        return send(res, 401, { error: 'unauthorized' }, { 'WWW-Authenticate': 'Bearer' });
      }
      const rl = allow(who);
      if (!rl.ok) return send(res, 429, { error: 'rate_limited' }, { 'Retry-After': String(rl.retryAfter) });

      req.resume(); // corpo ignorado; configuração vive no servidor
      const session = await mintClientSecret(cfg, fetchImpl);
      log.info?.(`sessão criada para dispositivo #${who} (expira ${session.expiresAt})`);
      return send(res, 200, session);
    } catch (err) {
      if (err instanceof UpstreamError) {
        log.error?.(`OpenAI respondeu ${err.status}: ${err.detail}`);
        const status = err.status === 429 ? 503 : 502;
        return send(res, status, { error: 'upstream_error', upstreamStatus: err.status, detail: err.detail });
      }
      log.error?.(`erro interno: ${err?.name}: ${err?.message}`);
      return send(res, 500, { error: 'internal_error' });
    }
  });
}
