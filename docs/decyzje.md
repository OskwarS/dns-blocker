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

**Odrzucone:** przeglądanie całej listy, bo czas rósłby razem z nią. Sprawdzanie końcówki tekstu (`endsWith`), bo `badads.example.com` też kończy się na `ads.example.com`, a to inna domena. Drzewo (trie) porównamy z `HashSet` w zadaniu 11.

**Pytanie: jak rośnie czas przy większej liście?**
Liczba kroków zależy od liczby części nazwy, zwykle 2–5, a nie od rozmiaru listy. Większy zbiór może jednak gorzej mieścić się w pamięci podręcznej procesora, dlatego to zmierzymy.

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
