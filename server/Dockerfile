# Build stage: the Gradle build of the server (the shared protocol module lives outside server/, so build from the repo root:
# docker compose build server uses context "." with this Dockerfile).
FROM eclipse-temurin:17-jdk-jammy AS build
WORKDIR /repo
COPY server server
COPY shared shared
WORKDIR /repo/server
RUN ./gradlew --no-daemon installDist -x test

FROM eclipse-temurin:17-jre-jammy
RUN useradd -r -u 10001 app
COPY --from=build /repo/server/build/install/pricetracker-server /opt/server
USER app
EXPOSE 8080
# /health also asks the database, so a server that lost it is reported unhealthy (and restarted by compose).
HEALTHCHECK --interval=30s --timeout=5s --start-period=40s --retries=3 \
  CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1:8080 && printf 'GET /health HTTP/1.0\\r\\n\\r\\n' >&3 && grep -q ' 200 ' <&3"]
ENTRYPOINT ["/opt/server/bin/pricetracker-server"]
