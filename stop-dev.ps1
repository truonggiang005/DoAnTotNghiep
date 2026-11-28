$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$pidFile = Join-Path $Root ".face.pid"
if (Test-Path $pidFile) {
    $facePid = Get-Content $pidFile -ErrorAction SilentlyContinue
    if ($facePid) {
        Stop-Process -Id $facePid -Force -ErrorAction SilentlyContinue
        Write-Host "Da dung Python FastAPI (PID $facePid)." -ForegroundColor Green
    }
    Remove-Item $pidFile -Force -ErrorAction SilentlyContinue
}
docker compose stop postgres | Out-Null
Write-Host "Da dung container PostgreSQL." -ForegroundColor Green
