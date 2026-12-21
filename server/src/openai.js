// Cria uma credencial temporária (ephemeral client secret) para a Realtime API.
// A chave permanente nunca sai deste módulo.
export function buildSessionBody(cfg) {
  return {
    expires_after: { anchor: 'created_at', seconds: cfg.ttlSeconds },
    session: {
      type: 'realtime',
      model: cfg.model,
      instructions: cfg.instructions,
      output_modalities: ['audio'],
      audio: {
        input: {
          format: { type: 'audio/pcm', rate: 24000 },
          // Push-to-talk: o app comita o áudio ao soltar o botão.
          turn_detection: null,
          transcription: { model: 'gpt-4o-mini-transcribe', language: 'pt' },
        },
        output: { format: { type: 'audio/pcm', rate: 24000 }, voice: cfg.voice },
      },
    },
  };
}

export class UpstreamError extends Error {
  constructor(status, detail) {
    super(`upstream ${status}`);
    this.status = status;
    this.detail = detail;
  }
}

export async function mintClientSecret(cfg, fetchImpl = fetch) {
  const res = await fetchImpl(`${cfg.baseUrl}/v1/realtime/client_secrets`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${cfg.apiKey}`, 'Content-Type': 'application/json' },
    body: JSON.stringify(buildSessionBody(cfg)),
    signal: AbortSignal.timeout(cfg.upstreamTimeoutMs),
  });
  const text = await res.text();
  let json;
  try { json = JSON.parse(text); } catch { json = null; }
  if (!res.ok) {
    // Só a mensagem do erro, nunca cabeçalhos/chave.
    throw new UpstreamError(res.status, json?.error?.message ?? 'erro desconhecido');
  }
  const value = json?.value ?? json?.client_secret?.value;
  if (typeof value !== 'string' || !value) throw new UpstreamError(502, 'resposta sem credencial');
  const expiresAt = json.expires_at ?? json.client_secret?.expires_at ?? null;
  const wsBase = cfg.baseUrl.replace(/^http/, 'ws');
  return {
    clientSecret: value,
    expiresAt,
    model: cfg.model,
    url: `${wsBase}/v1/realtime?model=${encodeURIComponent(cfg.model)}`,
  };
}
