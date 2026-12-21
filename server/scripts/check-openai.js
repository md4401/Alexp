// Verifica, com a SUA chave, se o modelo e o fluxo Realtime funcionam (sem áudio, só texto → áudio).
// Uso: OPENAI_API_KEY=sk-... APP_TOKENS=<qualquer 32+ chars> npm run check:openai
import { loadConfig } from '../src/config.js';
import { mintClientSecret } from '../src/openai.js';

const cfg = loadConfig({ APP_TOKENS: 'x'.repeat(32), ...process.env });
console.log(`Modelo: ${cfg.model}`);
const s = await mintClientSecret(cfg);
console.log(`1/3 credencial temporária criada (${s.clientSecret.slice(0, 6)}…, expira ${s.expiresAt})`);

const ws = new WebSocket(s.url, { headers: { Authorization: `Bearer ${s.clientSecret}` } });
const done = new Promise((resolve, reject) => {
  const t = setTimeout(() => reject(new Error('timeout de 30 s')), 30_000);
  let bytes = 0, transcript = '';
  ws.onerror = () => reject(new Error('falha no WebSocket'));
  ws.onopen = () => {
    console.log('2/3 WebSocket conectado');
    ws.send(JSON.stringify({ type: 'conversation.item.create', item: { type: 'message', role: 'user', content: [{ type: 'input_text', text: 'Diga olá e seu nome em uma frase.' }] } }));
    ws.send(JSON.stringify({ type: 'response.create' }));
  };
  ws.onmessage = (m) => {
    const ev = JSON.parse(m.data);
    if (ev.type === 'response.output_audio.delta') bytes += Buffer.from(ev.delta, 'base64').length;
    if (ev.type === 'response.output_audio_transcript.done') transcript = ev.transcript;
    if (ev.type === 'error') { clearTimeout(t); reject(new Error(`${ev.error?.code}: ${ev.error?.message}`)); }
    if (ev.type === 'response.done') { clearTimeout(t); resolve({ bytes, transcript }); }
  };
});
try {
  const r = await done;
  console.log(`3/3 resposta: "${r.transcript}" (${(r.bytes / 48000).toFixed(1)} s de áudio)`);
  console.log('OK');
} catch (e) { console.error(`FALHOU: ${e.message}`); process.exitCode = 1; }
ws.close();
