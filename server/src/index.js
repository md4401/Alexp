import { loadConfig } from './config.js';
import { createApp } from './app.js';

let cfg;
try {
  cfg = loadConfig();
} catch (e) {
  console.error(`Configuração inválida: ${e.message}`);
  process.exit(1);
}
const server = createApp(cfg);
server.requestTimeout = 15_000;
server.headersTimeout = 10_000;
server.listen(cfg.port, '0.0.0.0', () => {
  console.log(`Jarvis server em :${cfg.port} (modelo ${cfg.model})`);
});
for (const sig of ['SIGINT', 'SIGTERM']) {
  process.on(sig, () => server.close(() => process.exit(0)));
}
