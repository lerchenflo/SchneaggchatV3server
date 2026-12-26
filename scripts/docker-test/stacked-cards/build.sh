#!/usr/bin/env bash
# build.sh <image:tag>: the committed server plus StackedBlackjackCards.kt, for a local test server. Never for beta or production.
set -euo pipefail
cd "$(git -C "$(dirname "$0")" rev-parse --show-toplevel)"
folder=$(mktemp -d); trap 'rm -rf "$folder"' EXIT
git archive HEAD Dockerfile gradlew gradle build.gradle.kts settings.gradle.kts src | tar -x -C "$folder"
cp scripts/docker-test/stacked-cards/StackedBlackjackCards.kt "$folder/src/main/kotlin/com/lerchenflo/schneaggchatv3server/games/live/blackjack/"
docker build -q -t "$1" "$folder"
