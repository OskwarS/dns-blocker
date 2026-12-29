# DNS Blocker

Lokalny bloker reklam na poziomie DNS dla Windows, napisany w czystej Javie 25, bez Springa, Netty i bibliotek DNS. Działa dla wszystkich programów na komputerze, a nie tylko dla przeglądarki.

![Panel z listą zapytań i statystykami](docs/panel.png)

**Co jest w środku:**

- własny odczyt i budowa pakietów DNS (RFC 1035), UDP i TCP, IPv4 i IPv6,
- osobny wątek wirtualny na każde zapytanie, z limitem 1000 naraz,
- cache z TTL i LRU, także dla odpowiedzi „nie ma takiej domeny”,
- ponad 85 tys. blokowanych domen i własna lista wyjątków,
- panel tylko dla tego komputera, który wykrywa też szyfrowany DNS omijający bloker,
- przywracanie ustawień sieci po Ctrl+C, a po awarii jednym poleceniem,
- 254 testy i [pomiary wydajności](docs/pomiary.md), także te niekorzystne dla wybranych rozwiązań.

## Jak to działa

```mermaid
flowchart TD
    A[Program pyta o adres domeny] --> B[Windows pyta 127.0.0.1:53]
    B --> C{Na liście?}
    C -- tak --> D[Odpowiedź 0.0.0.0<br>reklama się nie wczyta]
    C -- nie --> E{W cache?}
    E -- tak --> F[Odpowiedź z cache<br>z pomniejszonym TTL]
    E -- nie --> G[Pytanie do DNS sieci]
    G --> H[Zapis w cache i odpowiedź]
```

## Uruchomienie

Potrzebne są Windows 10 lub 11 oraz JDK 25. Program sprawdzałem na Windows 10.

**1. Zbuduj program** w PowerShellu, w folderze projektu. Jeśli masz kilka wersji Javy, najpierw wskaż właściwą:

```powershell
$env:JAVA_HOME = (Get-ChildItem "$env:ProgramFiles\Eclipse Adoptium" -Filter 'jdk-25*' | Select-Object -First 1).FullName
```

```powershell
.\mvnw.cmd package
```

**2. Wypróbuj bez zmian w Windows.** Sprawdź adres DNS swojej sieci:

```powershell
.\dns-blocker.cmd check
```

Wpisz go zamiast `192.168.1.1`:

```powershell
.\dns-blocker.cmd start --no-system-dns --port 5454 --upstream 192.168.1.1
```

