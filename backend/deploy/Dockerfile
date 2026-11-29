# syntax=docker/dockerfile:1
# Production image for the Urgent Ring backend (x86_64 / linux/amd64).
# Build context is the backend/ folder:   docker build -f deploy/Dockerfile -t urgentring-api .
# (docker-compose.yml in this folder does that for you: build.context ./app, dockerfile deploy/Dockerfile)

# ---------- build: install deps (incl. better-sqlite3 native addon), compile TypeScript ----------
FROM node:24-bookworm-slim AS build
WORKDIR /app
# Toolchain is only used when no better-sqlite3 prebuilt binary matches this Node/arch;
# it stays in this stage and never reaches the runtime image.
RUN apt-get update \
 && apt-get install -y --no-install-recommends python3 make g++ ca-certificates \
 && rm -rf /var/lib/apt/lists/*
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY tsconfig.json ./
COPY src ./src
RUN npm run build \
 && npm prune --omit=dev --no-audit --no-fund \
 && npm cache clean --force \
 # Fail the build now (not at runtime) if the native addon does not load on this platform.
 && node -e "const D=require('better-sqlite3'); new D(':memory:').prepare('select 1').get(); console.log('better-sqlite3 ok')"

# ---------- runtime ----------
FROM node:24-bookworm-slim
ENV NODE_ENV=production \
    DATA_DIR=/data \
    HOST=0.0.0.0 \
    PORT=8080 \
    ADMIN_HOST=127.0.0.1 \
    ADMIN_PORT=8081 \
    NODE_OPTIONS=--max-old-space-size=192
WORKDIR /app
COPY --from=build --chown=root:root /app/node_modules ./node_modules
COPY --from=build --chown=root:root /app/dist ./dist
COPY package.json ./
# The app runs as the unprivileged "node" user (uid 1000); only /data is writable.
RUN mkdir -p /data && chown node:node /data
USER node
VOLUME ["/data"]
# 8080: public API (proxied by Caddy). The admin API (8081) listens on 127.0.0.1 inside the
# container only and is never published: use `docker compose exec api node dist/cli/pool.js ...`.
EXPOSE 8080
HEALTHCHECK --interval=60s --timeout=5s --start-period=40s --retries=3 \
  CMD node --max-old-space-size=32 -e "fetch('http://127.0.0.1:'+(process.env.PORT||8080)+'/healthz').then(r=>process.exit(r.ok?0:1)).catch(()=>process.exit(1))"
STOPSIGNAL SIGTERM
CMD ["node", "dist/server.js"]
