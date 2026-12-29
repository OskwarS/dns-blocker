# Decyzje projektowe

Każdy wpis: co wybraliśmy, co odrzuciliśmy i dlaczego, oraz o co może zapytać rekruter.

## 1. Własny parser DNS

**Wybór:** sami czytamy bajty komunikatu, według RFC 1035.

**Odrzucone:** biblioteka dnsjava. W produkcji byłaby rozsądnym wyborem, ale ukryłaby protokół, który ten projekt ma pokazać.

**Pytanie: skąd wiesz, że parser jest poprawny?**
Testy porównują go z pakietami zapisanymi bajt po bajcie. Osobne testy obejmują uszkodzone pakiety, a test losowy podaje 100 000 pakietów i sprawdza, że jedynym możliwym błędem jest `MalformedPacketException`. To nie dowodzi pełnej poprawności, ale wychwytuje wyjście poza tablicę i zawieszenie.

## 2. Wskaźniki kompresji tylko wstecz

**Wybór:** nazwa w pakiecie może się kończyć wskaźnikiem na wcześniejsze miejsce, żeby nie powtarzać np. `example.com`. Przyjmujemy tylko skok przed początek czytanego właśnie fragmentu.

**Odrzucone:** licznik skoków z limitem. Też działa, ale limit jest umowny. Przy skokach wyłącznie wstecz pozycja stale maleje, więc pętla jest niemożliwa.

**Pytanie: co zrobi złośliwy pakiet?**
Wskaźnik na samego siebie zawiesiłby naiwny parser w nieskończonej pętli. U nas kończy się wyjątkiem.

## 3. Wyjątek sprawdzany dla uszkodzonego pakietu

**Wybór:** `MalformedPacketException` dziedziczy po `Exception`, więc kompilator wymusza jego obsługę.

**Odrzucone:** pozwolenie na `ArrayIndexOutOfBoundsException`. Nie dałoby się odróżnić złego pakietu od błędu w naszym kodzie.

**Pytanie: czemu nie wyjątek niesprawdzany?**
Zły pakiet z sieci to normalna sytuacja, a nie błąd programisty. Serwer musi na nią odpowiedzieć.

## 4. Blokada zwraca 0.0.0.0, a nie NXDOMAIN

**Wybór:** dla typu A odpowiadamy `0.0.0.0`, dla AAAA `::`, a dla innych typów pustą odpowiedzią bez błędu.

**Odrzucone:** NXDOMAIN, czyli „taka domena nie istnieje”. To też działa, ale oznacza brak całej nazwy dla każdego typu, a część programów reaguje na to ponawianiem lub szukaniem innej nazwy. Odrzuciliśmy też `127.0.0.1`: program łączyłby się wtedy z tym, co akurat działa na naszym komputerze.

**Pytanie: czemu TTL wynosi tylko 60 sekund?**
Windows i przeglądarka zapamiętują odpowiedź. Po dodaniu domeny do wyjątków stary wynik zniknie najpóźniej po około minucie.

## 5. Zapamiętujemy położenie rekordów, nie ich treść

**Wybór:** `RecordInfo` mówi, gdzie w pakiecie leży TTL i dane. Oryginalne bajty zostają bez zmian.

**Odrzucone:** zamiana całej odpowiedzi na obiekty i ponowny zapis. Trzeba by znać format każdego typu rekordu, a przeniesienie danych zepsułoby wskaźniki kompresji, bo te liczą pozycję od początku pakietu.

**Pytanie: co z typami rekordów, których nie znacie?**
Przechodzą bez zmian. Do pominięcia rekordu wystarczy jego długość.

## 6. Wątek wirtualny na zapytanie

**Wybór:** jeden zwykły wątek na gniazdo odbiera pakiety, a każde zapytanie dostaje własny wątek wirtualny.

