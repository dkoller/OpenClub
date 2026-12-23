#!/usr/bin/env bash
# Rewrites apps/api/gradle/verification-metadata.xml, the SHA-256 checksum of every dependency and plugin file Gradle
# downloads (decision 136). The checksums are of what the mirror serves when the script runs, so read the diff.
# Run it after any change to a dependency, a plugin or a Gradle version, including a Dependabot PR, then read the diff:
# each new or changed checksum should belong to a version the change named. A new Gradle version also needs its
# distributionSha256Sum in gradle/wrapper/gradle-wrapper.properties, from services.gradle.org. It downloads everything into an empty,
# temporary Gradle home: a warm cache skips files that a cold CI runner still fetches, so their checksums would be
# missing. No database is needed: without DB_URL the database tests are skipped, but their dependencies still resolve.
set -euo pipefail
cd "$(dirname "$0")/../apps/api"
home="$(mktemp -d)"
trap 'rm -rf "$home"' EXIT
rm -f gradle/verification-metadata.xml
env -u DB_URL GRADLE_USER_HOME="$home" ./gradlew --no-daemon --no-build-cache --write-verification-metadata sha256 \
  ktlintCheck detekt test installDist resolveDependencies
git diff --stat -- gradle/verification-metadata.xml
