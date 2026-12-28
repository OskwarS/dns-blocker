# Lokalny bloker reklam na DNS: plan prac

> **Dla wykonawcy:** WYMAGANY SKILL: superpowers:subagent-driven-development albo superpowers:executing-plans. Kroki `- [ ]` służą do śledzenia postępu.

**Cel:** serwer DNS w Javie, który na jednym komputerze z Windows blokuje domeny z listy, resztę przekazuje dalej i pokazuje statystyki w przeglądarce.

**Architektura:** jeden wątek odbiera pakiety z gniazda, a każde zapytanie obsługuje wątek wirtualny: lista, cache, serwer nadrzędny, statystyki. Zmiana DNS w Windows jest osobną częścią, włączaną na samym końcu startu.

**Technologie:** Java 25 LTS, Maven Wrapper, JUnit 5 (testy), JMH (pomiary), `HttpServer` z JDK.

**Projekt:** [2026-12-27-dns-blocker-design.md](../specs/2026-12-27-dns-blocker-design.md). Czytaj razem z planem.

Na życzenie autora plan nie zawiera kodu: podaje nazwy, sygnatury i dokładne przypadki testowe.

## Zasady dla wszystkich zadań

- Program nie ma zależności uruchomieniowych. JUnit 5 i JMH mają zakres `test`.
- Pakiet główny: `dnsblocker`. Kod w `src/main/java/dnsblocker/`, testy w `src/test/java/dnsblocker/`. Ścieżki niżej są względem tych folderów.
- Nasłuch wyłącznie na `127.0.0.1` i `::1`. Testy używają wolnych portów, nigdy 53.
- Testy automatyczne nie korzystają z internetu i nie zmieniają ustawień Windows.
- **Osobnej zgody autora wymagają:** instalacja Javy 25, pobranie Mavena, `git init` z commitami oraz każda prawdziwa zmiana DNS.
- Rytm każdego zadania: napisz testy → uruchom i zobacz, że nie przechodzą → napisz kod → uruchom wszystkie testy → dopisz `docs/decyzje.md` → commit (jeśli jest zgoda).
- Uruchamianie testów: `.\mvnw.cmd test`, a jednej klasy: `.\mvnw.cmd test "-Dtest=NazwaTest"`. Sukces to `BUILD SUCCESS`.
- Wpis w `docs/decyzje.md` ma trzy części: co wybraliśmy, co odrzuciliśmy i dlaczego, pytanie rekrutera z odpowiedzią.

## Na co szczególnie uważać

Przypadki, o których projekt nie mówi wprost, a które mogą zaboleć:

1. **Drugie uruchomienie obok działającego blokera.** Nie może wziąć pliku stanu za ślad awarii i przywrócić DNS pod działającym programem (zadanie 9).
2. **Strona logowania sieci zamiast listy domen.** Pobrany HTML nie może zastąpić dobrej kopii listy (zadanie 4).
3. **Utrata hotspotu lub uśpienie komputera.** Program odpowiada SERVFAIL i sam wraca do pracy, gdy sieć wróci (zadanie 3).
4. **Pakiet, który sam jest odpowiedzią, albo ma 0 lub 2 pytania.** Odpowiedzi ignorujemy, żeby nie powstała pętla; zła liczba pytań daje FORMERR (zadania 1 i 3).
5. **Serwerem nadrzędnym okazuje się sam bloker.** Start odmawia, zamiast pytać siebie bez końca (zadanie 10).

## Pliki

| Pakiet | Pliki |
|---|---|
| `protocol` | `Question`, `DnsQuery`, `DnsResponse`, `RecordInfo`, `DnsParser`, `MalformedPacketException`, `ResponseBuilder` |
| `blocklist` | `DomainSet`, `HashDomainSet`, `BlocklistParser`, `BlocklistLoader`, `Blocklist` |
| `cache` | `DnsCache` |
| `upstream` | `Upstream`, `NetworkUpstream` |
| `server` | `QueryHandler`, `DnsServer` |
| `stats` | `Outcome`, `QueryEntry`, `Stats`, `StatsSnapshot` |
| `panel` | `PanelServer`, `BypassCheck`, `JsonWriter`; strona w `src/main/resources/panel/` |
| `windows` | `AdapterDns`, `SystemDns`, `PowerShellSystemDns`, `StateFile`, `DnsSwitcher` |
| (główny) | `Main`, `Options` |

---

## Zadanie 1: Szkielet i odczyt zapytań DNS