**Odrzucone:** pętla zdarzeń (NIO), bo rozbija prostą kolejność kroków na wiele zdarzeń. Pula zwykłych wątków, bo przy 50 wątkach 51. zapytanie musi czekać, aż któreś się skończy.

**Pytanie: co się dzieje, gdy wątek wirtualny czeka na sieć?**
Java odkłada go na bok, a wątek systemowy zajmuje się innym zapytaniem. Dlatego 200 zapytań po 200 ms kończy się w teście poniżej 2 s, a nie po 40 s.

**Pytanie: czemu odbieranie działa na zwykłym wątku?**
Są tylko dwa takie wątki i żyją tyle co program, więc wątek wirtualny nic by tu nie dał.

## 7. Losowy port i identyfikator

**Wybór:** każda próba używa nowego gniazda z losowym portem i losowego identyfikatora z `SecureRandom`. Sprawdzamy nadawcę, identyfikator i pytanie.

**Odrzucone:** przekazywanie identyfikatora klienta. Ma tylko 16 bitów, więc przy stałym porcie da się go odgadnąć i podrzucić fałszywy adres.

**Pytanie: co z pakietem, który się nie zgadza?**
Pomijamy go i czekamy dalej, ale limit 2 s liczy się dla całej próby. Śmieciowe pakiety nie przedłużą więc czekania.

## 8. Kopiowanie bufora

**Wybór:** przed przekazaniem zapytania do wątku wirtualnego kopiujemy je z bufora odbiorczego.

**Pytanie: co by się stało bez kopii?**
Następny pakiet nadpisałby bufor, gdy poprzedni wątek jeszcze go czyta. Klient dostałby czasem odpowiedź na cudze pytanie, i to tylko pod obciążeniem.

## 9. HashSet i sprawdzanie domen nadrzędnych

**Wybór:** domeny leżą w `HashSet`. Dla `a.ads.example.com` sprawdzamy kolejno `a.ads.example.com`, `ads.example.com`, `example.com` i `com`.

**Odrzucone:** przeglądanie całej listy, bo czas rósłby razem z nią. Sprawdzanie końcówki tekstu (`endsWith`), bo `badads.example.com` też kończy się na `ads.example.com`, a to inna domena. Drzewo (trie) porównuje punkt 33.

**Pytanie: jak rośnie czas przy większej liście?**
Liczba kroków zależy od liczby części nazwy, zwykle 2–5, a nie od rozmiaru listy. Czas i tak trochę rośnie, prawdopodobnie dlatego, że większy zbiór gorzej mieści się w pamięci podręcznej procesora. Liczby są w [pomiary.md](pomiary.md).

## 10. Zbiór bez blokad

**Wybór:** zbiór wypełniamy przed startem serwera i nigdy później nie zmieniamy. Pole jest `final`.

**Odrzucone:** `ConcurrentHashMap`. Jest potrzebny, gdy ktoś zapisuje podczas odczytu, a u nas nikt nie zapisuje.

**Pytanie: czy zwykły `HashSet` jest bezpieczny dla wielu wątków?**
Do samego odczytu tak, jeśli wątki dostały go już w pełni zbudowanego. Gwarantuje to pole `final` ustawione w konstruktorze.

## 11. Nieufność wobec pobranej listy

**Wybór:** plik zastępuje poprzednią kopię dopiero, gdy ma co najmniej 1000 domen. Zapisujemy go obok i podmieniamy gotowy.

**Odrzucone:** zaufanie kodowi 200. Sieć z logowaniem potrafi zwrócić z tym kodem stronę HTML zamiast listy.

**Pytanie: czemu limit czasu obejmuje całe pobieranie?**
Serwer może zacząć odpowiadać i zamilknąć. Bez takiego limitu bloker czekałby przy starcie bez końca.

## 12. Cache zmniejsza TTL

**Wybór:** przy odczycie odejmujemy od TTL czas, który odpowiedź spędziła w cache. Wpis wygasa z najkrótszym TTL spośród swoich rekordów.

