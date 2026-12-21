import { randomBytes } from 'node:crypto';
// Gera uma credencial própria para o app (coloque em APP_TOKENS no servidor e no app).
console.log(randomBytes(32).toString('base64url'));