**Pliki:** `pom.xml`, `mvnw.cmd`, `.mvn/`, `.gitignore`, `docs/decyzje.md`, pakiet `protocol` bez `ResponseBuilder`, `DnsResponse` i `RecordInfo`; test `protocol/DnsQueryParserTest`.

**Udostępnia:**
- `record Question(String name, int type, int dnsClass)`; nazwa małymi literami, bez końcowej kropki
- `record DnsQuery(int id, int flags, Question question, int questionEnd, boolean hasEdns, int udpPayloadSize, boolean dnssecOk, boolean checkingDisabled)`
- `static DnsQuery DnsParser.parseQuery(byte[] packet) throws MalformedPacketException`

- [ ] **Przygotowanie, po zgodzie:** zainstaluj JDK 25 obok JDK 17. Ustaw `JAVA_HOME` tylko dla bieżącej sesji. Pobierz Mavena do folderu tymczasowego, wygeneruj nim wrapper i sprawdź `.\mvnw.cmd -version`: ma pokazać Javę 25.
- [ ] **Repozytorium, po zgodzie:** `git init`; `.gitignore` obejmuje `target/` i `data/`.
- [ ] **Testy poprawnych pakietów:**
  - pytanie o `example.com`, typ A, identyfikator `0x1234`: wszystkie pola się zgadzają, bez EDNS limit wynosi 512
  - `ExAmPlE.CoM` daje nazwę `example.com`
  - EDNS z rozmiarem 1232 i flagą DO: `udpPayloadSize` = 1232, `dnssecOk` = true; rozmiar 100 jest podnoszony do 512
  - kropka wewnątrz etykiety jest zapisywana jako `\.`, więc nie udaje granicy domen
- [ ] **Testy uszkodzonych pakietów**, każdy kończy się `MalformedPacketException`: mniej niż 12 bajtów; nazwa ucięta w połowie; etykieta dłuższa niż dane; nazwa ponad 255 bajtów; wskaźnik na samego siebie; dwa wskaźniki na siebie nawzajem; 0 pytań; 2 pytania.
- [ ] **Test losowy:** 100 000 losowych tablic (0–600 bajtów, stałe ziarno) daje wynik albo `MalformedPacketException`, nigdy inny wyjątek ani zawieszenie.
- [ ] **Kod:** wskaźnik kompresji może prowadzić tylko wstecz, co wyklucza pętle.
- [ ] **Decyzje:** dlaczego własny parser; jak działa kompresja nazw i czemu bywa groźna.

## Zadanie 2: Odczyt i budowa odpowiedzi

**Pliki:** `protocol/DnsResponse`, `RecordInfo`, `ResponseBuilder`; testy `DnsResponseParserTest`, `ResponseBuilderTest`.

**Udostępnia:**
- `record RecordInfo(Section section, int type, long ttl, int ttlOffset, int rdataOffset, int rdataLength)`, gdzie `Section` to `ANSWER`, `AUTHORITY`, `ADDITIONAL`
- `record DnsResponse(int id, int flags, int rcode, boolean truncated, Question question, int questionEnd, List<RecordInfo> records)`
- `static DnsResponse DnsParser.parseResponse(byte[] packet) throws MalformedPacketException`
- metody statyczne `ResponseBuilder`, wszystkie zwracają `byte[]`:
  - `blocked(byte[] query, DnsQuery parsed)`
  - `error(byte[] query, DnsQuery parsed, int rcode)`
  - `formatError(byte[] query)`
  - `truncated(byte[] response, int questionEnd)`

- [ ] **Testy odczytu:** odpowiedź z dwoma rekordami A i kompresją; NXDOMAIN z rekordem SOA; odpowiedź z OPT; rekord dłuższy niż pakiet daje `MalformedPacketException`.
- [ ] **Testy budowy:**
  - blokada A: jeden rekord `0.0.0.0`, TTL 60; blokada AAAA: `::`, TTL 60; blokada typu 65 (HTTPS): NOERROR bez rekordów
  - każda odpowiedź zachowuje identyfikator, pytanie z oryginalną wielkością liter i flagę RD, a ustawia QR i RA
  - na zapytanie z EDNS odpowiedź też zawiera OPT
  - `formatError` działa nawet wtedy, gdy czytelny jest sam nagłówek
  - `truncated` zostawia nagłówek z flagą TC i pytanie, a pozostałe liczniki zeruje
- [ ] **Kod i decyzje:** dlaczego `0.0.0.0`, a nie NXDOMAIN.

