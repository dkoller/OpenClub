FROM gradle:9.9.4-jdk21 AS build
WORKDIR /src
# Gradle's downloads (the wrapper distribution, the plugins and every dependency) go into a layer of their own that
# depends only on the build files. A source change reuses it, on the deploy host and from the CI layer cache, instead
# of downloading everything again (repeated downloads ran into Maven Central's 429 limit, 2026-12-16).
ENV GRADLE_USER_HOME=/gradle-home
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
RUN ./gradlew resolveDependencies --no-daemon
COPY . .
RUN ./gradlew installDist --no-daemon
FROM eclipse-temurin:25-jre-alpine
WORKDIR /app
# Take the fixed Alpine packages now rather than waiting for a rebuilt base image (image scan).
RUN apk upgrade --no-cache && apk add --no-cache wget
COPY --from=build /src/build/install/openclub-api/ ./
# The internet-facing process holds the database, OIDC, SMTP and push secrets: it runs without root rights. It
# writes no files (the JVM's temporary files go to /tmp).
RUN adduser -D -H -u 10001 openclub
# The commit behind /api/version; the deploy script passes it (demo-compose.sh). Last, so a new commit reuses every
# layer above.
ARG OPENCLUB_BUILD_ID=""
ENV OPENCLUB_BUILD_ID=$OPENCLUB_BUILD_ID
USER openclub
EXPOSE 8080
CMD ["./bin/openclub-api"]
