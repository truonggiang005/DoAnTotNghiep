$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $Root

Write-Host "=== KHOI DONG HE THONG QUAN LY KY THI (1 LENH) ===" -ForegroundColor Cyan

# 1. Kiem tra & bat Docker Desktop + PostgreSQL
$dockerReady = $false
try {
    docker info *> $null
    if ($LASTEXITCODE -eq 0) { $dockerReady = $true }
} catch {}

if (-not $dockerReady) {
    $dockerExe = "$env:LOCALAPPDATA\Programs\DockerDesktop\Docker Desktop.exe"
    if (-not (Test-Path $dockerExe)) {
        $dockerExe = "C:\Program Files\Docker\Docker\Docker Desktop.exe"
    }
    if (Test-Path $dockerExe) {
        Write-Host "[1/4] Dang bat Docker Desktop..." -ForegroundColor Yellow
        Start-Process $dockerExe
        for ($i = 0; $i -lt 45; $i++) {
            Start-Sleep -Seconds 2
            docker info *> $null
            if ($LASTEXITCODE -eq 0) { $dockerReady = $true; break }
        }
    }
}
if (-not $dockerReady) {
    Write-Error "Docker Desktop chua san sang. Hay mo Docker Desktop va chay lai .\start-dev.ps1."
}

Write-Host "[1/4] Dang khoi dong PostgreSQL (docker compose up -d postgres)..." -ForegroundColor Green
docker compose up -d postgres

# 2. Xac dinh IP LAN Wi-Fi truoc de gan vao SAN chung chi HTTPS (giup iPhone tin cay)
$lanIp = (Get-NetIPAddress -AddressFamily IPv4 |
    Where-Object { $_.IPAddress -notlike "127.*" -and $_.IPAddress -notlike "169.254.*" -and $_.InterfaceAlias -notlike "*vEthernet*" -and $_.PrefixOrigin -in @("Dhcp", "Manual") } |
    Select-Object -First 1 -ExpandProperty IPAddress)

$keystorePath = Join-Path $Root "web\src\main\resources\keystore.p12"
$cerPath = Join-Path $Root "web\src\main\resources\exam-dev.cer"
$prevPref = $ErrorActionPreference
$ErrorActionPreference = "Continue"
$needCertGen = -not ((Test-Path $keystorePath) -and (Test-Path $cerPath))
if (-not $needCertGen) {
    $certInfo = (keytool -list -v -keystore $keystorePath -storepass examdevpass 2>&1) -join "`n"
    if ($certInfo -notmatch "exam-root-ca" -or $certInfo -notmatch "serverAuth") {
        $needCertGen = $true
    } elseif ($lanIp -and ($certInfo -notmatch [regex]::Escape($lanIp))) {
        $needCertGen = $true
    }
}

