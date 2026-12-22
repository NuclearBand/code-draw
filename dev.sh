#!/usr/bin/env bash
# Runs Gradle on the JDK bundled with the installed Rider (the platform needs Java 25).
#   ./dev.sh build    - plugin zip in build/distributions
#   ./dev.sh test     - tests
#   ./dev.sh verify   - compatibility check against the installed Rider
#   ./dev.sh install-cli - code-draw command in ~/.local/bin, works without the project
#   ./dev.sh <task>   - any other Gradle task
set -euo pipefail
cd "$(dirname "$(readlink -f "$0")")"
RIDER_HOME="${RIDER_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v rider)")")")}"
export JAVA_HOME="${CODE_DRAW_JDK:-$(readlink -f "$RIDER_HOME/jbr")}"
case "${1:-build}" in
  build) shift || true; exec ./gradlew buildPlugin "$@" ;;
  verify) shift; exec ./gradlew verifyPlugin -PriderPath="$RIDER_HOME" "$@" ;;
  install-cli)
    ./gradlew :cli:installDist
    target="$HOME/.local/share/code-draw"
    mkdir -p "$target" "$HOME/.local/bin"
    rm -rf "$target/cli"
    cp -r cli/build/install/code-draw-cli "$target/cli"
    ln -sfn "$target/cli/bin/code-draw" "$HOME/.local/bin/code-draw"
    echo "installed: $HOME/.local/bin/code-draw" ;;
  *) exec ./gradlew "$@" ;;
esac
