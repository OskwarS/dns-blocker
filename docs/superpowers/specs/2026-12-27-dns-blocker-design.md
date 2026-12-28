# Lokalny bloker reklam na DNS: projekt

Data: 2026-12-27. Status: zaakceptowany 2026-12-27.

Oznaczenia: **[Ty]** to Twoja decyzja, **[propozycja]** to moja decyzja, którą możesz zmienić.

## 1. Po co

Projekt do CV na stanowisko junior backend. Projekt ze Springiem i PostgreSQL już jest, więc ten pokazuje protokoły sieciowe, współbieżność i wydajność. Sukces oznacza, że:

- bloker naprawdę działa na komputerze autora,
- każdą decyzję da się obronić na rozmowie,
- twierdzenia o wydajności mają pokrycie w powtarzalnych pomiarach.

## 2. Zakres

**Wchodzi [Ty]**

- własny odczyt i budowa pakietów DNS, UDP, cache, blokowanie z listy,
- obsługa wielu zapytań naraz na wątkach wirtualnych,
- pomiary wydajności,
- panel w przeglądarce; liczniki i ostatnie 1000 zapytań tylko w pamięci,
- uruchamianie na żądanie z terminala i przywracanie DNS po Ctrl+C.

**Nie wchodzi**

- szyfrowane połączenie z serwerem nadrzędnym, usługa Windows, zapis historii na dysk **[Ty]**,
- Netty i gotowe biblioteki DNS **[Ty]**,
- reklamy na YouTube, inne urządzenia w sieci **[Ty]**,
- walidacja DNSSEC, zmiana ustawień z poziomu panelu, wykrywanie programu, który pytał **[propozycja]**.

**Czego unikamy:** komputera bez internetu po awarii, historii domen dostępnej dla innych, wyników wydajności bez opisu metody.

## 3. Rozważone podejścia

| Podejście | Zaleta | Koszt |
|---|---|---|
| **A. Czysta Java, wątki wirtualne (wybrane)** | prosty kod czytany z góry na dół | nowsza Java, potrzebny limit zapytań |
| B. Czysta Java, pętla zdarzeń NIO | najgłębsza kontrola, mało zasobów | logika rozbita na zdarzenia, trudniejsze błędy |
| C. Netty i dnsjava | szybki start | biblioteka ukrywa protokół, o którym chcemy opowiadać |

Powód wyboru: obsługa zapytania to głównie czekanie na sieć, a wtedy wątek wirtualny prawie nic nie kosztuje.

## 4. Technologie [propozycja]

- Java 25 LTS. Wątki wirtualne są stabilne od Javy 21. JDK 17 zostaje na komputerze; instalacja nowej wersji wymaga osobnej zgody.
- Maven z wrapperem (`mvnw`), bez globalnej instalacji.
- Program działa bez zewnętrznych bibliotek. JUnit 5 służy tylko do testów, JMH tylko do pomiarów.
- Panel: `HttpServer` z JDK oraz zwykły HTML, CSS i JavaScript.

## 5. Droga zapytania

```
Windows ──UDP──> odbiór ──> wątek wirtualny
                              │ 1. odczytaj pakiet
                              │ 2. domena na liście? ──> odpowiedź blokująca
                              │ 3. jest w cache? ──────> odpowiedź z cache
                              │ 4. zapytaj serwer nadrzędny, zapisz w cache
                              └ 5. odpowiedz i dopisz do statystyk
```

| Część | Odpowiedzialność | Nie wie o |
|---|---|---|
| `protocol` | bajty na obiekty i z powrotem | sieci |
| `blocklist` | pobranie listy, sprawdzenie domeny | DNS jako protokole |
| `cache` | odpowiedzi z terminem ważności | sieci |
| `upstream` | pytanie serwera nadrzędnego | liście i statystykach |
| `server` | gniazda, wątki, kolejność kroków | Windows |
| `stats` | liczniki, ostatnie 1000 zapytań | panelu |
| `panel` | strona i JSON | wnętrzu serwera |
| `windows` | odczyt, zmiana i przywracanie DNS | reszcie programu |

