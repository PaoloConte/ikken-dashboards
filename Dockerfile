# syntax=docker/dockerfile:1
#
# Ikken image. Two ways to get the jar into the same runtime stage:
#   docker build -t ikken:0.3.66 .                        builds from source inside Docker (only Docker is needed)
#   docker build -t ikken:0.3.66 --build-arg JAR=prebuilt .   uses server/build/libs/server-all.jar
#                                                        (run ./gradlew :server:buildFatJar first; what CI does)
# BuildKit builds only the stages the chosen path needs.
ARG JAR=source

FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY . .
# No tests here: they need Docker and Chrome. The cache mount keeps Gradle, Kotlin/JS Node and the npm packages
# between builds on the same machine.
RUN --mount=type=cache,target=/root/.gradle ./gradlew --no-daemon :server:buildFatJar

FROM scratch AS jar-source
COPY --from=build /src/server/build/libs/server-all.jar /ikken.jar

FROM scratch AS jar-prebuilt
COPY server/build/libs/server-all.jar /ikken.jar

FROM jar-${JAR} AS jar

FROM eclipse-temurin:25-jre-alpine
ARG VERSION=0.3.66
LABEL org.opencontainers.image.title="Ikken" \
      org.opencontainers.image.description="Self-hosted, AI-first dashboards for ClickHouse and PostgreSQL" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.licenses="MIT"
# Alpine (musl): sqlite-jdbc ships and picks its own Linux-Musl native library. The base image has no uid 1000, so it
# is created here. A new named volume mounted on /data takes this ownership; a bind-mounted host directory must be
# writable by uid 1000.
RUN addgroup -g 1000 ikken && adduser -D -H -u 1000 -G ikken ikken && mkdir /data && chown 1000:1000 /data
WORKDIR /app
COPY --from=jar /ikken.jar /app/ikken.jar
ENV IKKEN_PORT=8080 \
    IKKEN_DATA_DIR=/data \
    JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
EXPOSE 8080
VOLUME /data
USER 1000:1000
# GET /api/setup answers 200 before and after the first-run setup; /api/info answers 503 until setup is done.
# Alpine's BusyBox wget is in the base image (no package added); it exits non-zero on a refused connection and on any
# answer that is not 2xx.
HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
    CMD ["sh", "-c", "wget -q -T 4 -O /dev/null http://127.0.0.1:$IKKEN_PORT/api/setup"]
# exec: java is PID 1 and receives SIGTERM. --enable-native-access: sqlite-jdbc loads a native library. The arguments of
# `docker run` go on to the server ("$@"), for its commands: `docker compose run --rm ikken import-sqlite`.
ENTRYPOINT ["sh", "-c", "exec java --enable-native-access=ALL-UNNAMED $JAVA_OPTS -jar /app/ikken.jar \"$@\"", "ikken"]
