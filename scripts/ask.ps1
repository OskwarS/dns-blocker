# Wysyla jedno zapytanie DNS na wybrany port i pokazuje wynik.
# Windowsowy nslookup nie nadaje sie do tego, bo pomija ustawiony port.
param(
    [Parameter(Mandatory)][string]$Name,
    [ValidateSet('A', 'AAAA')][string]$Type = 'A',
    [string]$Server = '127.0.0.1',
    [int]$Port = 5454
)
$typeCode = @{ A = 1; AAAA = 28 }[$Type]
$query = New-Object Collections.Generic.List[byte]
$query.AddRange([byte[]](0x12, 0x34, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0))
foreach ($label in $Name.TrimEnd('.').Split('.')) {
    $query.Add([byte]$label.Length)
    $query.AddRange([Text.Encoding]::ASCII.GetBytes($label))
}
$query.AddRange([byte[]](0, 0, $typeCode, 0, 1))

$ip = [Net.IPAddress]::Parse($Server)
$client = New-Object Net.Sockets.UdpClient($ip.AddressFamily)
$client.Client.ReceiveTimeout = 6000
$watch = [Diagnostics.Stopwatch]::StartNew()
try {
    $client.Connect($ip, $Port)
    [void]$client.Send($query.ToArray(), $query.Count)
    $sender = New-Object Net.IPEndPoint($ip, 0)
    $r = $client.Receive([ref]$sender)
} catch {
    Write-Output "Brak odpowiedzi z ${Server}:$Port"
    exit 1
} finally {
    $client.Close()
}
$codes = @{ 0 = 'OK'; 1 = 'FORMERR'; 2 = 'SERVFAIL'; 3 = 'NXDOMAIN'; 4 = 'NOTIMP' }
$code = [int]($r[3] -band 15)
Write-Output "$Name $Type -> $($codes[$code]) ($code), $($watch.ElapsedMilliseconds) ms"

$pos = $query.Count
for ($i = 0; $i -lt ($r[6] * 256 + $r[7]); $i++) {
    while ($r[$pos] -ne 0 -and $r[$pos] -lt 0xC0) { $pos += 1 + $r[$pos] }
    if ($r[$pos] -ge 0xC0) { $pos += 2 } else { $pos += 1 }
    $recordType = $r[$pos] * 256 + $r[$pos + 1]
    $length = $r[$pos + 8] * 256 + $r[$pos + 9]
    if ($recordType -eq 1 -or $recordType -eq 28) {
        $address = [Net.IPAddress]::new([byte[]]$r[($pos + 10)..($pos + 9 + $length)])
        Write-Output "  $address"
    }
    $pos += 10 + $length
}