## 6. Zachowanie

### Protokół
- Parser sprawdza granice pakietu, długości (etykieta do 63 bajtów, nazwa do 255) i pętle we wskaźnikach kompresji. Uszkodzony pakiet nie może zatrzymać serwera.
- Gdy odpowiedź nie mieści się w limicie klienta (512 bajtów albo wartość z EDNS), wysyłamy ją skróconą z flagą TC. Klient ponawia wtedy pytanie po TCP, dlatego potrzebny jest też mały serwer TCP na porcie 53 **[propozycja]**.

### Blokowanie [propozycja]
- Domyślna lista: StevenBlack/hosts; adres można zmienić. Obsługujemy format `hosts` i jedną domenę w linii.
- Lista jest pobierana **przed** zmianą DNS i zapisywana na dysku. Gdy pobranie się nie uda, używamy poprzedniej kopii; bez żadnej kopii program nie startuje.
- `HashSet` po wczytaniu się nie zmienia, więc wiele wątków czyta go bez blokad. Sprawdzamy nazwę i kolejne domeny nadrzędne: `a.ads.example.com`, `ads.example.com`, `example.com`, `com`.
- Kopię młodszą niż 24 godziny używamy bez pobierania, żeby nie zużywać transferu z telefonu. Każdy adres listy ma osobną kopię.
- Własny plik wyjątków ma pierwszeństwo przed listą.
- Odpowiedź blokująca: `0.0.0.0` dla A, `::` dla AAAA, pusta odpowiedź dla innych typów, TTL 60 s.

### Cache [propozycja]
- Klucz: nazwa małymi literami, typ, klasa, obecność EDNS oraz flagi DO i CD.
- Limit 10 000 wpisów; usuwamy najdawniej używane (LRU). Struktura: `LinkedHashMap` i jedna blokada. Pomiar pokaże, czy blokada przeszkadza.
- Przy odczycie podmieniamy identyfikator i pytanie oraz zmniejszamy TTL o czas spędzony w cache. Rekord OPT pomijamy, bo jego pole TTL znaczy co innego.
- Odpowiedzi „nie ma takiej domeny” przechowujemy według rekordu SOA. Błędów serwera nie zapisujemy.

### Serwer nadrzędny [propozycja]
- Domyślnie DNS, który karta miała przed startem (tu: telefon). Można podać inny.
- Każde zapytanie ma losowy identyfikator i osobne gniazdo z losowym portem. Sprawdzamy nadawcę, identyfikator i pytanie w odpowiedzi, co utrudnia jej podrobienie.
- Limit 2 s, jedna ponowna próba, potem SERVFAIL.

### Współbieżność
- Nasłuch na `127.0.0.1` i `::1`, po jednym wątku odbierającym na gniazdo UDP. Każde zapytanie dostaje wątek wirtualny.
- Semafor ogranicza liczbę równoczesnych zapytań do 1000. Nadmiar odrzucamy i liczymy; klient DNS sam ponawia pytanie.

### Panel
- `http://127.0.0.1:8080`, port można zmienić. Odświeżanie co sekundę.
- Pokazuje: liczbę zapytań, odsetek zablokowanych i z cache, medianę i p99, najczęściej blokowane domeny, listę na żywo.
- Strona jest tylko do odczytu. Sprawdzamy nagłówek `Host`, żeby obca strona nie odczytała historii przez DNS rebinding. Nazwy domen wstawiamy jako tekst, nigdy jako HTML.
- Liczba różnych domen w rankingu ma limit, żeby pamięć nie rosła bez końca.

## 7. Ustawienia Windows

Polecenia:

| Polecenie | Działanie | Administrator |
|---|---|---|
| `start` | pełne uruchomienie ze zmianą DNS | tak |
| `start --no-system-dns --port 5454` | tryb do nauki i testów, nie zmienia Windows | nie |
| `restore` | przywraca DNS z zapisanego pliku | tak |
| `check` | pokazuje port 53, karty sieciowe i ich DNS | nie |

Kolejność startu:

