FROM node:22-alpine
ENV NODE_ENV=production
WORKDIR /app
COPY package.json ./
# sem dependências de runtime (ws é só de teste)
COPY src ./src
USER node
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=3s CMD wget -qO- http://127.0.0.1:${PORT:-8080}/healthz || exit 1
CMD ["node", "src/index.js"]
