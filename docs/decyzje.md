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
