# Jarvis — assistente de voz (ESP32-S3 + Android + fone Bluetooth)

Fluxo: você **segura o botão BOOT** do ESP32-S3 → o ESP avisa o celular por **BLE** → o app Android grava o **microfone do fone Bluetooth** → ao **soltar**, envia o áudio à **OpenAI Realtime** (`gpt-realtime-2.1-mini`) → a resposta em português do Brasil toca **no mesmo fone**. A conversa mantém contexto entre perguntas.

```
ESP32-S3 (BOOT) --BLE GATT--> App Android --áudio--> fone BT
                                   |  WebSocket + credencial temporária
                                   v
                              OpenAI Realtime  <--(cria credencial)-- Servidor Node (guarda OPENAI_API_KEY)
```

Pastas: `firmware/` (ESP-IDF 5.4) · `android/` (app Kotlin) · `server/` (Node + Dockerfile) · `tools/windows/` · `dist/` (APK) · `firmware/prebuilt/` (binário pronto).

## O que você precisa
ESP32-S3 N16R8, celular Android 9+ com Bluetooth LE, fone Bluetooth com microfone, chave da OpenAI. **Não precisa** de microfone/alto-falante ligados ao ESP: a placa só envia o botão.

## 1. Servidor (na nuvem)
O celular precisa alcançar o servidor com o PC desligado, então ele fica hospedado (Render, Fly.io, Railway, Cloud Run… qualquer um que rode Docker; **não precisa de WebSocket** no servidor).

```bash
cd server && npm run gen:token      # gere 1 credencial para o app
docker build -t jarvis-server .
docker run -p 8080:8080 -e OPENAI_API_KEY=sk-... -e APP_TOKENS=<token> jarvis-server
```
Na hospedagem, defina as variáveis `OPENAI_API_KEY` e `APP_TOKENS` no painel (nunca no repositório). Opcionais: `OPENAI_REALTIME_MODEL`, `OPENAI_VOICE`, `SESSION_TTL_SECONDS`, `RATE_LIMIT_PER_MIN` (veja `server/.env.example`). Teste: `GET /healthz` → `{"ok":true}`.
Verifique sua chave e o modelo: `OPENAI_API_KEY=sk-... npm run check:openai` (deve imprimir `OK`).

## 2. Gravar o ESP (no PC Windows)
Opção rápida, sem ESP-IDF:
```powershell
pip install esptool
powershell -ExecutionPolicy Bypass -File tools\windows\detect-esp32.ps1   # acha a COM e confirma ESP32-S3 / 16 MB / PSRAM 8 MB
powershell -ExecutionPolicy Bypass -File tools\windows\flash.ps1 -Port COM5
```
Se não entrar em modo de gravação: segure **BOOT**, toque **RESET**, solte BOOT. Compilar você mesmo: instale o ESP-IDF 5.4, depois `cd firmware; idf.py set-target esp32s3; idf.py -p COM5 flash monitor`.
Não há Wi-Fi nem ligações extras: o ESP só liga e anuncia "Jarvis" por BLE sozinho ao receber energia.

## 3. Instalar o app
Ative "instalar apps desconhecidos" e instale `dist/jarvis-debug.apk` (ou `adb install dist/jarvis-debug.apk`). Para compilar: `cd android && ./gradlew assembleDebug` (JDK 17+, Android SDK 35).

## 4. Testes em ordem (app aberto)
1. **Parear o fone** nas configurações do Android e conectá-lo.
2. No app, conceda as permissões (microfone, Bluetooth). Toque **"Servidor e credencial…"** e informe a URL https e o token.
3. **Passo 1** escolhe/ativa o fone. O app mostra: fone escolhido, rota de chamada, **entrada (mic) e saída em uso**. Se aparecer "⚠ NÃO está no fone", o áudio está no celular.
4. **2a** toca um tom no fone; **2b** grava 4 s e toca de volta (informa se captou voz).
5. **Passo 3 — Ativar Jarvis**: conecta ao ESP e à OpenAI. Teste primeiro com o botão da tela ("Segurar para falar"), depois com o **BOOT**.
6. **Teste final**: ESP no carregador USB, PC desligado, app aberto. Segure BOOT: "Qual a capital da França?" → solte → ouça no fone. Segure de novo: "E quantos habitantes ela tem?" (depende da 1ª).

## Limites e comportamento
- Gravação: mínimo 300 ms, máximo 30 s por pergunta. Se o BLE cair com BOOT pressionado, a pergunta é encerrada e enviada.
- O ESP envia batimento a cada 2 s; sem sinal por 7 s o app reconecta sozinho. Pressionar BOOT durante a resposta interrompe e inicia nova pergunta.
- Se a conexão com a OpenAI cair, o app reconecta, mas **a nova conversa perde o contexto** (avisado no log).
- Microfone de fone Bluetooth usa o perfil de chamada: o áudio fica com qualidade de ligação enquanto o Jarvis está ativo.
- Mantenha o app aberto e a tela ligada (ele impede o apagamento). Sem serviço em segundo plano nesta versão.

## Segurança
`OPENAI_API_KEY` só existe no servidor. O app guarda apenas a credencial própria (`APP_TOKENS`), e recebe da OpenAI uma credencial **temporária** (10 min) por conversa. O servidor limita 10 pedidos/min por dispositivo. O app exige https (http só em rede local). O BLE do botão não tem pareamento: qualquer celular próximo poderia conectar-se ao ESP enquanto o seu não estiver conectado.

## Testes automatizados
`cd server && npm test` · `cd firmware/test && gcc -I../main host_test.c ../main/jarvis_proto.c -o t && ./t` · `cd android && ./gradlew testDebugUnitTest lintDebug`.

## Solução de problemas
- *Não acha o ESP*: Bluetooth ligado? Permissão "dispositivos próximos"? Reinicie o ESP (logs: `idf.py monitor`, deve mostrar "anunciando como Jarvis").
- *Sem fone na lista*: o fone precisa estar **conectado** ao celular. Alguns fones só expõem microfone em modo de chamada.
- *Erro 401 do servidor*: token do app diferente de `APP_TOKENS`. *502*: chave/modelo da OpenAI (veja `check:openai`).

## Deploy pronto (escolha um)
- **Render:** `render.yaml` na raiz (Blueprint). Defina `OPENAI_API_KEY` e `APP_TOKENS` no painel.
- **Fly.io:** `server/fly.toml` (comandos no próprio arquivo).
- **Qualquer Docker:** `server/Dockerfile`, porta `$PORT` (padrão 8080), `GET /healthz`.
Depois do deploy: `curl https://SEU-HOST/healthz`, rode `npm run check:openai` e coloque a URL https e o token no app.
