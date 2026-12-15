# syntax=docker/dockerfile:1
# The DataMine UI: built with Node.js, served by nginx, which also forwards /api to the API gateway.
#   docker build -t datamine/ui frontend
#   docker run -p 4200:8080 -e DATAMINE_GATEWAY_URL=http://<gateway-host>:8080 datamine/ui

# ---- build
FROM node:24-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY . .
RUN npm run build

# ---- serve (nginx as a non-root user, on port 8080)
FROM nginxinc/nginx-unprivileged:stable-alpine
ENV DATAMINE_GATEWAY_URL=http://api-gateway:8080
COPY nginx.conf.template /etc/nginx/templates/default.conf.template
COPY --from=build /app/dist/datamine-ui/browser /usr/share/nginx/html
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=3s --retries=3 CMD wget -q -O /dev/null http://127.0.0.1:8080/ || exit 1
