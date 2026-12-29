# Pomiary

**Warunki:** 29 grudnia 2026, AMD Ryzen 5 5600X (6 rdzeni, 12 wątków), 16 GB RAM, Windows 10 Pro, Temurin 25.0.5.1. Inne programy, np. przeglądarka, nie były specjalnie zamykane.

**Jak powtórzyć** (kilka minut, bez zmian w ustawieniach Windows):

```powershell
powershell -ExecutionPolicy Bypass -File scripts\measure.ps1
```

## 1. HashSet czy drzewo domen (trie)?

Średni czas jednego sprawdzenia w nanosekundach, JMH, 2 procesy po 5 pomiarów po rozgrzewce. ± to 99,9% przedział ufności. Niższy wynik jest lepszy.

| Domen | Nazwa z listy: HashSet | Nazwa z listy: trie | Spoza listy: HashSet | Spoza listy: trie |
|---|---|---|---|---|
| 100 tys. | **98 ± 7** | 120 ± 14 | 105 ± 4 | **89 ± 5** |
| 500 tys. | 226 ± 52 | 206 ± 31 | 124 ± 4 | **95 ± 2** |
| 1 mln | 319 ± 84 | **194 ± 23** | 133 ± 3 | **103 ± 5** |

Pogrubienie oznacza, że przedziały się nie pokrywają.

Zajęta pamięć (jeden pomiar po odśmiecaniu):

| Domen | HashSet | trie |
|---|---|---|
| 100 tys. | **11,7 MB** | 13,4 MB |
| 500 tys. | **53,6 MB** | 67,6 MB |
| 1 mln | **105,3 MB** | 134,0 MB |

**Wniosek:** trie jest szybsze dla nazw spoza listy, a tych jest najwięcej, i dla trafień przy milionie domen. HashSet wygrywa w trafieniach przy 100 tys. domen i zajmuje o 13–22% mniej pamięci. Zostajemy przy HashSet, bo różnica to najwyżej kilkadziesiąt nanosekund przy naszej liście, a obsługa całego zapytania trwa około 54 000 ns. Kod jest też prostszy.

## 2. Czas odpowiedzi

Jeden klient przez UDP. W tabelach 2 i 3 podajemy mediany z 5 powtórzeń po 1 s, po rozgrzewce.

| Droga zapytania | Mediana | p99 |
|---|---|---|
| blokada | 0,054 ms | 0,073 ms |
| cache | 0,054 ms | 0,072 ms |
| przekazanie | 0,204 ms | 0,281 ms |

**Wniosek:** blokada i cache kosztują tyle samo, bo prawie cały czas zajmuje przesłanie pakietu. Przekazanie wypada tu tak dobrze tylko dlatego, że serwer nadrzędny jest udawany i odpowiada od razu. Prawdziwe pytania przez telefon trwały zwykle 25–60 ms i to jest rzeczywisty zysk z cache.

Przy 32 klientach naraz serwer obsłużył około **66 tys.** zapytań na sekundę z cache lub zablokowanych i **40 tys.** przekazanych. Nie zgubił żadnego.

## 3. Wątki wirtualne czy pula?

200 klientów naraz, każde pytanie przekazywane do serwera, który odpowiada po 50 ms.

| Wątki serwera | Zapytania/s | Mediana | p99 |
|---|---|---|---|
| pula 50 | 969 | 204,6 ms | 207,1 ms |
| pula 200 | 3826 | 51,0 ms | 55,1 ms |
| wirtualne | 3808 | 51,0 ms | 56,7 ms |

**Wniosek:** pula 50 wątków jest wąskim gardłem: 50 wątków / 0,05 s daje najwyżej 1000 zapytań na sekundę. Wątki wirtualne **nie są szybsze** od dobrze dobranej puli. Ich zaleta jest inna: nie trzeba zgadywać rozmiaru.

## 4. Czy jedna blokada w cache przeszkadza?

Odczyty trafione w pełnym cache (10 000 wpisów), JMH. Wyższy wynik jest lepszy.

| Wątki | Odczyty na sekundę |
|---|---|
| 1 | 8,8 mln ± 0,5 |
| 4 | 3,9 mln ± 0,3 |
| 16 | 3,9 mln ± 0,2 |

**Wniosek:** tak, blokada jest widoczna. Więcej wątków daje łącznie ponad dwa razy mniej odczytów, bo czekają na siebie. To jednak wciąż około 60 razy więcej, niż przyjmuje cały serwer, więc nie jest wąskim gardłem.

## Czego te pomiary nie pokazują

- Klienci, serwer i udawany internet działały na jednym komputerze i dzieliły procesor. Wyniki obciążenia zaniżają możliwości serwera i nie obejmują prawdziwej sieci.
- Domeny są sztuczne, zbudowane podobnie do prawdziwej listy.
- Test w tabeli 3 nie mierzy pamięci zajętej przez wątki.
- Sprawdziliśmy tylko jedną, prostą wersję trie. Lepsza mogłaby zajmować mniej pamięci.
