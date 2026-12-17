param([switch]$CheckOnly)


$ErrorActionPreference = 'Stop'

$repositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$envFile = Join-Path $repositoryRoot '.env'
$composeFile = Join-Path $repositoryRoot 'compose.yaml'
$definitionsFile = Join-Path $PSScriptRoot 'definitions.json'

$baseUrl = 'https://127.0.0.1:15672/api'
$vhost = 'docvault-dev'

# Load environment variables resolved by Docker Compose
$environment = docker compose `
    --project-directory $repositoryRoot `
    --env-file $envFile `
    --file $composeFile `
    config --environment

if ($LASTEXITCODE -ne 0) {
    throw 'Unable to load Docker Compose environment.'
}

$requiredVariables = @(
    'RABBITMQ_USER_DV',
    'RABBITMQ_PASSWORD_DV',
    'RABBITMQ_BACKEND_USER',
    'RABBITMQ_BACKEND_PASSWORD',
    'RABBITMQ_WORKER_USER',
    'RABBITMQ_WORKER_PASSWORD'
)

$values = @{}

foreach ($line in $environment) {
    $parts = $line -split '=', 2

    if ($parts.Count -eq 2 -and $parts[0] -in $requiredVariables) {
        $values[$parts[0]] = $parts[1]
    }
}

foreach ($name in $requiredVariables) {
    if ([string]::IsNullOrWhiteSpace($values[$name])) {
        throw "Missing required variable: $name"
    }
}

$adminUser = $values['RABBITMQ_USER_DV']
$backendUser = $values['RABBITMQ_BACKEND_USER']
$workerUser = $values['RABBITMQ_WORKER_USER']

if ($adminUser -eq $backendUser -or
    $adminUser -eq $workerUser -or
    $backendUser -eq $workerUser) {
    throw 'RabbitMQ users must have distinct names.'
}

# Prepare authentication
$credentials = "${adminUser}:$($values['RABBITMQ_PASSWORD_DV'])"

$encodedCredentials = [Convert]::ToBase64String(
    [System.Text.Encoding]::UTF8.GetBytes($credentials)
)

$headers = @{
    Authorization = "Basic $encodedCredentials"
}

# RabbitMQ Management API helper
function Invoke-RabbitApi {
    param(
        [string]$Method,
        [string]$Path,
        [string]$Json
    )

    $request = @{
        Method = $Method
        Uri = "$baseUrl/$Path"
        Headers = $headers
        ContentType = 'application/json; charset=utf-8'
        TimeoutSec = 60
        MaximumRedirection = 0
        ErrorAction = 'Stop'
    }

    if (-not [string]::IsNullOrEmpty($Json)) {
        $request.Body = $Json
    }

    try {
        return (Invoke-RestMethod @request)
    }
    catch {
        $status = 'No HTTP response'

        if ($null -ne $_.Exception.Response) {
            $status = [int]$_.Exception.Response.StatusCode
        }

        $errorType = $_.Exception.GetType().Name

        throw "RabbitMQ API request failed: $Method $Path; HTTP: $status; Error: $errorType"
    }
}

# Check that all three cluster nodes are running
$nodes = Invoke-RabbitApi -Method GET -Path 'nodes'

$expectedNodes = @(
    'rabbit@rabbitmq',
    'rabbit@rabbitmq2',
    'rabbit@rabbitmq3'
)

$runningNodes = @(
    $nodes |
        Where-Object { $_.running -eq $true } |
        ForEach-Object { $_.name }
)

foreach ($node in $expectedNodes) {
    if ($node -notin $runningNodes) {
        throw "Required RabbitMQ node is not running: $node"
    }
}

Write-Host 'PASS: All three RabbitMQ nodes are running.'

# Create or update application users
function Set-RabbitUser {
    param(
        [string]$Username,
        [string]$Password
    )

    $encodedUser = [Uri]::EscapeDataString($Username)

    $body = @{
        password = $Password
        tags = ''
    } | ConvertTo-Json -Compress

    $null = Invoke-RabbitApi `
        -Method PUT `
        -Path "users/$encodedUser" `
        -Json $body
}

# Configure permissions
function Set-RabbitPermissions {
    param(
        [string]$Username,
        [string]$Configure,
        [string]$Write,
        [string]$Read,
        [string]$Vhost
    )

    $encodedUser = [Uri]::EscapeDataString($Username)
    $encodedVhost = [Uri]::EscapeDataString($vhost)

    $body = @{
        configure = $Configure
        write = $Write
        read = $Read
    } | ConvertTo-Json -Compress

    $null = Invoke-RabbitApi `
        -Method PUT `
        -Path "permissions/$encodedVhost/$encodedUser" `
        -Json $body
}

function Invoke-TopologyProvisioning {
    param(
        [ValidatePattern('^(docvault-dev|adv17-[a-f0-9]{32})$')]
        [string]$vhost,
        [string]$backendUser,
        [string]$backendPassword,
        [string]$workerUser,
        [string]$workerPassword
    )

    # Import topology
    $model = Get-Content $definitionsFile -Raw -Encoding UTF8 | ConvertFrom-Json
    $model.vhosts[0].name = $vhost
    foreach ($resource in ($model.exchanges + $model.queues + $model.bindings + $model.policies)) {
        $resource.vhost = $vhost
    }
    $definitions = $model | ConvertTo-Json -Depth 10 -Compress

    $null = Invoke-RabbitApi `
        -Method POST `
        -Path 'definitions' `
        -Json $definitions

    Write-Host 'PASS: RabbitMQ topology imported.'

    Set-RabbitUser `
        -Username $backendUser `
        -Password $backendPassword

    Set-RabbitUser `
        -Username $workerUser `
        -Password $workerPassword

    Write-Host 'PASS: Application users configured.'

    Set-RabbitPermissions `
        -Vhost $vhost -Username $adminUser `
        -Configure '.*' `
        -Write '.*' `
        -Read '.*'

    Set-RabbitPermissions `
        -Vhost $vhost -Username $backendUser `
        -Configure '^$' `
        -Write '^documents[.]processing[.]commands$' `
        -Read '^$'

    Set-RabbitPermissions `
        -Vhost $vhost -Username $workerUser `
        -Configure '^$' `
        -Write '^documents[.]processing[.]events$' `
        -Read '^documents[.]processing[.]jobs$'

    Write-Host 'PASS: RabbitMQ permissions configured.'
    Write-Host 'RabbitMQ provisioning completed successfully.'
}

if (-not $CheckOnly) {
    Invoke-TopologyProvisioning $vhost $backendUser $values['RABBITMQ_BACKEND_PASSWORD'] `
        $workerUser $values['RABBITMQ_WORKER_PASSWORD']
}