**Odrzucone:** zwracanie pierwotnego TTL. Odpowiedź po 200 z 300 sekund znowu dostałaby 300, więc Windows trzymałby stary adres dłużej, niż pozwolił właściciel domeny.

**Pytanie: czy zapamiętujecie też „nie ma takiej domeny”?**
Tak, na czas podany w rekordzie SOA (RFC 2308). Błędów serwera nie zapisujemy, bo chwilowa awaria trwałaby wtedy dłużej niż naprawdę.

## 13. LRU i jedna blokada

**Wybór:** `LinkedHashMap` w kolejności użycia i jeden `ReentrantLock`. Powyżej 10 000 wpisów znika najdawniej używany.

**Odrzucone:** `ConcurrentHashMap`, bo nie pamięta kolejności użycia. Do LRU potrzebna byłaby druga struktura i pilnowanie zgodności obu.

**Pytanie: czemu blokada jest potrzebna nawet przy odczycie?**
W tym trybie `get` przesuwa wpis na koniec listy, czyli zmienia strukturę. Dwa równoczesne odczyty bez blokady mogłyby ją uszkodzić.

**Pytanie: czy blokada nie spowalnia?**
Trzymamy ją tylko na czas znalezienia wpisu. Kopiowanie i poprawianie TTL dzieje się poza nią. Wpływ pokazuje punkt 35.

## 14. Co jest kluczem

**Wybór:** nazwa, typ, klasa, obecność EDNS oraz flagi DO i CD.

**Pytanie: czemu nie sama nazwa?**
Ta sama nazwa ma różne odpowiedzi dla IPv4 i IPv6. Klient bez EDNS nie może z kolei dostać rekordu OPT, a klient z flagą DO oczekuje podpisów DNSSEC.

## 15. Znane ograniczenie: równoczesne takie same pytania

Dwa jednakowe zapytania, które przyjdą, zanim nadejdzie pierwsza odpowiedź, oba trafią do serwera nadrzędnego. Można je łączyć w jedno, ale przy jednym komputerze zysk jest mały, a kod trudniejszy.

## 16. TCP obok UDP

**Wybór:** gdy odpowiedź nie mieści się w limicie klienta, wysyłamy po UDP samo pytanie z flagą TC. Klient ponawia je po TCP, które też obsługujemy.

**Odrzucone:** samo UDP. Domeny z dużymi odpowiedziami przestałyby działać. Samo TCP też odpada, bo klienci pytają najpierw po UDP, a otwarcie połączenia kosztuje dodatkową wymianę pakietów.

**Pytanie: po co dwa bajty długości przed komunikatem w TCP?**
UDP zachowuje granice pakietów, a TCP to ciągły strumień bajtów. Jeden odczyt może zwrócić pół komunikatu albo półtora, więc trzeba wiedzieć, gdzie komunikat się kończy.

## 17. Limit równoczesnych zapytań

**Wybór:** semafor z 1000 miejsc, wspólny dla UDP i TCP. Bez wolnego miejsca zapytanie odrzucamy od razu i liczymy.

**Odrzucone:** czekanie na miejsce. Kolejka rosłaby bez końca, a klient i tak by zrezygnował, zanim dostanie odpowiedź.

**Pytanie: po co limit, skoro wątki wirtualne są tanie?**
Tani jest wątek, ale nie to, czego używa: każde zapytanie do serwera nadrzędnego zajmuje gniazdo, port i bufor. Bez limitu zepsuty program mógłby wyczerpać porty całego komputera.

**Pytanie: czemu miejsce w TCP zajmuje zapytanie, a nie połączenie?**
Klient może trzymać otwarte połączenie i nic nie pisać. Zajmowałby wtedy miejsce za darmo. Bezczynne połączenie zamykamy po 10 s.