## Zadanie 3: Serwer przekazujący zapytania

**Pliki:** `upstream/*`, `server/*`, `Main`, `Options`, `dns-blocker.cmd`; testy `NetworkUpstreamTest`, `DnsServerTest`, pomocniczy `testing/FakeUpstream`.

**Udostępnia:**
- `interface Upstream { byte[] query(byte[] query, DnsQuery parsed) throws IOException; }`; parametr `tcp` dochodzi w zadaniu 6
- `NetworkUpstream(List<InetSocketAddress> servers, Duration timeout)`
- `QueryHandler.handle(byte[] packet)` zwraca `Optional<byte[]>`; pusty wynik oznacza brak odpowiedzi
- `DnsServer(QueryHandler handler, List<InetSocketAddress> addresses)` z `start()`, `boundAddresses()` i `close()`; limit dochodzi w zadaniu 6
- `FakeUpstream`: odpowiada od razu, z opóźnieniem, wcale, z błędnym identyfikatorem lub z błędnym pytaniem; liczy zapytania

- [ ] **Testy serwera nadrzędnego:**
  - klient dostaje swój identyfikator, choć na zewnątrz poszedł inny, losowy
  - odpowiedź z błędnym identyfikatorem lub pytaniem jest pomijana, a następna poprawna przyjęta
  - pierwsze zapytanie bez odpowiedzi, drugie z odpowiedzią: wynik poprawny, dokładnie 2 próby
  - cisza: `IOException` po dwóch próbach (w teście limit 100 ms, w programie 2 s)
- [ ] **Testy serwera:**
  - pełna droga działa po IPv4 i po IPv6
  - cisza serwera nadrzędnego daje SERVFAIL, a po jego powrocie następne zapytanie się udaje
  - pakiet z flagą QR nie dostaje odpowiedzi; uszkodzony dostaje FORMERR, a serwer działa dalej
  - 200 równoczesnych zapytań przy opóźnieniu 200 ms kończy się łącznie poniżej 2 s
- [ ] **Kod:** nowe, połączone gniazdo dla każdej próby; druga próba trafia do następnego serwera, jeśli istnieje. Limit równoczesności dochodzi w zadaniu 6.
- [ ] **Uruchamianie:** opcje `--no-system-dns`, `--port` (domyślnie 53) i `--upstream`. Na razie `start` wymaga `--no-system-dns` i `--upstream`. `dns-blocker.cmd` sprawdza, czy używa Javy 25, bo polecenie `java` wskazuje teraz Javę 8.
- [ ] **Sprawdzenie na żywo:** serwer na 5454 z `--upstream` równym bieżącemu DNS karty. Pytania zadaje `scripts/ask.ps1`, bo `nslookup` pomija ustawiony port. Port 5353 odpada: zajmuje go mDNS (Bonjour).
- [ ] **Decyzje:** wątki wirtualne a pętla zdarzeń; po co losowy port i identyfikator.

## Zadanie 4: Lista blokowanych domen

**Pliki:** `blocklist/*`, zmiana `QueryHandler`, `Options`, `Main`; testy `BlocklistParserTest`, `BlocklistTest`, `BlocklistLoaderTest`.

**Udostępnia:**
- `interface DomainSet { boolean containsDomainOrParent(String name); }`, implementacja `HashDomainSet(Set<String>)`
- `static Set<String> BlocklistParser.parse(BufferedReader reader)`
- `Blocklist(DomainSet blocked, DomainSet allowed)` z `boolean isBlocked(String name)`
- `BlocklistLoader(HttpClient client, Path dataDir)` z `Blocklist load(URI source, Path allowFile) throws IOException`

- [ ] **Testy odczytu:** format `hosts`, sama domena, komentarze całe i na końcu linii, puste linie, wielkie litery, końcowa kropka. Pomijane są `localhost`, adresy IP i nazwy bez kropki.
- [ ] **Testy dopasowania:** lista zawiera `ads.example.com`.
  - blokowane: `ads.example.com`, `a.b.ads.example.com`
  - przepuszczane: `example.com`, `badads.example.com`, `ads.example.com.org`
  - wyjątek `ok.ads.example.com` przepuszcza siebie i swoje subdomeny; wyjątek zapisany jako `OK.ads.example.com.` działa tak samo
