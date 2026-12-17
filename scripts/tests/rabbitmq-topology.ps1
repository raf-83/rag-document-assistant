$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/../../infra/rabbitmq/provision.ps1" -CheckOnly

function Confirm-Topology([string]$target) {
    $model = Get-Content $definitionsFile -Raw | ConvertFrom-Json
    foreach ($binding in $model.bindings) {
        $source = $binding.source
        $exchange = Invoke-RabbitApi GET "exchanges/$target/$source"
        $routes = @(Invoke-RabbitApi GET "exchanges/$target/$source/bindings/source")
        if ($exchange.type -ne 'direct' -or !$exchange.durable -or $routes.Count -ne 1 -or
            $routes[0].destination_type -ne 'queue' -or $routes[0].destination -cne $binding.destination -or
            $routes[0].routing_key -cne $binding.routing_key) {
            throw "Check direct exchange and binding for $target $source."
        }
    }
    foreach ($type in 'quorum', 'stream') {
        $name = if ($type -eq 'stream') { 'history' } else { 'jobs' }
        $queue = Invoke-RabbitApi GET "queues/$target/documents.processing.$name"
        if ($queue.type -ne $type -or !$queue.durable -or
            ($expectedNodes | Where-Object { $_ -notin $queue.online -or $_ -notin $queue.members })) {
            throw "Check $target $name type, durability and replicas."
        }
    }
    $policy = Invoke-RabbitApi GET "policies/$target/document-history-retention"
    if ($queue.policy -ne $policy.name -or $policy.definition.'max-age' -cne '30D' -or
        $policy.'apply-to' -ne 'streams') {
        throw "Unexpected retention on $target"
    }
    Write-Host "PASS: $target quorum and stream replicated, retention 30D."
}

function Invoke-AmqpProbe([string]$phase) {
    $probe.phase = $phase
    $probe | ConvertTo-Json -Compress | docker run --rm -i --network $network `
        --mount "type=bind,src=$scriptPath,dst=/probe.py,readonly" python:3.13-slim `
        sh -ec 'pip install -q --root-user-action=ignore --disable-pip-version-check pika==1.3.2 && python /probe.py'
    if ($LASTEXITCODE -ne 0) { throw "AMQP probe failed: $phase" }
}

Confirm-Topology $vhost
$container = docker compose --project-directory $repositoryRoot ps -q rabbitmq
$network = docker inspect --format '{{range $name, $value := .NetworkSettings.Networks}}{{$name}}{{end}}' $container
if (!$network) { throw 'RabbitMQ Compose network unavailable.' }
$scriptPath = Join-Path $PSScriptRoot 'rabbitmq-topology.py'
$id = 'adv17-' + [guid]::NewGuid().ToString('N')
$probe = @{
    vhost = $id
    backend = [guid]::NewGuid().ToString('N')
    worker = [guid]::NewGuid().ToString('N')
    reader = [guid]::NewGuid().ToString('N')
}
Write-Host "Testing disposable vhost $id"
try {
    Invoke-TopologyProvisioning $id "$id-backend" $probe.backend "$id-worker" $probe.worker
    foreach ($role in 'backend', 'worker') {
        $user = [Uri]::EscapeDataString($values["RABBITMQ_$($role.ToUpperInvariant())_USER"])
        $actual = Invoke-RabbitApi GET "permissions/$vhost/$user"
        $copy = Invoke-RabbitApi GET "permissions/$id/$id-$role"
        foreach ($field in 'configure', 'write', 'read') {
            if ($actual.$field -cne $copy.$field) { throw "$role $field permission mismatch" }
        }
    }
    Invoke-AmqpProbe seed
    Invoke-TopologyProvisioning $id "$id-backend" $probe.backend "$id-worker" $probe.worker
    # Management statistics may lag behind the definitions import.
    for ($attempt = 1; $attempt -le 15; $attempt++) {
        try { Confirm-Topology $id; break }
        catch {
            if ($attempt -eq 15) { throw }
            Start-Sleep -Seconds 2
        }
    }
    Set-RabbitUser "$id-reader" $probe.reader
    Set-RabbitPermissions -Username "$id-reader" -Configure '^$' -Write '^$' `
        -Read '^documents[.]processing[.]history$' -Vhost $id
    Invoke-AmqpProbe verify
}
finally {
    $failedCleanup = @()
    foreach ($path in "vhosts/$id", "users/$id-reader", "users/$id-worker", "users/$id-backend") {
        try { $null = Invoke-RabbitApi DELETE $path }
        catch { if ($_.Exception.Message -notmatch 'HTTP: 404;') { $failedCleanup += $path } }
    }
    if ($failedCleanup) { throw "Check cleanup of $failedCleanup" }
}