**Ograniczenie:** samych otwartych połączeń TCP nie limitujemy. Nasłuchujemy tylko na tym komputerze, więc mógłby to wykorzystać jedynie program już na nim działający.

## 18. Jedna blokada na całe statystyki

**Wybór:** liczniki, ranking i historia zmieniają się razem, pod jednym `ReentrantLock`. Odczyt kopiuje dane pod blokadą, a sortuje już poza nią.

**Odrzucone:** `LongAdder` dla liczników, choć tak zakładał plan. Jest szybszy, gdy wiele wątków tylko zwiększa licznik. U nas każdy zapis i tak bierze blokadę dla historii, więc nic by nie przyspieszył. Panel mógłby za to pokazać liczbę zapytań niepasującą do rankingu.

**Pytanie: gdzie więc używacie `LongAdder`?**
Przy liczbie odrzuconych zapytań w `DnsServer`. To osobny licznik, który nie musi się z niczym zgadzać.

## 19. Bufor cykliczny

**Wybór:** tablica na 1000 wpisów. Wpis numer `n` trafia na pozycję `n % 1000`, więc nowy nadpisuje najstarszy.

**Odrzucone:** lista z usuwaniem pierwszego elementu. W `ArrayList` każde usunięcie przesuwa wszystkie pozostałe.

**Pytanie: ile pamięci zajmą statystyki po tygodniu?**
Tyle samo co po godzinie dużego ruchu. Historia ma 1000 wpisów, a ranking najwyżej 10 000 domen.

## 20. Mediana i p99 zamiast średniej

**Wybór:** mediana i 99. percentyl z ostatnich 1000 zapytań. P99 = 80 ms znaczy, że 99% zapytań trwało najwyżej 80 ms.

**Odrzucone:** średnia. Przy 98 odpowiedziach po 1 ms i dwóch po 2000 ms wynosi 41 ms, choć żadne zapytanie tyle nie trwało. Mediana pokazuje typowe 1 ms, a p99 ujawnia te 2000 ms.

**Pytanie: czemu nie z całej historii?**
Trzeba by pamiętać wszystkie czasy albo przyjąć przybliżenie, np. histogram. Ostatnie 1000 mówi też więcej o tym, co dzieje się teraz.

**Ograniczenie:** mierzymy przygotowanie odpowiedzi, bez czasu w kolejce gniazda i samej wysyłki. Czas widziany przez klienta jest w [pomiary.md](pomiary.md).

## 21. Panel bez biblioteki i bez WebSocket

**Wybór:** `HttpServer` z JDK i zwykły JavaScript. Strona co sekundę pobiera `/api/stats`.

**Odrzucone:** Spring, bo pokazuje go już inny projekt, a tu potrzebujemy kilku adresów. WebSocket, bo dla jednej karty na tym samym komputerze jedno małe zapytanie na sekundę wystarcza, a kod po obu stronach jest prostszy.

**Pytanie: co, gdy odpowiedź trwa dłużej niż sekundę?**
Następne pobranie planujemy dopiero po zakończeniu poprzedniego, więc zapytania się nie nakładają.

## 22. Kto może czytać panel

**Wybór:** nasłuch tylko na `127.0.0.1`, sprawdzanie nagłówka `Host` i same metody GET.

**Pytanie: po co sprawdzać `Host`, skoro panel jest tylko lokalny?**
Obca strona może ustawić swoją domenę na adres `127.0.0.1` (DNS rebinding). Przeglądarka uzna wtedy panel za część tej strony i pozwoli jej odczytać historię domen. Wyśle jednak w `Host` nazwę obcej domeny, więc odpowiadamy 403.

**Pytanie: czy nazwa domeny może wstrzyknąć kod na stronę?**
Może zawierać dowolne bajty, także `<script>`. Dlatego wstawiamy ją przez `textContent`, a nagłówek Content-Security-Policy blokuje kod spoza naszych plików.

## 23. Wykrywanie szyfrowanego DNS

