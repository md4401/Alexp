import { createHash, timingSafeEqual } from 'node:crypto';

const sha = (s) => createHash('sha256').update(s).digest();

// Compara em tempo constante (hash antes, para igualar comprimentos).
export function makeAuthenticator(tokens) {
  const hashes = tokens.map(sha);
  return function authenticate(header) {
    if (typeof header !== 'string') return -1;
    const m = /^Bearer\s+(\S+)$/i.exec(header);
    if (!m) return -1;
    const h = sha(m[1]);
    let found = -1;
    for (let i = 0; i < hashes.length; i++) {
      if (timingSafeEqual(h, hashes[i]) && found < 0) found = i;
    }
    return found; // índice do token (identifica o dispositivo) ou -1
  };
}

// Janela deslizante simples por chave.
export function makeRateLimiter(limit, windowMs = 60_000, now = () => Date.now()) {
  const hits = new Map();
  return function allow(key) {
    const t = now();
    const arr = (hits.get(key) ?? []).filter((x) => t - x < windowMs);
    if (arr.length >= limit) {
      hits.set(key, arr);
      return { ok: false, retryAfter: Math.ceil((windowMs - (t - arr[0])) / 1000) };
    }
    arr.push(t);
    hits.set(key, arr);
    return { ok: true };
  };
}
