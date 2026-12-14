FROM gradle:9.9.4-jdk21 AS build
WORKDIR /src
COPY . .
# Gradle's downloads (the wrapper distribution and every dependency) stay in a build cache between builds on the
# same host, so a deploy compiles instead of downloading again.
ENV GRADLE_USER_HOME=/gradle-cache
RUN --mount=type=cache,target=/gradle-cache ./gradlew installDist --no-daemon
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
