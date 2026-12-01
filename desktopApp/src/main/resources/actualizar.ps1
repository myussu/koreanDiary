# Actualiza la app de escritorio de KoreanDiary (lo lanza DesktopUpdater justo antes de cerrar la app).
# Espera a que la app se cierre, reemplaza los archivos del programa por los del ZIP nuevo y la vuelve a
# abrir. Lo viejo se aparta en vez de borrarse hasta que lo nuevo quedo en su lugar: si algo falla, vuelve
# la version anterior. Los datos (%APPDATA%\KoreanDiary) no se tocan, y lo que no sea del programa en la
# carpeta tampoco. Escribe en -Log lo que hizo.
param(
    [Parameter(Mandatory = $true)][int]$AppPid,
    [Parameter(Mandatory = $true)][string]$Zip,
    [Parameter(Mandatory = $true)][string]$Target,
    [Parameter(Mandatory = $true)][string]$Exe,
    [Parameter(Mandatory = $true)][string]$Log,
    [switch]$NoRestart
)
$ErrorActionPreference = 'Stop'

function Write-Log([string]$Text) {
    Add-Content -LiteralPath $Log -Value ('{0:yyyy-MM-dd HH:mm:ss} {1}' -f (Get-Date), $Text) -Encoding UTF8
}

try {
    Write-Log "Esperando a que se cierre la app (proceso $AppPid)."
    try { Wait-Process -Id $AppPid -Timeout 120 -ErrorAction Stop } catch { }

    # El reconocedor de letra (tinta-windows.exe) puede quedar abierto y no deja mover su carpeta.
    $full = [IO.Path]::GetFullPath($Target).TrimEnd('\') + '\'
    Get-Process | Where-Object {
        try { $_.Path -and $_.Path.StartsWith($full, [StringComparison]::OrdinalIgnoreCase) } catch { $false }
    } | Stop-Process -Force -ErrorAction SilentlyContinue
    Start-Sleep -Milliseconds 800

    # Restos de una actualizacion anterior que no se pudieron borrar.
    Get-ChildItem -LiteralPath $Target -Directory -Force |
        Where-Object { $_.Name -like '.nueva-*' -or $_.Name -like '.anterior-*' } |
        Remove-Item -Recurse -Force -ErrorAction SilentlyContinue

    # Se descomprime dentro de la misma carpeta (el mismo disco): mover es instantaneo.
    $stamp = Get-Date -Format 'yyyyMMddHHmmss'
    $staging = Join-Path $Target ".nueva-$stamp"
    $backup = Join-Path $Target ".anterior-$stamp"
    Expand-Archive -LiteralPath $Zip -DestinationPath $staging -Force
    $new = Join-Path $staging 'KoreanDiary'
    if (-not (Test-Path -LiteralPath (Join-Path $new 'KoreanDiary.exe'))) { throw 'El ZIP no trae KoreanDiary\KoreanDiary.exe.' }

    New-Item -ItemType Directory -Path $backup | Out-Null
    $items = @(Get-ChildItem -LiteralPath $new -Force)
    try {
        foreach ($item in $items) {
            $dest = Join-Path $Target $item.Name
            if (Test-Path -LiteralPath $dest) { Move-Item -LiteralPath $dest -Destination $backup }
            Move-Item -LiteralPath $item.FullName -Destination $Target
        }
    } catch {
        Write-Log "No se pudo reemplazar: $($_.Exception.Message) Vuelve la version anterior."
        foreach ($item in $items) {
            $dest = Join-Path $Target $item.Name
            $old = Join-Path $backup $item.Name
            if (Test-Path -LiteralPath $old) {
                if (Test-Path -LiteralPath $dest) { Remove-Item -LiteralPath $dest -Recurse -Force -ErrorAction SilentlyContinue }
                Move-Item -LiteralPath $old -Destination $Target
            }
        }
        throw
    }
    Remove-Item -LiteralPath $backup -Recurse -Force -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $staging -Recurse -Force -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $Zip -Force -ErrorAction SilentlyContinue
    Write-Log 'Actualizada.'
} catch {
    Write-Log "Error: $($_.Exception.Message)"
}
if (-not $NoRestart) { Start-Process -FilePath $Exe -WorkingDirectory (Split-Path -Parent $Exe) }
