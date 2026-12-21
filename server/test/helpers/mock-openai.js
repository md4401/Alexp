// Mock fiel ao protocolo da Realtime API (GA): client_secrets + WebSocket.
// Usado apenas em testes/simulação — não fala com a OpenAI.
import http from 'node:http';
import { WebSocketServer } from 'ws';

export async function startMockOpenAI({ apiKey = 'sk-test', failMint = 0 } = {}) {
  const state = { mintBodies: [], mintAuth: [], sessions: [], mintFailuresLeft: failMint };
  const server = http.createServer((req, res) => {
    if (req.method === 'POST' && req.url === '/v1/realtime/client_secrets') {
      let body = '';
      req.on('data', (c) => (body += c));
      req.on('end', () => {
        state.mintAuth.push(req.headers.authorization);
        if (req.headers.authorization !== `Bearer ${apiKey}`) {
          res.writeHead(401, { 'Content-Type': 'application/json' });
          return res.end(JSON.stringify({ error: { message: 'Incorrect API key provided', code: 'invalid_api_key' } }));
        }
        if (state.mintFailuresLeft > 0) {
          state.mintFailuresLeft--;
          res.writeHead(429, { 'Content-Type': 'application/json' });
          return res.end(JSON.stringify({ error: { message: 'Rate limit' } }));
        }
        state.mintBodies.push(JSON.parse(body));
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ value: `ek_test_${state.mintBodies.length}`, expires_at: Math.floor(Date.now() / 1000) + 600, session: {} }));
      });
      return;
    }
    res.writeHead(404).end();
  });
  const wss = new WebSocketServer({ noServer: true });
  server.on('upgrade', (req, socket, head) => {
    const ok = req.url.startsWith('/v1/realtime?model=') && /^Bearer ek_test_/.test(req.headers.authorization ?? '');
    if (!ok) { socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n'); return socket.destroy(); }
    wss.handleUpgrade(req, socket, head, (ws) => onConnection(ws, req));
  });

  function onConnection(ws, req) {
    const sess = { url: req.url, appended: 0, commits: 0, turns: [], items: 0, events: [] };
    state.sessions.push(sess);
    const send = (o) => ws.send(JSON.stringify(o));
    send({ type: 'session.created', session: { type: 'realtime' } });
    let pendingBytes = 0;
    ws.on('message', (raw) => {
      const ev = JSON.parse(raw.toString());
      sess.events.push(ev.type);
      switch (ev.type) {
        case 'input_audio_buffer.append':
          pendingBytes += Buffer.from(ev.audio, 'base64').length;
          sess.appended += 1;
          break;
        case 'input_audio_buffer.commit':
          // A API real recusa < 100 ms de áudio (24 kHz, 16 bit = 4800 bytes)
          if (pendingBytes < 4800) {
            send({ type: 'error', error: { code: 'input_audio_buffer_commit_empty', message: 'buffer too small' } });
          } else {
            sess.commits++; sess.items++;
            send({ type: 'input_audio_buffer.committed', item_id: `item_${sess.items}` });
            send({ type: 'conversation.item.added', item: { id: `item_${sess.items}`, role: 'user' } });
          }
          sess.turns.push(pendingBytes);
          pendingBytes = 0;
          break;
        case 'response.create': {
          const n = sess.commits; // quantos turnos o modelo "vê" (contexto)
          send({ type: 'response.created', response: { id: `resp_${n}` } });
          for (let i = 0; i < 3; i++) {
            send({ type: 'response.output_audio.delta', response_id: `resp_${n}`, delta: Buffer.alloc(4800, i + 1).toString('base64') });
          }
          const text = `Contexto com ${n} pergunta(s).`;
          send({ type: 'response.output_audio_transcript.done', transcript: text });
          sess.items++;
          send({ type: 'response.done', response: { id: `resp_${n}`, status: 'completed', output: [{ content: [{ transcript: text }] }] } });
          break;
        }
        default: break;
      }
    });
  }

  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const port = server.address().port;
  return {
    state, port, baseUrl: `http://127.0.0.1:${port}`,
    close: () => new Promise((r) => { wss.clients.forEach((c) => c.terminate()); server.close(r); }),
  };
}
