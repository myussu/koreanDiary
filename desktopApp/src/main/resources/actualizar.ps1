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
    [switch]$NoRestart,
    [int]$WaitTimeoutSec = 120
)
$ErrorActionPreference = 'Stop'

function Write-Log([string]$Text) {
    # Colapsar saltos de linea para que DesktopUpdater.lastResult() siempre lea el mensaje completo en una linea.
    $oneLine = ($Text -replace '[\r\n]+', ' ').Trim()
    Add-Content -LiteralPath $Log -Value ('{0:yyyy-MM-dd HH:mm:ss} {1}' -f (Get-Date), $oneLine) -Encoding UTF8
}

$staging = $null
try {
    Write-Log "Esperando a que se cierre la app (proceso $AppPid)."
    $stillRunning = $false
    try {
        Wait-Process -Id $AppPid -Timeout $WaitTimeoutSec -ErrorAction Stop
    } catch {
        # Distinguir «ya termino» de «vencio el timeout»: nunca matar a la fuerza un proceso que puede estar guardando SQLite.
        if (Get-Process -Id $AppPid -ErrorAction SilentlyContinue) {
            $stillRunning = $true
        }
    }
    if ($stillRunning) {
        throw "La app (proceso $AppPid) no se cerro a tiempo; no se tocaron archivos."
    }
    Start-Sleep -Milliseconds 500

    # Restos de una actualizacion anterior que no se pudieron borrar.
    Get-ChildItem -LiteralPath $Target -Directory -Force |
        Where-Object { $_.Name -like '.nueva-*' -or $_.Name -like '.anterior-*' } |
        Remove-Item -Recurse -Force -ErrorAction SilentlyContinue

    # Se descomprime dentro de la misma carpeta (el mismo disco): mover es instantaneo.
    # Usamos [IO.Compression.ZipFile] en lugar de Expand-Archive/New-Item -Path para tolerar '[' y ']' en la ruta
    # y verificar prefijo canonico (sin ZipSlip) y tope de tamano.
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $stamp = Get-Date -Format 'yyyyMMddHHmmss'
    $staging = Join-Path $Target ".nueva-$stamp"
    $backup = Join-Path $Target ".anterior-$stamp"
    [IO.Directory]::CreateDirectory($staging) | Out-Null
    $stagingFull = [IO.Path]::GetFullPath($staging).TrimEnd('\') + '\'
    $maxBytes = [long]1024 * 1024 * 1024
    $extractedBytes = [long]0
    $archive = [IO.Compression.ZipFile]::OpenRead($Zip)
    try {
        foreach ($entry in $archive.Entries) {
            $rel = $entry.FullName -replace '/', '\'
            $destPath = [IO.Path]::GetFullPath((Join-Path $staging $rel))
            if (-not $destPath.StartsWith($stagingFull, [StringComparison]::OrdinalIgnoreCase)) {
                throw "El ZIP trae una ruta fuera de la carpeta de destino: $($entry.FullName)"
            }
            if ($entry.FullName.EndsWith('/') -or $entry.FullName.EndsWith('\')) {
                [IO.Directory]::CreateDirectory($destPath) | Out-Null
                continue
            }
            [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($destPath)) | Out-Null
            $inStream = $entry.Open()
            try {
                $outStream = [IO.File]::Create($destPath)
                try {
                    $buf = New-Object byte[] 65536
                    while (($n = $inStream.Read($buf, 0, $buf.Length)) -gt 0) {
                        $extractedBytes += $n
                        if ($extractedBytes -gt $maxBytes) { throw 'El ZIP descomprimido supera el tamano permitido.' }
                        $outStream.Write($buf, 0, $n)
                    }
                } finally { $outStream.Dispose() }
            } finally { $inStream.Dispose() }
        }
    } finally { $archive.Dispose() }

    $new = Join-Path $staging 'KoreanDiary'
    if (-not (Test-Path -LiteralPath (Join-Path $new 'KoreanDiary.exe'))) { throw 'El ZIP no trae KoreanDiary\KoreanDiary.exe.' }

    [IO.Directory]::CreateDirectory($backup) | Out-Null
    $items = @(Get-ChildItem -LiteralPath $new -Force)
    $placed = New-Object System.Collections.Generic.List[string]
    try {
        foreach ($item in $items) {
            $dest = Join-Path $Target $item.Name
            if (Test-Path -LiteralPath $dest) { Move-Item -LiteralPath $dest -Destination $backup }
            Move-Item -LiteralPath $item.FullName -Destination $Target
            $placed.Add($item.Name)
        }
    } catch {
        Write-Log "No se pudo reemplazar: $($_.Exception.Message) Vuelve la version anterior."
        # Cada paso del rollback va aislado en su propio try/catch: un archivo bloqueado no debe cortar el bucle
        # y dejar KoreanDiary.exe o runtime atrapados en .anterior-*.
        foreach ($name in $placed) {
            $dest = Join-Path $Target $name
            $old = Join-Path $backup $name
            if (-not (Test-Path -LiteralPath $old) -and (Test-Path -LiteralPath $dest)) {
                try { Remove-Item -LiteralPath $dest -Recurse -Force -ErrorAction Stop } catch {
                    Write-Log "Aviso al limpiar nuevo '$name': $($_.Exception.Message)"
                }
            }
        }
        foreach ($item in $items) {
            $dest = Join-Path $Target $item.Name
            $old = Join-Path $backup $item.Name
            if (Test-Path -LiteralPath $old) {
                try {
                    if (Test-Path -LiteralPath $dest) {
                        try {
                            Remove-Item -LiteralPath $dest -Recurse -Force -ErrorAction Stop
                        } catch {
                            # Si Defender u otro proceso bloquea el archivo nuevo, lo apartamos para poder restaurar el anterior.
                            Move-Item -LiteralPath $dest -Destination "$dest.bloqueado-$stamp" -Force -ErrorAction Stop
                        }
                    }
                    Move-Item -LiteralPath $old -Destination $Target -ErrorAction Stop
                } catch {
                    Write-Log "Aviso al restaurar '$($item.Name)': $($_.Exception.Message)"
                }
            }
        }
        throw
    }
    Remove-Item -LiteralPath $backup -Recurse -Force -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $Zip -Force -ErrorAction SilentlyContinue
    Write-Log 'Actualizada.'
} catch {
    Write-Log "Error: $($_.Exception.Message)"
} finally {
    if ($staging -and (Test-Path -LiteralPath $staging)) {
        Remove-Item -LiteralPath $staging -Recurse -Force -ErrorAction SilentlyContinue
    }
}
if (-not $NoRestart) { Start-Process -FilePath $Exe -WorkingDirectory (Split-Path -Parent $Exe) }
