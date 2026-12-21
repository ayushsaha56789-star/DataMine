# syntax=docker/dockerfile:1
# The DataMine UI: built with Node.js, served by nginx, which also forwards /api to the API gateway.
#   docker build -t datamine/ui frontend
#   docker run -p 4200:8080 -e DATAMINE_GATEWAY_URL=http://<gateway-host>:8080 datamine/ui
#   HTTPS: -e DATAMINE_TLS=on -v <folder with tls.crt and tls.key>:/etc/datamine/own:ro

# ---- build
FROM node:24-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY . .
RUN npm run build

# ---- serve (nginx as a non-root user, on port 8080: HTTP, or HTTPS with DATAMINE_TLS=on; nginx/datamine.sh)
FROM nginxinc/nginx-unprivileged:stable-alpine
ENV DATAMINE_GATEWAY_URL=http://api-gateway:8080
USER root
RUN mkdir -p /etc/nginx/datamine /etc/datamine/own /etc/datamine/tls && chown 101:101 /etc/nginx/datamine
COPY nginx/default.conf /etc/nginx/conf.d/default.conf
COPY nginx/headers.conf /etc/nginx/datamine/headers.conf
COPY --chmod=755 nginx/datamine.sh /docker-entrypoint.d/15-datamine.sh
USER 101
COPY --from=build /app/dist/datamine-ui/browser /usr/share/nginx/html
EXPOSE 8080
# a plain-HTTP port on 127.0.0.1 only, for this check (the site may be HTTPS)
HEALTHCHECK --interval=10s --timeout=3s --retries=3 CMD wget -q -O /dev/null http://127.0.0.1:8081/health || exit 1
