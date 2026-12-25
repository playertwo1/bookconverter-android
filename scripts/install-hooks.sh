#!/usr/bin/env bash
set -euo pipefail

# Instala o git hook local pre-push para executar o CI local antes de enviar commits.
# Compativel com clones normais e git worktrees via `git rev-parse --git-path hooks`.
# Use --force para sobrescrever um hook pre-push existente nao gerenciado por este script.

FORCE=0
if [ "${1:-}" = "--force" ] || [ "${1:-}" = "-f" ]; then
  FORCE=1
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

cd "$REPO_ROOT"

HOOKS_RAW="$(git rev-parse --git-path hooks)"
if [[ "$HOOKS_RAW" = /* ]]; then
  HOOKS_DIR="$HOOKS_RAW"
else
  HOOKS_DIR="$REPO_ROOT/$HOOKS_RAW"
fi

mkdir -p "$HOOKS_DIR"

HOOK_PATH="$HOOKS_DIR/pre-push"
MARKER="# managed-by: bookconverter-local-ci"

if [ -f "$HOOK_PATH" ] && [ "$FORCE" -ne 1 ]; then
  if ! grep -Fq "$MARKER" "$HOOK_PATH"; then
    echo "[install-hooks] ERRO: Ja existe um hook pre-push customizado em '$HOOK_PATH'. Use --force para sobrescrever." >&2
    exit 1
  fi
fi

cat > "$HOOK_PATH" <<'EOF'
#!/usr/bin/env sh
# managed-by: bookconverter-local-ci
set -eu

REPO_ROOT="$(git rev-parse --show-toplevel)"
echo "[pre-push] Executando CI local do BookConverter Android..."

if [ -f "$REPO_ROOT/scripts/ci.sh" ]; then
  exec bash "$REPO_ROOT/scripts/ci.sh"
elif command -v pwsh >/dev/null 2>&1; then
  exec pwsh -NoProfile -ExecutionPolicy Bypass -File "$REPO_ROOT/scripts/ci.ps1"
else
  echo "[pre-push] ERRO: nenhum script de CI local encontrado em $REPO_ROOT/scripts/" >&2
  exit 1
fi
EOF

chmod +x "$HOOK_PATH"

echo "[install-hooks] Hook pre-push instalado com sucesso em: $HOOK_PATH"
echo '[install-hooks] Todo `git push` executara `./gradlew spotlessCheck detekt test :app:lintDebug :app:lintRelease assembleDebug :app:assembleRelease -PallowUnsignedRelease=true` localmente.'
echo '[install-hooks] Em caso de emergencia, use `git push --no-verify`.'
