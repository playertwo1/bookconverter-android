#!/usr/bin/env bash
set -euo pipefail

# CI 100% local do BookConverter Android (spotlessCheck + detekt + testes JVM + :app:lintDebug + :app:lintRelease + assembleDebug + :app:assembleRelease sem assinatura).
# Nao exige GitHub Actions, chaves de provedores de IA ou keystore de release.
# Defina CI_KEEP_PROVIDER_KEYS=1 para manter OPENAI_API_KEY/ANTHROPIC_API_KEY/GEMINI_API_KEY.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
GRADLEW="$REPO_ROOT/gradlew"

if [ ! -f "$GRADLEW" ]; then
  echo "[ci] ERRO: Gradle Wrapper nao encontrado em: $GRADLEW" >&2
  exit 1
fi

cd "$REPO_ROOT"

if [ -z "${ANDROID_HOME:-}" ] && [ -z "${ANDROID_SDK_ROOT:-}" ]; then
  if [ ! -f "$REPO_ROOT/local.properties" ] || ! grep -Eq '^[[:space:]]*sdk\.dir[[:space:]]*=' "$REPO_ROOT/local.properties"; then
    for candidate in "$HOME/Android/Sdk" "$HOME/Library/Android/sdk"; do
      if [ -d "$candidate" ]; then
        export ANDROID_HOME="$candidate"
        export ANDROID_SDK_ROOT="$candidate"
        break
      fi
    done
  fi
fi

echo "============================================================"
echo "[ci] BookConverter Android - CI Local (spotlessCheck + detekt + test + :app:lintDebug + :app:lintRelease + assembleDebug + :app:assembleRelease)"
echo "============================================================"
echo "[ci] Repositorio: $REPO_ROOT"
if [ -n "${ANDROID_HOME:-}" ]; then
  echo "[ci] Android SDK: $ANDROID_HOME"
elif [ -n "${ANDROID_SDK_ROOT:-}" ]; then
  echo "[ci] Android SDK: $ANDROID_SDK_ROOT"
else
  echo "[ci] Android SDK: usando configuracao existente (local.properties ou ambiente)"
fi

if [ "${CI_KEEP_PROVIDER_KEYS:-0}" != "1" ]; then
  unset OPENAI_API_KEY ANTHROPIC_API_KEY GEMINI_API_KEY
  echo "[ci] Chaves de provedor: desativadas no CI local (ProviderSpikeTest sera pulado)"
else
  echo "[ci] Chaves de provedor: mantidas conforme CI_KEEP_PROVIDER_KEYS=1"
fi

unset KEYSTORE_PATH KEYSTORE_PASSWORD KEY_ALIAS KEY_PASSWORD

START_TS="$(date +%s)"
echo "[ci] Executando: ./gradlew spotlessCheck detekt test :app:lintDebug :app:lintRelease assembleDebug :app:assembleRelease -PallowUnsignedRelease=true --stacktrace $*"
echo ""

set +e
"$GRADLEW" spotlessCheck detekt test :app:lintDebug :app:lintRelease assembleDebug :app:assembleRelease -PallowUnsignedRelease=true --stacktrace "$@"
EXIT_CODE=$?
set -e

END_TS="$(date +%s)"
ELAPSED="$((END_TS - START_TS))"

if [ "$EXIT_CODE" -ne 0 ]; then
  echo ""
  echo "[ci] FALHOU (exit code $EXIT_CODE) em ${ELAPSED}s." >&2
  exit "$EXIT_CODE"
fi

DEBUG_APK_PATH="$REPO_ROOT/app/build/outputs/apk/debug/app-debug.apk"
if [ ! -f "$DEBUG_APK_PATH" ]; then
  echo ""
  echo "[ci] FALHOU: APK debug esperado nao foi encontrado em $DEBUG_APK_PATH" >&2
  exit 1
fi

RELEASE_APK_PATH="$REPO_ROOT/app/build/outputs/apk/release/app-release-unsigned.apk"
if [ ! -f "$RELEASE_APK_PATH" ]; then
  echo ""
  echo "[ci] FALHOU: APK release sem assinatura esperado nao foi encontrado em $RELEASE_APK_PATH" >&2
  exit 1
fi

echo ""
echo "============================================================"
echo "[ci] SUCESSO em ${ELAPSED}s"
echo "[ci] APK debug gerado: $DEBUG_APK_PATH"
echo "[ci] APK release (sem assinatura) gerado: $RELEASE_APK_PATH"
echo "============================================================"
exit 0
