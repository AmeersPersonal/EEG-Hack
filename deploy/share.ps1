# Shares the signed-in app from this computer through ngrok, then shuts it all down.
# Needs: ngrok (with your authtoken added), Node, and JAVA_HOME pointing at JDK 23 or newer.
# Usage: .\deploy\share.ps1 [-Hours 2] [-AllowEmail a@x.com,b@y.com]
param(
    [ValidateRange(1, 12)][int]$Hours = 2,
    # Google accounts allowed in. ngrok checks them before anything reaches this computer.
    [string[]]$AllowEmail = @()
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$port = 8080

foreach ($mail in $AllowEmail) {
    if ($mail -notmatch '^[\w.+-]+@[\w.-]+$') { throw "Not an email address: $mail" }
}
if (-not (Get-Command ngrok -ErrorAction SilentlyContinue)) { throw 'ngrok is not installed: https://ngrok.com/download' }
if (Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue) {
    throw "Port $port is in use. Stop that server first."
}

$bytes = New-Object byte[] 24
[Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
$passcode = [Convert]::ToBase64String($bytes).Replace('+', '-').Replace('/', '_')

Push-Location "$root\frontend"
try {
    npm run build
    if ($LASTEXITCODE -ne 0) { throw 'Frontend build failed.' }
} finally { Pop-Location }
Push-Location "$root\backend"
try {
    .\mvnw.cmd -q -B -DskipTests package
    if ($LASTEXITCODE -ne 0) { throw 'Backend build failed.' }
} finally { Pop-Location }

$settings = @{
    SHARE_PASSCODE                        = $passcode
    SHARE_MINUTES                         = [string]($Hours * 60)
    SERVER_ADDRESS                        = '127.0.0.1'
    # Collect game schedules in the background; NBA needs BALLDONTLIE_API_KEY in lava-mock/.env
    SPORTS_REFRESH_ON_STARTUP             = 'true'
    SPORTS_REFRESH_RUNS                   = 'nba mlb demo tickets guide food;tickets --league MLB'
    APP_PUBLIC_DEMO                       = 'false'
    BILT_MCP_DEBUG_ENDPOINT               = 'false'
    SPRING_WEB_RESOURCES_STATIC_LOCATIONS = 'file:../frontend/dist/'
}
$server = $null
$tunnel = $null
$policy = $null
try {
    foreach ($name in $settings.Keys) { Set-Item "Env:$name" $settings[$name] }
    $jar = (Get-ChildItem "$root\backend\target\*.jar" | Select-Object -First 1).FullName
    $server = Start-Process "$env:JAVA_HOME\bin\java.exe" -ArgumentList '-jar', "`"$jar`"", "--server.port=$port" `
        -WorkingDirectory "$root\backend" -NoNewWindow -PassThru
    foreach ($name in $settings.Keys) { Remove-Item "Env:$name" }

    $local = "http://localhost:$port"
    for ($i = 0; ; $i++) {
        if ($server.HasExited -or $i -ge 60) { throw 'The server did not start.' }
        try { Invoke-RestMethod "$local/health" | Out-Null; break } catch { Start-Sleep 1 }
    }

    Start-Process (Invoke-RestMethod "$local/auth/login").authorizationUrl
    Write-Host 'Sign in to Bilt in the browser window.'
    while (-not (Invoke-RestMethod "$local/auth/status").signedIn) {
        if ($server.HasExited) { throw 'The server stopped.' }
        Start-Sleep 2
    }

    # --inspect=false: ngrok keeps no local copy of requests, which would include the passcode
    $arguments = @('http', "$port", '--inspect=false')
    if ($AllowEmail.Count -gt 0) {
        $list = ($AllowEmail | ForEach-Object { "'$($_.ToLower())'" }) -join ', '
        $policy = Join-Path $env:TEMP "share-policy-$PID.yml"
        Set-Content $policy -Encoding ascii -Value @"
on_http_request:
  - actions:
      - type: oauth
        config:
          provider: google
  - expressions:
      - "!(actions.ngrok.oauth.identity.email in [$list])"
    actions:
      - type: deny
        config:
          status_code: 403
"@
        $arguments += "--traffic-policy-file=`"$policy`""
    }

    Write-Host "`nPasscode (any user name): $passcode`nSharing stops in $Hours hour(s), or press Ctrl+C.`n"
    Read-Host 'Copy the passcode, then press Enter to open the tunnel' | Out-Null
    $tunnel = Start-Process ngrok -ArgumentList $arguments -NoNewWindow -PassThru
    $tunnel.WaitForExit($Hours * 3600000) | Out-Null
} finally {
    foreach ($name in $settings.Keys) { Remove-Item "Env:$name" -ErrorAction SilentlyContinue }
    foreach ($process in $tunnel, $server) {
        if ($process -and -not $process.HasExited) { Stop-Process -Id $process.Id -Force }
    }
    if ($policy) { Remove-Item $policy -ErrorAction SilentlyContinue }
}