**Wybór:** strona odwołuje się do jednorazowej nazwy `<token>.check.dnsblocker.test`. Jeśli bloker zobaczył to zapytanie, przeglądarka z niego korzysta.

**Odrzucone:** czytanie ustawień przeglądarek z dysku. Każda ma inny format, a my sprawdzamy to, co naprawdę ważne: czy zapytanie dotarło.

**Pytanie: czemu token jest za każdym razem inny?**
Stałą nazwę przeglądarka lub Windows mogłyby mieć w cache. Zapytanie by wtedy nie wyszło i wynik byłby fałszywy.

**Sprawdzone na żywo:** przeglądarka wbudowana w aplikację Claude; w Edge blokowanie potwierdził autor.

**Ograniczenie w Firefoksie:** gdy szyfrowany DNS odpowie „nie ma takiej nazwy”, Firefox może zapytać jeszcze zwykły DNS (tryb „najpierw szyfrowany”). Bloker zobaczy wtedy nazwę testową, choć zwykłe strony go omijają. Dlatego panel w Firefoksie prosi o sprawdzenie ustawień.

**Ograniczenie:** wynik dotyczy tylko przeglądarki, w której otwarto panel. Bloker wykrywa obejście, ale go nie uniemożliwia.

## 24. Najpierw zapis, potem zmiana

**Wybór:** stare ustawienia DNS trafiają na dysk, zanim zmienimy pierwszą kartę. Plik usuwamy dopiero po sprawdzeniu, że przywrócenie się udało.

**Odrzucone:** trzymanie ich tylko w pamięci. Po zabiciu procesu albo zaniku prądu nie byłoby wiadomo, co przywrócić. Tę samą zasadę stosują bazy danych (write-ahead log).

**Pytanie: czemu nie wystarczy sprzątanie przy Ctrl+C?**
Zabity proces nie wykona już żadnego kodu. Sprzątanie to wygodna droga, a plik to zabezpieczenie.

**Pytanie: po co `force(true)`?**
System może trzymać zapis w pamięci jeszcze przez jakiś czas. Po zaniku prądu zmiana DNS mogłaby przetrwać, a plik ze starymi ustawieniami nie.

## 25. Brak zapasowego serwera DNS

**Wybór:** karta dostaje tylko `127.0.0.1` i `::1`.

**Odrzucone:** dopisanie np. `8.8.8.8` jako drugiego serwera. Windows mógłby z niego skorzystać także wtedy, gdy bloker działa, i część reklam by wróciła. Ceną jest brak nazw po zabiciu procesu, aż do przywrócenia.

## 26. Blokada pliku zamiast pliku z numerem procesu

**Wybór:** działający bloker trzyma blokadę pliku (`FileLock`). Drugi jej nie dostanie i odmówi startu.

**Odrzucone:** plik z numerem procesu. Po awarii zostaje na dysku, a Windows może nadać ten sam numer innemu programowi.

**Pytanie: czemu drugi egzemplarz jest groźny?**
Zobaczyłby plik stanu, uznał go za ślad awarii i przywrócił DNS pod działającym blokerem. Blokadę system zwalnia sam, gdy proces się kończy, także zabity.

## 27. Ctrl+C w trakcie startu

**Wybór:** metody `synchronized` i flaga `closed`.

**Pytanie: co mogłoby pójść źle?**
Sprzątanie działa w osobnym wątku. Mogłoby się skończyć, zanim główny wątek zmieni DNS, i wtedy komputer zostałby z ustawieniami wskazującymi na wyłączony program. Teraz sprzątanie czeka na trwającą zmianę, a późniejszą blokuje.

## 28. Karta odłączona w trakcie pracy

**Wybór:** karty rozpoznajemy po identyfikatorze i przywracamy je także wtedy, gdy są odłączone. Jeśli się nie uda, plik stanu pamięta tylko te karty.

