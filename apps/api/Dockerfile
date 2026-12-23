FROM gradle:9.9.4-jdk21 AS build
WORKDIR /src
# Gradle's downloads (the wrapper distribution, the plugins and every dependency) go into a layer of their own that
# depends only on the build files. A source change reuses it, on the deploy host and from the CI layer cache, instead
# of downloading everything again (repeated downloads ran into Maven Central's 429 limit, 2026-12-16). The files come
# from a copy of Maven Central and are checked against gradle/verification-metadata.xml (decision 136).
ENV GRADLE_USER_HOME=/gradle-home
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
# A download can still fail on the network: wait and try again, up to four times.
RUN for attempt in 1 2 3 4; do ./gradlew resolveDependencies --no-daemon && exit 0; sleep $((attempt * 30)); done; exit 1
COPY . .
RUN ./gradlew installDist --no-daemon
FROM eclipse-temurin:25-jre-alpine AS runtime
WORKDIR /app
# The commit behind /api/version; the deploy script passes it (demo-compose.sh). Declared before the package upgrade,
# so each deploy takes the fixed Alpine packages again instead of reusing a cached, older layer (image scan).
ARG OPENCLUB_BUILD_ID=""
RUN apk upgrade --no-cache && apk add --no-cache wget
COPY --from=build /src/build/install/openclub-api/ ./
# The internet-facing process holds the database, OIDC, SMTP and push secrets: it runs without root rights. It
# writes no files (the JVM's temporary files go to /tmp).
RUN adduser -D -H -u 10001 openclub
ENV OPENCLUB_BUILD_ID=$OPENCLUB_BUILD_ID
USER openclub
EXPOSE 8080
CMD ["./bin/openclub-api"]