- [ ] **Testy pobierania** z lokalnym serwerem HTTP: sukces zapisuje kopię; błąd 500 używa starej kopii; brak kopii daje `IOException` z czytelnym komunikatem; strona HTML lub lista poniżej 1000 domen nie zastępuje dobrej kopii.
- [ ] **Kod:** zapis do pliku tymczasowego i podmiana. Domyślnie `https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts`, zmiana przez `--list`; wyjątki w `data/allow.txt`.
- [ ] **Test całości:** zablokowana domena dostaje `0.0.0.0`, a `FakeUpstream` nie widzi zapytania.
- [ ] **Decyzje:** `HashSet` a trie; czemu niezmienny zbiór nie potrzebuje blokad.

## Zadanie 5: Cache

**Pliki:** `cache/DnsCache`, zmiana `QueryHandler`; test `DnsCacheTest`.

**Udostępnia:** `DnsCache(int maxEntries, InstantSource clock)` z `Optional<byte[]> get(byte[] query, DnsQuery parsed)` i `void put(DnsQuery parsed, byte[] response)`.

- [ ] **Testy ze sztucznym zegarem:**
  - TTL 300 po 100 s wynosi 200; po 300 s wpisu nie ma
  - przy kilku rekordach o ważności decyduje najkrótszy TTL
  - wynik ma identyfikator i wielkość liter z nowego zapytania; pole TTL rekordu OPT pozostaje bez zmian
  - różne typy oraz różne flagi DO i CD to osobne wpisy
  - NXDOMAIN i pusta odpowiedź: ważność to mniejsza z wartości TTL rekordu SOA i jego pola MINIMUM; bez SOA nie zapisujemy
  - SERVFAIL, odpowiedź uciętą i TTL 0 pomijamy
  - przy limicie 2 dodanie trzeciego wpisu usuwa najdawniej używany
  - zmiana zwróconej tablicy nie psuje wpisu
- [ ] **Kod:** `LinkedHashMap` w kolejności użycia i `ReentrantLock`; limit w programie 10 000. Kopiowanie i poprawianie TTL poza blokadą.
- [ ] **Test całości:** dwa takie same zapytania, `FakeUpstream` widzi jedno.
- [ ] **Decyzje:** czemu zmniejszamy TTL; LRU; jedna blokada a `ConcurrentHashMap`.

## Zadanie 6: Limity i TCP

**Pliki:** zmiana `DnsServer`, `QueryHandler`, `NetworkUpstream`; testy `TcpTest`, `LimitsTest`.

**Udostępnia:** `long DnsServer.droppedCount()`.

- [ ] **Testy rozmiaru:** odpowiedź 1000 bajtów dla klienta z limitem 512 wraca z TC; dla limitu 1232 wraca cała. Dotyczy to też odpowiedzi z cache.
- [ ] **Testy TCP:** odpowiedź 3000 bajtów wraca cała; dwa zapytania w jednym połączeniu działają; długość podzielona na dwa pakiety działa; bezczynne połączenie zamyka się po 10 s (w teście 200 ms).
- [ ] **Test limitu:** przy limicie 2 i trzech wolnych zapytaniach jedno jest odrzucone, a licznik pokazuje 1. Po zwolnieniu miejsc kolejne działa.
- [ ] **Kod:** semafor z 1000 miejsc, wspólny dla UDP i TCP, zajmowany bez czekania. Zapytanie z TCP idzie do serwera nadrzędnego po TCP.
- [ ] **Decyzje:** po co limit, skoro wątki wirtualne są tanie; kiedy DNS używa TCP.

## Zadanie 7: Statystyki

**Pliki:** `stats/*`, zmiana `QueryHandler`; test `StatsTest`.

**Udostępnia:**
- `enum Outcome { BLOCKED, CACHE, FORWARDED, ERROR }`
- `record QueryEntry(Instant time, String domain, int type, Outcome outcome, long nanos)`
- `Stats(InstantSource clock)` z `void record(String domain, int type, Outcome outcome, long nanos)` i `StatsSnapshot snapshot()`
- `StatsSnapshot`: czas działania, liczba zapytań według wyniku, mediana, p99, 10 najczęściej blokowanych, ostatnie zapytania od najnowszego

- [ ] **Testy:**
  - po 1500 zapisach licznik pokazuje 1500, a historia zawiera ostatnie 1000 w dobrej kolejności
  - dla czasów od 1 do 100 mediana to 50, a p99 to 99
  - brak danych nie powoduje błędu
  - 16 wątków po 10 000 zapisów daje dokładnie 160 000
  - ranking pamięta najwyżej 10 000 różnych domen; nowe ponad limit są pomijane, a znane nadal liczone
