import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { loadConfig } from '../src/config.js';
import { createApp } from '../src/app.js';
import { startMockOpenAI } from './helpers/mock-openai.js';

const TOKEN = 'a'.repeat(43);
const silent = { info() {}, error() {} };
let mock, app, base;

before(async () => {
  mock = await startMockOpenAI();
  const cfg = loadConfig({ OPENAI_API_KEY: 'sk-test', APP_TOKENS: `${TOKEN},${'b'.repeat(40)}`, OPENAI_BASE_URL: mock.baseUrl, RATE_LIMIT_PER_MIN: '3' });
  app = createApp(cfg, { log: silent });
  await new Promise((r) => app.listen(0, '127.0.0.1', r));
  base = `http://127.0.0.1:${app.address().port}`;
});
after(async () => { app.close(); await mock.close(); });

const post = (headers = {}) => fetch(`${base}/v1/realtime/session`, { method: 'POST', headers });

test('healthz responde sem autenticação', async () => {
  const r = await fetch(`${base}/healthz`);
  assert.equal(r.status, 200);
});

test('rejeita sem token, com token errado e com esquema errado', async () => {
  assert.equal((await post()).status, 401);
  assert.equal((await post({ Authorization: 'Bearer errado' })).status, 401);
  assert.equal((await post({ Authorization: `Basic ${TOKEN}` })).status, 401);
  assert.equal(mock.state.mintBodies.length, 0, 'nenhuma chamada à OpenAI sem autenticação');
});

test('método e rota inválidos', async () => {
  assert.equal((await fetch(`${base}/v1/realtime/session`)).status, 405);
  assert.equal((await fetch(`${base}/outra`)).status, 404);
});

test('emite credencial temporária sem vazar a chave permanente', async () => {
  const r = await post({ Authorization: `Bearer ${TOKEN}` });
  assert.equal(r.status, 200);
  const text = await r.text();
  const j = JSON.parse(text);
  assert.match(j.clientSecret, /^ek_test_/);
  assert.equal(j.model, 'gpt-realtime-2.1-mini');
  assert.match(j.url, /^ws:\/\/127\.0\.0\.1:\d+\/v1\/realtime\?model=gpt-realtime-2\.1-mini$/);
  assert.ok(!text.includes('sk-test'), 'a chave permanente não pode aparecer na resposta');
  assert.equal(r.headers.get('cache-control'), 'no-store');
  // A chave foi usada apenas servidor → OpenAI
  assert.equal(mock.state.mintAuth.at(-1), 'Bearer sk-test');
});

test('sessão pedida à OpenAI: modelo, pt-BR, push-to-talk, pcm 24 kHz', async () => {
  const s = mock.state.mintBodies.at(-1).session;
  assert.equal(s.type, 'realtime');
  assert.equal(s.model, 'gpt-realtime-2.1-mini');
  assert.match(s.instructions, /português do Brasil/);
  assert.equal(s.audio.input.turn_detection, null);
  assert.deepEqual(s.audio.input.format, { type: 'audio/pcm', rate: 24000 });
  assert.deepEqual(s.audio.output.format, { type: 'audio/pcm', rate: 24000 });
  assert.deepEqual(s.output_modalities, ['audio']);
  assert.equal(mock.state.mintBodies.at(-1).expires_after.seconds, 600);
});

test('limite de requisições por dispositivo (429) e o outro token segue livre', async () => {
  const h = { Authorization: `Bearer ${TOKEN}` };
  // já houve 1 emissão com sucesso acima; mais 2 passam, a 4ª é barrada
  let last;
  for (let i = 0; i < 3; i++) last = await post(h);
  assert.equal(last.status, 429);
  assert.ok(Number(last.headers.get('retry-after')) > 0);
  const other = await post({ Authorization: `Bearer ${'b'.repeat(40)}` });
  assert.equal(other.status, 200);
});

test('erro da OpenAI vira 502/503 sem expor segredos', async () => {
  const bad = createApp(loadConfig({ OPENAI_API_KEY: 'sk-errada', APP_TOKENS: TOKEN, OPENAI_BASE_URL: mock.baseUrl }), { log: silent });
  await new Promise((r) => bad.listen(0, '127.0.0.1', r));
  const r = await fetch(`http://127.0.0.1:${bad.address().port}/v1/realtime/session`, { method: 'POST', headers: { Authorization: `Bearer ${TOKEN}` } });
  const t = await r.text();
  assert.equal(r.status, 502);
  assert.ok(!t.includes('sk-errada'));
  assert.equal(JSON.parse(t).upstreamStatus, 401);
  bad.close();
});

test('configuração inválida é rejeitada', () => {
  assert.throws(() => loadConfig({ OPENAI_API_KEY: 'x' }), /APP_TOKENS/);
  assert.throws(() => loadConfig({ OPENAI_API_KEY: 'x', APP_TOKENS: 'curto' }), /32/);
  assert.throws(() => loadConfig({ APP_TOKENS: TOKEN }), /OPENAI_API_KEY/);
  assert.throws(() => loadConfig({ OPENAI_API_KEY: 'x', APP_TOKENS: TOKEN, SESSION_TTL_SECONDS: '5' }), /SESSION_TTL_SECONDS/);
});
