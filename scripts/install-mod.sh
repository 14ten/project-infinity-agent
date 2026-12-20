#!/usr/bin/env bash
# Copy the built jar into a CurseForge / Prism instance.
#   ./scripts/install-mod.sh ~/.local/share/CurseForge/Instances/Project Infinity
set -euo pipefail
instance="${1:?usage: install-mod.sh <instance directory>}"
jar="$(ls -1 "$(dirname "$0")/../build/libs"/piagent-*.jar 2>/dev/null | tail -1 || true)"
if [[ -z "$jar" ]]; then
  echo "no jar: run ./gradlew build first" >&2
  exit 1
fi
mkdir -p "$instance/mods"
cp "$jar" "$instance/mods/"
echo "installed $(basename "$jar") -> $instance/mods"
