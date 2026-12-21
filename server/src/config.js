// Leitura e validação das variáveis de ambiente. Nada aqui é logado.
const DEFAULT_INSTRUCTIONS = [
  'Você é o Jarvis, um assistente de voz pessoal.',
  'Responda sempre em português do Brasil, com frases curtas e naturais para serem ouvidas em um fone.',
  'Não use listas, markdown nem emojis. Lembre-se do que foi dito antes na conversa e use esse contexto nas perguntas seguintes.',
  'Se não entender o áudio, peça para repetir.',
].join(' ');

function int(env, name, def, min, max) {
  const raw = env[name];
  if (raw === undefined || raw === '') return def;
  const n = Number(raw);
  if (!Number.isInteger(n) || n < min || n > max) {
    throw new Error(`${name} deve ser um inteiro entre ${min} e ${max}`);
  }
  return n;
}

export function loadConfig(env = process.env, { requireKey = true } = {}) {
  const tokens = (env.APP_TOKENS ?? '')
    .split(',')
    .map((t) => t.trim())
    .filter(Boolean);
  if (tokens.length === 0) throw new Error('APP_TOKENS não definido (use: npm run gen:token)');
  for (const t of tokens) {
    if (t.length < 32) throw new Error('Cada token em APP_TOKENS precisa ter pelo menos 32 caracteres');
  }
  const apiKey = env.OPENAI_API_KEY ?? '';
  if (requireKey && !apiKey) throw new Error('OPENAI_API_KEY não definido');

  const baseUrl = (env.OPENAI_BASE_URL || 'https://api.openai.com').replace(/\/+$/, '');
  return Object.freeze({
    port: int(env, 'PORT', 8080, 1, 65535),
    apiKey,
    appTokens: tokens,
    baseUrl,
    model: env.OPENAI_REALTIME_MODEL || 'gpt-realtime-2.1-mini',
    voice: env.OPENAI_VOICE || 'marin',
    instructions: env.JARVIS_INSTRUCTIONS || DEFAULT_INSTRUCTIONS,
    ttlSeconds: int(env, 'SESSION_TTL_SECONDS', 600, 10, 7200),
    ratePerMinute: int(env, 'RATE_LIMIT_PER_MIN', 10, 1, 600),
    upstreamTimeoutMs: int(env, 'UPSTREAM_TIMEOUT_MS', 10000, 1000, 60000),
  });
}
