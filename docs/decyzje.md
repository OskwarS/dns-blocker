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