W drugim oknie zapytaj o domenę reklamową. Odpowiedź `0.0.0.0` oznacza blokadę:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\ask.ps1 doubleclick.net
```

**3. Włącz dla całego komputera** w PowerShellu uruchomionym jako administrator:

```powershell
.\dns-blocker.cmd start
```

Panel jest pod adresem http://127.0.0.1:8080.

**4. Kończ klawiszami Ctrl+C**, a na pytanie `Terminate batch job (Y/N)?` odpowiedz `Y`. **Nie zamykaj okna krzyżykiem:** Windows kończy wtedy program, zanim ten przywróci DNS, i strony przestają się otwierać. Naprawi to `restore` albo ponowne uruchomienie blokera. **Tak samo wciśnij Ctrl+C przed wyłączeniem, ponownym uruchomieniem lub wylogowaniem z Windows.** Jeśli zapomnisz i po starcie nie ma internetu, uruchom `restore`.

### Gdy strona przestanie działać

Znajdź zablokowaną domenę w panelu i dopisz ją w osobnej linii do pliku `data\allow.txt` (utwórz go, jeśli nie istnieje). Potem uruchom bloker ponownie.

## Gdy nie ma internetu po awarii blokera

Windows może nadal pytać o adresy program, który już nie działa. Otwórz PowerShell jako administrator i spróbuj po kolei:

1. W folderze projektu uruchom `.\dns-blocker.cmd restore`. Przywróci dokładnie poprzednie ustawienia.
2. Jeśli to nie pomoże, wklej polecenie, które działa bez Javy i bez tego programu:

```powershell
Get-DnsClientServerAddress | Where-Object { $_.ServerAddresses -contains '127.0.0.1' -or $_.ServerAddresses -contains '::1' } | ForEach-Object { Set-DnsClientServerAddress -InterfaceIndex $_.InterfaceIndex -ResetServerAddresses }; Clear-DnsClientCache
```

Drugie polecenie przełącza na tryb automatyczny tylko karty ustawione na ten komputer. Jeśli karta miała wcześniej serwery wpisane ręcznie, trzeba je wpisać ponownie. Są zapisane w pliku `data\dns-state.properties`. Gdy internet już działa, usuń ten plik.

Karta odłączona w chwili awarii (np. telefon przez USB) wymaga podłączenia przed drugim poleceniem.

## Polecenia

| Polecenie | Działanie | Administrator |
|---|---|---|
| `start` | uruchamia bloker i zmienia DNS | tak |
| `start --no-system-dns --upstream IP [--port PORT]` | tryb testowy, bez zmian w Windows | nie, przy porcie 5454 |
| `restore` | przywraca DNS po awarii | tak |
| `check` | pokazuje port 53 i karty, niczego nie zmienia | nie |

Polecenie `start` przyjmuje też `--panel-port PORT`, `--list ADRES_URL` i powtarzalne `--upstream IP`.

## Wydajność

Ryzen 5 5600X, Windows 10, Java 25. Klienci i serwer działały na jednym komputerze.

| Pomiar | Wynik |
|---|---|
| Odpowiedź z cache lub blokada, 1 klient | mediana 0,054 ms, p99 0,073 ms |
| Przepustowość, 32 klientów | ok. 66 tys. zapytań/s z cache, 40 tys. przekazywanych |
| Serwer nadrzędny opóźniony o 50 ms, 200 klientów | wątki wirtualne 3808/s, pula 200 wątków 3826/s, pula 50 wątków 969/s |
| `HashSet` i trie, 100 tys. domen, nazwa spoza listy | 105 ns i 89 ns |

Wątki wirtualne nie są więc szybsze od dobrze dobranej puli, ale nie trzeba zgadywać jej rozmiaru. Trie bywa szybsze, lecz różnica jest niezauważalna wobec czasu całego zapytania. Metoda, wszystkie wyniki i ich ograniczenia są w [docs/pomiary.md](docs/pomiary.md).

## Ograniczenia

- Nie blokuje reklam na YouTube, Facebooku ani sponsorowanych wyników Google, bo przychodzą z tych samych domen co treść.
- Nie usuwa ramek po reklamach, więc na stronach mogą zostać puste miejsca.
- Programy z własnym szyfrowanym DNS i VPN omijają bloker. Panel ostrzega o tym tylko dla przeglądarki, w której jest otwarty, a w Firefoksie może tego nie wykryć.
- Po zmianie sieci trzeba uruchomić bloker ponownie.
- Panel nie pokazuje, który program zapytał o domenę.
- Zapytania do serwera nadrzędnego nie są szyfrowane, a podpisy DNSSEC nie są sprawdzane.

Historia zapytań jest tylko w pamięci i znika po zamknięciu programu.

## Kod i dokumentacja

| Pakiet | Odpowiada za |
|---|---|
| `protocol` | odczyt i budowę pakietów DNS |
| `server` | gniazda UDP i TCP oraz drogę zapytania |
| `blocklist`, `cache`, `upstream` | listę domen, cache i pytania do prawdziwego DNS |
| `stats`, `panel` | statystyki i stronę WWW |
| `windows` | bezpieczną zmianę i przywracanie DNS |

- [Decyzje projektowe](docs/decyzje.md): co wybrano, co odrzucono i dlaczego
- [Pomiary](docs/pomiary.md)
- [Projekt](docs/superpowers/specs/2026-12-27-dns-blocker-design.md) i [plan prac](docs/superpowers/plans/2026-12-27-dns-blocker.md)

Domyślna lista domen pochodzi z projektu [StevenBlack/hosts](https://github.com/StevenBlack/hosts). Program pobiera ją przy starcie, więc nie ma jej w repozytorium.