- [ ] **Kod:** liczniki, ranking i bufor cykliczny pod jedną krótką blokadą (zmiana względem pierwotnego `LongAdder`, uzasadnienie w decyzjach). Mediana i p99 dotyczą ostatnich 1000 zapytań i tak są podpisane w panelu.
- [ ] **Decyzje:** `LongAdder` a `AtomicLong`; dlaczego p99, a nie średnia.

## Zadanie 8: Panel i wykrywanie szyfrowanego DNS

**Pliki:** `panel/*`, `resources/panel/index.html`, `panel.css`, `panel.js`, zmiana `QueryHandler`, `Main`; testy `PanelServerTest`, `BypassCheckTest`.

**Udostępnia:**
- `BypassCheck` z `String newToken()`, `boolean observe(String name)` i `boolean wasSeen(String token)`
- `PanelServer(Stats stats, LongSupplier dropped, BypassCheck check, boolean systemDnsActive, int port)` z `start()` i `close()`
- adresy: `GET /`, `GET /api/stats`, `GET /api/check/new`, `GET /api/check/{token}`

- [ ] **Testy panelu:** działa tylko pod `127.0.0.1`; `Host` równy `127.0.0.1:port` lub `localhost:port` jest przyjęty, a `evil.example` daje 403; metoda POST daje 405; nieznany adres 404; domena z `<script>`, cudzysłowem i `\` daje poprawny JSON.
- [ ] **Testy wykrywania:** token jest nieznany do chwili zapytania o `<token>.check.dnsblocker.test`. Ta nazwa oraz `use-application-dns.net` dostają NXDOMAIN i nie trafiają do statystyk. Pamiętamy najwyżej 100 tokenów.
- [ ] **Kod strony:** u góry liczniki i czasy, pod nimi lista na żywo i ranking blokowanych (sekcja 6 projektu); odświeżanie co 1 s, domeny wstawiane przez `textContent`. Utrata połączenia pokazuje „Bloker nie działa”. W trybie `--no-system-dns` test szyfrowanego DNS jest ukryty. Port zmienia `--panel-port`, domyślnie 8080.
- [ ] **Sprawdzenie w przeglądarce:** serwer na 5454, kilka zapytań ze `scripts/ask.ps1`, panel pokazuje blokadę, cache i przekazanie; konsola bez błędów.
- [ ] **Decyzje:** DNS rebinding; odpytywanie co sekundę a WebSocket.

## Zadanie 9: Bezpieczne przełączanie DNS, bez dotykania Windows

**Pliki:** `windows/AdapterDns`, `SystemDns`, `StateFile`, `DnsSwitcher`; testy `StateFileTest`, `DnsSwitcherTest` z atrapą `FakeSystemDns`.

**Udostępnia:**
- `record AdapterDns(String id, String name, List<String> manualV4, List<String> manualV6, List<String> effectiveV4, List<String> effectiveV6)`; pusta lista `manual` oznacza tryb automatyczny
- `interface SystemDns { List<AdapterDns> activeAdapters(); void useLoopback(AdapterDns a); void restore(AdapterDns a); void flushCache(); }`, metody zgłaszają `IOException`
- `StateFile(Path path)` z `save`, `Optional<List<AdapterDns>> load()` i `delete`
- `DnsSwitcher(SystemDns dns, StateFile state, Path lockFile)` z `lock()`, `recover()`, `engage()`, `restore()`

- [ ] **Testy przełączania:**
  - plik stanu powstaje przed pierwszą zmianą; gdy zapis się nie uda, niczego nie zmieniamy
  - ręczne IPv4 i automatyczne IPv6 wracają dokładnie do tego stanu
  - karty mające tylko adresy `fec0:0:0:ffff::1`, `::2`, `::3` są pomijane
  - błąd na drugiej karcie przywraca pierwszą
  - błąd przywracania jednej karty nie przerywa pozostałych, a plik stanu zostaje
  - podwójne `restore()` jest bezpieczne
  - `recover()` po awarii przywraca stary stan, zanim odczytamy bieżące ustawienia
  - adres pętli zwrotnej nigdy nie jest zapisywany jako stan pierwotny
  - drugie uruchomienie nie dostaje blokady pliku i kończy pracę bez zmian w DNS
- [ ] **Kod:** format `Properties`, zapis do pliku tymczasowego i podmiana; pliki w `data/` obok programu. Uszkodzony plik stanu zatrzymuje start z instrukcją.
- [ ] **Decyzje:** najpierw zapis, potem zmiana; dlaczego nie ma zapasowego DNS.

## Zadanie 10: Prawdziwe ustawienia Windows i polecenia

**Pliki:** `windows/PowerShellSystemDns`, zmiana `Main`, `Options`; testy `PowerShellSystemDnsTest`, `StartupTest`.

- [ ] **Testy bez uruchamiania PowerShella:** odczyt zapisanych wyników dla trzech kart z tego komputera; nazwa z apostrofem i polskimi znakami nie zmienia sensu polecenia; błąd polecenia daje `IOException` z jego treścią; polecenie bez odpowiedzi jest przerywane po 10 s.
- [ ] **Testy startu na atrapach:**
  - kolejność: blokada pliku, `recover`, lista, porty, zapytanie próbne, zmiana DNS, czyszczenie cache Windows
  - błąd na dowolnym etapie przed zmianą DNS nie zmienia ustawień
  - zajęty port kończy start z nazwą i numerem procesu
  - serwer nadrzędny `127.0.0.1` lub `::1` jest odrzucany
  - przy zamykaniu DNS wraca przed zatrzymaniem serwera
- [ ] **Kod:** odczyt trybu z rejestru (`NameServer`), zmiany przez `Set-DnsClientServerAddress`. Karty wskazujemy identyfikatorem, nie nazwą. Adres `fe80::…` musi zachować numer karty. Domyślnie najpierw serwery IPv4, potem IPv6. `start` i `restore` bez uprawnień administratora kończą się jasnym komunikatem.
- [ ] **Sprawdzenie bez zmian:** `check` pokazuje Wi-Fi jako automatyczne, a port 53 jako wolny.
- [ ] **ZATRZYMAJ SIĘ: poproś autora o zgodę na prawdziwą zmianę DNS.** Najpierw podaj polecenie ratunkowe PowerShell i zapisz stan z `check`.
- [ ] **Próba na żywo**, po każdym punkcie porównaj DNS ze stanem początkowym:
  1. start, strony działają, panel pokazuje ruch, Ctrl+C
  2. start, zamknięcie okna terminala; jeśli system nie zdąży przywrócić DNS, użyj `restore` i opisz to w README
  3. start, zabicie procesu, `restore`
  4. start, zabicie procesu, ponowny start, Ctrl+C
- [ ] **Decyzje:** czego nie gwarantuje sprzątanie przy zamykaniu programu.

## Zadanie 11: Pomiary

**Pliki:** w testach: `bench/DomainLookupBenchmark`, `bench/CacheBenchmark`, `bench/TrieDomainSet`, `bench/LoadTest`; wyniki w `docs/pomiary.md`.

- [ ] **Test poprawności:** `TrieDomainSet` daje te same odpowiedzi co `HashDomainSet` dla 10 000 losowych nazw. Dopiero wtedy porównujemy szybkość.
- [ ] **JMH, wyszukiwanie:** 100 tys., 500 tys. i 1 mln domen, trafienia i pudła, czas oraz zajęta pamięć.
- [ ] **JMH, cache:** 1, 4 i 16 wątków.
- [ ] **Test obciążenia przez UDP z `FakeUpstream`:** mediana i p99 osobno dla blokady, cache i przekazania. Potem wątki wirtualne i pula 50 zwykłych wątków przy opóźnieniu 50 ms. `DnsServer` dostaje w tym celu konstruktor z `ExecutorService`.
- [ ] **Warunki:** 5 powtórzeń po rozgrzewce, bez innych obciążających programów; zapisz procesor, pamięć, wersję Javy i polecenia. Generator działa na tym samym komputerze, co trzeba opisać jako ograniczenie.
- [ ] **Wnioski:** opisz, co wyniki potwierdzają, a czego nie. Jeśli trie lub zwykłe wątki wygrają, napisz to wprost.

## Zadanie 12: README i przygotowanie do rozmowy

**Pliki:** `README.md`, uzupełnienie `docs/decyzje.md`.

- [ ] **README:** co to jest, zrzut panelu bez prywatnych domen, schemat drogi zapytania, szybki start na 5454, pełny start, `restore`, polecenie ratunkowe bez Javy, tabela pomiarów, ograniczenia (szyfrowany DNS, YouTube, zmiana sieci, brak nazwy programu).
- [ ] **Sprawdzenie:** wykonaj instrukcję dosłownie w nowej kopii folderu; wszystkie testy przechodzą.
- [ ] **Rozmowa:** w `docs/decyzje.md` dodaj opis projektu na 60 sekund oraz listę pytań do przećwiczenia.
