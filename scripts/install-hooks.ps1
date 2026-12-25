#!/usr/bin/env pwsh
<#
.SYNOPSIS
    Instala o git hook local pre-push para executar o CI local antes de enviar commits.

.DESCRIPTION
    Grava o hook pre-push no diretorio de hooks do repositorio Git atual (compativel
    com clones normais e git worktrees via `git rev-parse --git-path hooks`).
    O hook chama `scripts/ci.ps1` (via pwsh ou powershell.exe) ou `scripts/ci.sh` em POSIX.

.PARAMETER Force
    Sobrescreve um hook pre-push existente que nao seja gerenciado por este instalador.
#>
[CmdletBinding()]
param(
    [switch]$Force
)

$ErrorActionPreference = 'Stop'

$repoRoot = Split-Path -Parent $PSScriptRoot
Push-Location $repoRoot
try {
    $hooksRelOrAbs = (& git rev-parse --git-path hooks 2>&1)
    if ($LASTEXITCODE -ne 0) {
        Write-Error "[install-hooks] Falha ao localizar diretorio de hooks Git: $hooksRelOrAbs"
        exit 1
    }

    $hooksDir = if ([System.IO.Path]::IsPathRooted($hooksRelOrAbs)) {
        $hooksRelOrAbs
    } else {
        Join-Path $repoRoot $hooksRelOrAbs
    }

    if (-not (Test-Path -LiteralPath $hooksDir)) {
        New-Item -ItemType Directory -Path $hooksDir -Force | Out-Null
    }

    $hookPath = Join-Path $hooksDir 'pre-push'
    $marker = '# managed-by: bookconverter-local-ci'

    if ((Test-Path -LiteralPath $hookPath) -and -not $Force) {
        $existing = Get-Content -LiteralPath $hookPath -Raw
        if ($existing -notmatch [regex]::Escape($marker)) {
            Write-Error "[install-hooks] Ja existe um hook pre-push customizado em '$hookPath'. Use -Force para sobrescrever."
            exit 1
        }
    }

    $hookContent = @(
        '#!/usr/bin/env sh'
        $marker
        'set -eu'
        ''
        'REPO_ROOT="$(git rev-parse --show-toplevel)"'
        'echo "[pre-push] Executando CI local do BookConverter Android..."'
        ''
        'if command -v pwsh >/dev/null 2>&1; then'
        '  exec pwsh -NoProfile -ExecutionPolicy Bypass -File "$REPO_ROOT/scripts/ci.ps1"'
        'elif command -v powershell.exe >/dev/null 2>&1; then'
        '  exec powershell.exe -NoProfile -ExecutionPolicy Bypass -File "$REPO_ROOT/scripts/ci.ps1"'
        'elif [ -f "$REPO_ROOT/scripts/ci.sh" ]; then'
        '  exec bash "$REPO_ROOT/scripts/ci.sh"'
        'else'
        '  echo "[pre-push] ERRO: nenhum script de CI local encontrado em $REPO_ROOT/scripts/" >&2'
        '  exit 1'
        'fi'
        ''
    ) -join "`n"

    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($hookPath, $hookContent, $utf8NoBom)

    Write-Host "[install-hooks] Hook pre-push instalado com sucesso em: $hookPath" -ForegroundColor Green
    Write-Host '[install-hooks] Todo `git push` executara `./gradlew spotlessCheck detekt test :app:lintDebug :app:lintRelease assembleDebug :app:assembleRelease -PallowUnsignedRelease=true` localmente.'
    Write-Host '[install-hooks] Em caso de emergencia, use `git push --no-verify`.'
    exit 0
}
finally {
    Pop-Location
}
