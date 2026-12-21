// Simulação ponta a ponta do que o app Android faz, contra o mock da OpenAI:
// 1) pede credencial ao servidor  2) abre o WebSocket com a credencial temporária
// 3) pergunta 1 (áudio)  4) pergunta 2 na MESMA conexão (contexto mantido).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadConfig } from '../src/config.js';
import { createApp } from '../src/app.js';
import { startMockOpenAI } from './helpers/mock-openai.js';

const TOKEN = 'k'.repeat(43);

function ask(ws, pcm) {
  return new Promise((resolve, reject) => {
    const audio = []; let transcript = '';
    const onMsg = (m) => {
      const ev = JSON.parse(m.data);
      if (ev.type === 'response.output_audio.delta') audio.push(Buffer.from(ev.delta, 'base64'));
      if (ev.type === 'response.output_audio_transcript.done') transcript = ev.transcript;
      if (ev.type === 'error') { ws.removeEventListener('message', onMsg); reject(new Error(ev.error.code)); }
      if (ev.type === 'response.done') { ws.removeEventListener('message', onMsg); resolve({ audio: Buffer.concat(audio), transcript }); }
    };
    ws.addEventListener('message', onMsg);
    // Envia em blocos de 20 ms (960 B) como o app faz durante o botão pressionado
    for (let i = 0; i < pcm.length; i += 960) {
      ws.send(JSON.stringify({ type: 'input_audio_buffer.append', audio: pcm.subarray(i, i + 960).toString('base64') }));
    }
    ws.send(JSON.stringify({ type: 'input_audio_buffer.commit' }));   // botão solto
    ws.send(JSON.stringify({ type: 'response.create' }));
  });
}

test('duas perguntas na mesma conversa, com credencial temporária', async () => {
  const mock = await startMockOpenAI();
  const app = createApp(loadConfig({ OPENAI_API_KEY: 'sk-test', APP_TOKENS: TOKEN, OPENAI_BASE_URL: mock.baseUrl }), { log: { info() {}, error() {} } });
  await new Promise((r) => app.listen(0, '127.0.0.1', r));
  try {
    const sess = await (await fetch(`http://127.0.0.1:${app.address().port}/v1/realtime/session`, { method: 'POST', headers: { Authorization: `Bearer ${TOKEN}` } })).json();
    assert.ok(!JSON.stringify(sess).includes('sk-test'));

    // WebSocket nativo do Node (undici) aceita headers via opção `headers` — equivalente ao OkHttp do app.
    const ws = new WebSocket(sess.url, { headers: { Authorization: `Bearer ${sess.clientSecret}` } });
    await new Promise((res, rej) => { ws.onopen = res; ws.onerror = () => rej(new Error('ws error')); });

    const oneSecond = Buffer.alloc(24000 * 2, 7);
    const a1 = await ask(ws, oneSecond);
    assert.ok(a1.audio.length > 0);
    assert.match(a1.transcript, /1 pergunta/);
    const a2 = await ask(ws, oneSecond);
    assert.match(a2.transcript, /2 pergunta/, 'segunda pergunta enxerga a primeira (mesma sessão)');
    assert.equal(mock.state.sessions.length, 1, 'uma única conexão = um único contexto');
    ws.close();
  } finally { app.close(); await mock.close(); }
});

test('commit com áudio curto demais devolve erro (o app deve proteger)', async () => {
  const mock = await startMockOpenAI();
  try {
    const ws = new WebSocket(`ws://127.0.0.1:${mock.port}/v1/realtime?model=m`, { headers: { Authorization: 'Bearer ek_test_1' } });
    await new Promise((res) => (ws.onopen = res));
    await assert.rejects(ask(ws, Buffer.alloc(960)), /input_audio_buffer_commit_empty/);
    ws.close();
  } finally { await mock.close(); }
});

test('WebSocket sem credencial é recusado', async () => {
  const mock = await startMockOpenAI();
  try {
    const ws = new WebSocket(`ws://127.0.0.1:${mock.port}/v1/realtime?model=m`);
    await assert.rejects(new Promise((res, rej) => { ws.onopen = res; ws.onerror = () => rej(new Error('recusado')); }), /recusado/);
  } finally { await mock.close(); }
});