if ($needCertGen) {
    $cnVal = if ($lanIp) { $lanIp } else { "localhost" }
    $sanExt = if ($lanIp) { "SAN=DNS:localhost,IP:127.0.0.1,IP:$lanIp" } else { "SAN=DNS:localhost,IP:127.0.0.1" }
    Write-Host "[2/4] Dang tao Root CA + chung chi HTTPS chuan iOS ($sanExt)..." -ForegroundColor Green
    Remove-Item -Force -ErrorAction SilentlyContinue $keystorePath, $cerPath
    $caStore = Join-Path $env:TEMP "exam-root-ca.p12"
    $csrFile = Join-Path $env:TEMP "exam-dev.csr"
    $leafFile = Join-Path $env:TEMP "exam-dev-leaf.cer"
    Remove-Item -Force -ErrorAction SilentlyContinue $caStore, $csrFile, $leafFile

    keytool -genkeypair -alias exam-root-ca -keyalg RSA -keysize 2048 `
        -storetype PKCS12 -keystore $caStore -validity 3650 -storepass examdevpass `
        -dname "CN=ExamFace Dev Root CA,OU=ExamSystem,O=DoAn,L=Hanoi,C=VN" `
        -ext "BC:critical=ca:true" -ext "KU:critical=keyCertSign,cRLSign" -noprompt
    keytool -exportcert -alias exam-root-ca -keystore $caStore -storepass examdevpass -file $cerPath -noprompt

    keytool -genkeypair -alias exam-dev -keyalg RSA -keysize 2048 `
        -storetype PKCS12 -keystore $keystorePath -validity 365 -storepass examdevpass `
        -dname "CN=$cnVal,OU=ExamSystem,O=DoAn,L=Hanoi,C=VN" -noprompt
    keytool -certreq -alias exam-dev -keystore $keystorePath -storepass examdevpass -file $csrFile -noprompt
    keytool -gencert -alias exam-root-ca -keystore $caStore -storepass examdevpass `
        -infile $csrFile -outfile $leafFile -validity 365 `
        -ext $sanExt -ext "BC:critical=ca:false" -ext "KU:critical=digitalSignature,keyEncipherment" -ext "EKU=serverAuth" -noprompt

    keytool -importcert -trustcacerts -alias exam-root-ca -keystore $keystorePath -storepass examdevpass -file $cerPath -noprompt
    keytool -importcert -trustcacerts -alias exam-dev -keystore $keystorePath -storepass examdevpass -file $leafFile -noprompt
    Remove-Item -Force -ErrorAction SilentlyContinue $caStore, $csrFile, $leafFile
    if (-not (Test-Path $keystorePath) -or -not (Test-Path $cerPath)) {
        Write-Error "Khong tao duoc chung chi keystore.p12 / exam-dev.cer."
    }
} else {
    Write-Host "[2/4] Da co keystore.p12 chuan SAN ($lanIp)." -ForegroundColor Green
}
$ErrorActionPreference = $prevPref

# 3. Bat Python FastAPI neu cong 8000 chua mo
$facePortOpen = Test-NetConnection -ComputerName "127.0.0.1" -Port 8000 -InformationLevel Quiet -WarningAction SilentlyContinue
if (-not $facePortOpen) {
    Write-Host "[3/4] Dang khoi dong dich vu Python AI (127.0.0.1:8000)..." -ForegroundColor Green
    $pyProc = Start-Process -FilePath "python" `
        -ArgumentList "-m", "uvicorn", "main:app", "--host", "127.0.0.1", "--port", "8000" `
        -WorkingDirectory (Join-Path $Root "face") `
        -WindowStyle Minimized -PassThru
    Set-Content -Path (Join-Path $Root ".face.pid") -Value $pyProc.Id
    for ($i = 0; $i -lt 20; $i++) {
        Start-Sleep -Seconds 1
        if (Test-NetConnection -ComputerName "127.0.0.1" -Port 8000 -InformationLevel Quiet -WarningAction SilentlyContinue) { break }
    }
} else {
    Write-Host "[3/4] Dich vu Python AI (cong 8000) da chay san." -ForegroundColor Green
}

# 4. In dia chi truy cap tren may tinh & dien thoai (PWA HTTPS)
Write-Host ""
Write-Host "==========================================================" -ForegroundColor Cyan
Write-Host "  May tinh : https://localhost:8443" -ForegroundColor White
if ($lanIp) {
    Write-Host "  Dien thoai (PWA): https://${lanIp}:8443" -ForegroundColor Yellow
}
Write-Host "  Tai khoan mau: staff01 / Staff@123 | proctor01 / Proctor@123 | sv001 / Student@123" -ForegroundColor Gray
Write-Host "  Neu dien thoai khong vao duoc, chay PowerShell Admin:" -ForegroundColor Gray
Write-Host '  New-NetFirewallRule -DisplayName "Exam Web HTTPS 8443" -Direction Inbound -Protocol TCP -LocalPort 8443 -Action Allow' -ForegroundColor Gray
Write-Host "==========================================================" -ForegroundColor Cyan
Write-Host ""

Write-Host "[4/4] Dang chay Spring Boot HTTPS (cong 8443)... Nhan Ctrl+C de dung." -ForegroundColor Green
Push-Location (Join-Path $Root "web")
try {
    .\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=https"
} finally {
    Pop-Location
}