**Pytanie: skąd ten przypadek?**
Z życia: internet z telefonu przez USB to osobna karta, która znika po odłączeniu kabla. Windows pamięta jej ustawienia, więc bez przywrócenia wróciłaby później z `127.0.0.1` i bez internetu.

**Pytanie: co, jeśli użytkownik sam zmieni DNS w trakcie działania?**
Szanujemy to, osobno dla IPv4 i IPv6: wpisane przez niego serwery zostają. Wyjątek to przejście na tryb automatyczny, gdy wcześniej serwery były ręczne. Wygląda tak samo jak przywracanie przerwane w połowie, więc wpisujemy zapisane serwery.

## 29. PowerShell zamiast wywołań systemu wprost

**Wybór:** zmiany robi `Set-DnsClientServerAddress`, a pojedynczą kartę czytamy przez `reg.exe`.

**Odrzucone:** wywołania funkcji Windows przez Foreign Function & Memory API. Byłyby szybsze, ale to dużo trudnego kodu dla czegoś, co dzieje się dwa razy na uruchomienie.

**Pytanie: skąd wiadomo, czy DNS był ustawiony ręcznie, czy automatycznie?**
Zwykłe polecenie pokazuje tylko używane adresy. W rejestrze są osobno `NameServer` (wpisane ręcznie) i `DhcpNameServer` (z sieci). Pomylenie ich na stałe wpisałoby do karty adres DNS jednej sieci i w innej internet by nie działał.

## 30. Polecenia uruchamiane jako administrator

**Pytanie: jak bronisz się przed wstrzyknięciem polecenia?**
Plik stanu może zmienić zwykły program, a my działamy z wyższymi uprawnieniami. Dlatego identyfikator karty musi być poprawnym GUID, a serwer poprawnym adresem IP. Nazwa karty nigdy nie trafia do polecenia. Programy systemu wywołujemy pełną ścieżką.

**Ograniczenie:** kto może podmienić plik `.jar`, ten i tak uruchomi swój kod. Pełna ochrona wymagałaby instalacji w folderze dostępnym tylko dla administratora.

## 31. DNS zmieniamy na końcu, a przywracamy na początku

**Wybór:** kolejność startu to: naprawa po awarii, lista, porty, próbne zapytanie, zmiana DNS. Zamykanie zaczyna się od przywrócenia DNS.

**Pytanie: po co próbne zapytanie?**
Otwarty port nie znaczy, że serwer nadrzędny odpowiada. Pytamy o `example.com` przez własny serwer, po IPv4 i IPv6. Bez poprawnej odpowiedzi Windows zostaje przy starych ustawieniach.

**Pytanie: skąd serwery nadrzędne, skoro Windows będzie pytał nas?**
Czytamy je przed zmianą. Adresów pętli zwrotnej nie przyjmujemy, bo bloker pytałby sam siebie bez końca.

**Ograniczenie:** po przejściu do innej sieci w trakcie działania bloker nadal pyta serwery z chwili startu. Trzeba go uruchomić ponownie.

## 32. Czego nie gwarantuje sprzątanie przy zamykaniu

**Sprawdzone na Windows 10 (29 grudnia 2026):**

| Zakończenie | Czy DNS wrócił sam | Co naprawia |
|---|---|---|
| Ctrl+C | tak, ustawienia kart takie same jak przed startem | nic nie trzeba |
| zamknięcie okna krzyżykiem | nie | `restore` |
| zabicie procesu | nie | ponowny `start` |

Próbę z Ctrl+C powtórzyliśmy po poprawkach z recenzji (punkt 36): DNS wrócił, a program skończył się po 1,6 s. Prób z krzyżykiem i zabiciem procesu nie powtarzaliśmy.

