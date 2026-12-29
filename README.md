# DNS Blocker

Lokalny bloker reklam na poziomie DNS, napisany w czystej Javie 25. Pełny opis powstanie na końcu projektu.

## Kończenie pracy

Kończ bloker klawiszami **Ctrl+C**, a na pytanie `Terminate batch job (Y/N)?` odpowiedz `Y`. **Nie zamykaj okna krzyżykiem:** Windows kończy wtedy program, zanim ten przywróci DNS, i strony przestają się otwierać. Naprawi to `restore` albo ponowne uruchomienie blokera.

## Gdy nie ma internetu po awarii blokera

Windows może nadal pytać o adresy program, który już nie działa. Otwórz PowerShell jako administrator i spróbuj po kolei:

1. W folderze projektu uruchom `.\dns-blocker.cmd restore`. Przywróci dokładnie poprzednie ustawienia.
2. Jeśli to nie pomoże, wklej polecenie, które działa bez Javy i bez tego programu:

```powershell
Get-DnsClientServerAddress | Where-Object { $_.ServerAddresses -contains '127.0.0.1' -or $_.ServerAddresses -contains '::1' } | ForEach-Object { Set-DnsClientServerAddress -InterfaceIndex $_.InterfaceIndex -ResetServerAddresses }; Clear-DnsClientCache
```

Drugie polecenie przełącza na tryb automatyczny tylko karty ustawione na ten komputer. Jeśli karta miała wcześniej serwery wpisane ręcznie, trzeba je wpisać ponownie. Są zapisane w pliku `data\dns-state.properties`. Gdy internet już działa, usuń ten plik.

Karta odłączona w chwili awarii (np. telefon przez USB) wymaga podłączenia przed drugim poleceniem.