1. Jeśli istnieje plik stanu po awarii, najpierw przywróć z niego ustawienia.
2. Wczytaj listę i otwórz porty. Zajęty port 53: pokaż, który proces go używa, i zakończ bez zmian.
3. Wyślij do siebie zapytanie próbne przez całą drogę.
4. Zapisz do pliku stan każdej zmienianej karty: automatyczny czy ręczny, osobno dla IPv4 i IPv6.
5. Dopiero teraz ustaw `127.0.0.1` i `::1` oraz wyczyść cache DNS w Windows.

Przy Ctrl+C najpierw przywracamy DNS, a dopiero potem zamykamy serwer. Plik stanu usuwamy po sprawdzeniu, że przywrócenie się udało.

Zmieniamy tylko aktywne karty, które mają prawdziwy serwer DNS. Obecnie jest to Wi-Fi z automatycznym DNS. „Ethernet 2” jest aktywny, ale ma tylko puste adresy domyślne Windows (`fec0:…`). „Ethernet” jest odłączony i ma DNS wpisany ręcznie, więc go nie ruszamy.

**Nie ustawiamy zapasowego DNS.** Windows mógłby z niego skorzystać i ominąć bloker. Ceną jest brak nazw po zabiciu procesu, aż do `restore`. README poda też polecenie ratunkowe PowerShell, które działa bez Javy.

**Znane ograniczenia:** po zabiciu procesu lub zaniku prądu Ctrl+C się nie wykona; po zmianie sieci lub podłączeniu nowej karty trzeba uruchomić bloker ponownie.

## 8. Szyfrowany DNS w przeglądarce

- Na `use-application-dns.net` odpowiadamy NXDOMAIN. Firefox w trybie domyślnym traktuje to jako prośbę o niewłączanie szyfrowanego DNS.
- Ręcznie włączonego szyfrowanego DNS nie obejdziemy. Panel go wykryje: strona odwoła się do losowej nazwy w `check.dnsblocker.test`, a serwer sprawdzi, czy zobaczył takie zapytanie. Jeśli nie, panel pokaże ostrzeżenie i instrukcję.

## 9. Testy

- Kod powstaje razem z testami, najpierw test. Dotyczy to zwłaszcza parsera, cache i dopasowania domen.
- Parser: prawdziwe pakiety zapisane jako bajty, pakiety złośliwe (pętla, ucięcie) i losowe bajty.
- Całość: fałszywy serwer nadrzędny na localhost, który umie się spóźnić, milczeć i odpowiedzieć z błędnym identyfikatorem. Testy nie potrzebują internetu.
- Windows: logika testowana na atrapie. Prawdziwą zmianę DNS sprawdzamy ręcznie i dopiero po osobnej zgodzie.

## 10. Pomiary

| Pytanie | Porównanie |
|---|---|
| Czy `HashSet` to dobry wybór? | `HashSet` i trie: czas i pamięć przy 100 tys., 500 tys. i 1 mln domen |
| Co dają wątki wirtualne? | wątki wirtualne i pula 50 zwykłych wątków, serwer nadrzędny spóźniony o 50 ms |
| Ile daje cache? | mediana i p99: blokada, cache, przekazanie |
| Czy blokada w cache przeszkadza? | przepustowość przy 1, 4 i 16 wątkach |

Do README trafiają sprzęt, wersja Javy, sposób pomiaru i wyniki, także te niekorzystne dla naszych wyborów.

## 11. Kolejność prac

Każdy etap kończy się czymś, co działa i da się pokazać:

1. Parser i testy.
2. Serwer przekazujący zapytania na porcie 5454.
3. Lista blokowanych domen.
4. Cache.
5. Limity, timeouty, TCP.
6. Statystyki i panel.
7. Bezpieczna zmiana DNS w Windows.
8. Pomiary i README.

Po każdym etapie dopisujemy do `docs/decyzje.md`: co wybraliśmy, co odrzuciliśmy i jakie pytanie może zadać rekruter.

## 12. Dla wykonawcy

Do swobodnej decyzji zostają: nazwy klas, wygląd panelu, format pliku stanu i dokładny podział testów.
