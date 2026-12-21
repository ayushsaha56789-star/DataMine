# syntax=docker/dockerfile:1
# One image per DataMine service, all from this file:
#   docker build --build-arg SERVICE=auth-service -t datamine/auth-service backend
# compose.yml builds all six. They share the build stage, so Maven runs once.

# ---- build: every module with the Maven wrapper (dependencies are cached between builds)
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
# The wrapper first downloads Maven itself, in one try: retried here, because a busy or rate-limited
# repo.maven.apache.org then fails the whole build (Maven retries the dependency downloads on its own).
RUN --mount=type=cache,target=/root/.m2 \
    for try in 1 2 3 4; do \
      sh ./mvnw -q -v >/dev/null && break; \
      [ "$try" = 4 ] && { echo "Could not download Maven (4 tries)"; exit 1; }; \
      echo "Maven download failed, try $try of 4; retrying in $((try * 15)) s"; sleep $((try * 15)); \
    done \
 && sh ./mvnw -B -ntp -DskipTests package \
 && mkdir -p /out \
 && for s in discovery-server api-gateway auth-service connection-service schema-service migration-service; do \
      cp "$s/target/$s"-*.jar "/out/$s.jar"; \
    done

# ---- run: one service on a JRE, as a non-root user
FROM eclipse-temurin:21-jre
ARG SERVICE
RUN test -n "$SERVICE" || { echo "Build with --build-arg SERVICE=<discovery-server|api-gateway|auth-service|connection-service|schema-service|migration-service>"; exit 1; } \
 && case "$SERVICE" in \
      discovery-server) port=8761 ;; api-gateway) port=8080 ;; auth-service) port=8081 ;; \
      connection-service) port=8082 ;; schema-service) port=8083 ;; migration-service) port=8084 ;; \
      *) echo "Unknown service: $SERVICE"; exit 1 ;; \
    esac \
 && groupadd --system --gid 10001 datamine && useradd --system --gid datamine --home-dir /app datamine \
 && mkdir -p /app/data /app/keys /app/tls /app/archive \
 && chown datamine:datamine /app/data /app/keys /app/tls /app/archive \
 && chmod 700 /app/keys /app/archive && chmod 750 /app/tls \
 && echo "$port" > /app/port
# The group has a fixed number (10001): the UI's nginx joins it (compose.yml, group_add) to read the edge
# certificate's key in /app/tls, the platform-tls volume. The services' and the authority's keys stay the owner's.
COPY --chmod=755 docker/healthcheck.sh /app/healthcheck.sh
COPY --from=build /out/${SERVICE}.jar /app/app.jar
WORKDIR /app
USER datamine
ENV DATAMINE_DATA_DIR=/app/data \
    DATAMINE_TLS_DIR=/app/tls \
    DATAMINE_ARCHIVE_DIR=/app/archive \
    JAVA_OPTS="-XX:MaxRAMPercentage=70 -XX:+UseSerialGC"
HEALTHCHECK --interval=10s --timeout=5s --start-period=120s --retries=6 CMD ["/app/healthcheck.sh"]
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
