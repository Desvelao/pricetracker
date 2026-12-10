# The sync server image. Built from the repo root (docker compose build server, context "."), with synckit's
# checkout passed as the extra build context "synckit" (additional_contexts in docker-compose.yml). The final stage
# starts from synckit-base (JRE, non-root user, /api/health healthcheck, /data/blobs volume): `make image-server`
# builds it from ../synckit first.
FROM eclipse-temurin:17-jdk-jammy AS build
WORKDIR /src/app
COPY server server
COPY --from=synckit . /src/synckit
WORKDIR /src/app/server
# Shown on the web pages (branding); "dev" when not given (docker compose passes APP_VERSION_NAME if set).
ARG APP_VERSION_NAME=dev
RUN --mount=type=cache,target=/root/.gradle \
    APP_VERSION_NAME=$APP_VERSION_NAME SYNCKIT_DIR=/src/synckit ./gradlew --no-daemon --console=plain -Psynckit.android=false installDist -x test

FROM synckit-base
COPY --from=build --chown=app /src/app/server/build/install/pricetracker-server /opt/app
ENV APP_NAME=pricetracker-server