**Pytanie: czemu shutdown hook nie wystarczy?**
Zabity proces nie wykonuje już żadnego kodu. Po zamknięciu okna program znika prawie od razu: w próbach recenzenta hook nie zdążył nic zapisać, a my musielibyśmy jeszcze uruchomić PowerShell. Wyłączenia Windows w trakcie pracy nie sprawdzaliśmy, ale trzeba się spodziewać tego samego. Dlatego poprawność opiera się na pliku zapisanym przed zmianą, a hook jest tylko wygodą.

**Odrzucone:** osobny proces-strażnik, który przywracałby DNS po śmierci blokera. Jego też można zabić, więc plik i tak byłby potrzebny.

## 33. HashSet mimo szybszego trie

**Wybór:** zostajemy przy `HashSet`, choć w części pomiarów trie wygrywa. Liczby są w [pomiary.md](pomiary.md).

**Pytanie: skoro trie jest szybsze dla większości zapytań, czemu go nie używasz?**
Przy 100 tys. domen różnica to kilkanaście nanosekund z około 54 tysięcy na całe zapytanie, czyli niezauważalna. HashSet zajmuje mniej pamięci i ma kilka linii kodu. Przy milionie domen albo wyszukiwaniu bez sieci wróciłbym do tej decyzji.

**Pytanie: na co trzeba uważać w takim pomiarze?**
`String` zapamiętuje swój hash. Powtarzanie tych samych obiektów dałoby HashSet darmowe liczenie, więc pomiar za każdym razem tworzy nową nazwę, tak jak serwer.

## 34. Wątki wirtualne nie są szybsze

**Pytanie: co dają wątki wirtualne, skoro pula 200 wątków ma ten sam wynik?**
Nie przyspieszają pojedynczego zapytania. Wątek czekający na sieć jest tani, więc nie trzeba dobierać rozmiaru puli. Pula 50 wątków ograniczyła serwer do około 1000 zapytań na sekundę, a przy innym opóźnieniu ten limit byłby inny.

**Pytanie: czy w takim razie nie potrzeba żadnego limitu?**
Potrzeba, dlatego jest `Semaphore` na 1000 zapytań. Chroni pamięć i gniazda, a nie liczbę wątków.

## 35. Jedna blokada w cache zostaje

**Wybór:** `LinkedHashMap` z jedną blokadą.

**Pytanie: pomiar pokazał, że blokada spowalnia. Czemu jej nie usuniesz?**
Cache z blokadą wytrzymuje około 3,9 mln odczytów na sekundę, a cały serwer około 66 tysięcy zapytań. Przyspieszanie cache nic by nie zmieniło. Gdyby stał się wąskim gardłem, podzieliłbym go na kilka części z osobnymi blokadami.

## 36. Co znalazła niezależna recenzja

Kod przeczytał osobny agent AI, który nie znał historii projektu. Poważne zgłoszenia najpierw odtworzyliśmy testami, a potem poprawiliśmy.

| Błąd | Skutek | Poprawka |
|---|---|---|
| Przywracanie przerwane po przejściu na tryb automatyczny wyglądało jak zmiana użytkownika | ręczne serwery przepadały, a program zgłaszał sukces | pusta lista nie jest już uznawana za wybór użytkownika |
| Każdy błąd odczytu rejestru oznaczał „karty nie ma” | kasowanie zapisu kart, które nadal wskazują na bloker | karta znika tylko wtedy, gdy nie ma jej na pełnej liście |
| Cofanie nieudanej zmiany pomijało karty wyglądające na niezmienione | spóźniona zmiana mogła zostawić kartę bez działającego DNS | cofamy zawsze wszystkie karty |
| Trzeci serwer nadrzędny nigdy nie był pytany | brak odpowiedzi mimo działającego serwera | pytamy każdy i pamiętamy ostatni działający |

**Pytanie: czemu testy tego nie wykryły?**
Atrapa psuła się tylko tak, jak przewidział autor: cała operacja się udaje albo cała nie. Brakowało awarii w połowie i błędu samego odczytu.
