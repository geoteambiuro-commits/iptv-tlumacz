# IPTV Tłumacz — Android i Android TV

Odtwarzacz IPTV z polskim tłumaczeniem na żywo (napisy albo lektor) przez Google Gemini.

    strumień IPTV → ExoPlayer → dźwięk (strumień 100 ms) → Gemini Live → napisy PL / lektor PL

## Listy kanałów

Aplikacja obsługuje dowolną liczbę list i przełączanie między nimi (dotknij nazwy listy
na górnym pasku albo ikony ☰):

- **Xtream Codes** — adres serwera (z portem), login i hasło od dostawcy. Kategorie w kolejności
  dostawcy, program TV pobierany automatycznie, data ważności konta i liczba urządzeń.
  Format strumienia: automatycznie / TS / HLS.
- **Link M3U** — adres playlisty. Link Xtream (`get.php?username=…&password=…`) jest rozpoznawany
  automatycznie i zapisywany jako konto Xtream.
- **Plik M3U** — plik `.m3u`/`.m3u8` z pamięci urządzenia; aplikacja zapisuje jego kopię.
- **Portal MAC (Stalker / MAG)** — adres portalu (zwykle `…/c/`) i adres MAC zarejestrowany
  u dostawcy. Aplikacja przedstawia się jako dekoder MAG250, sama znajduje adres API portalu,
  a link do kanału pobiera przy każdym włączeniu (portal wydaje linki jednorazowe).
  Program TV tylko przez własny adres EPG w opcjach zaawansowanych.

Opcje zaawansowane każdej listy: własny adres programu TV (EPG) i User-Agent.
Przy zapisie lista jest sprawdzana (połączenie i wczytanie kanałów) — błędne dane nie trafią na listę.
Wczytane kanały są zapamiętywane, więc aplikacja startuje od razu i odświeża listę w tle (co 6 h).

## Tłumaczenie

Klucz Gemini (darmowy do wygenerowania na aistudio.google.com/apikey) wpisujesz w Ustawieniach.
Bez klucza kanały grają normalnie, tylko bez tłumaczenia.

- napisy: ok. 1,3 zł za godzinę oglądania,
- lektor na żywo (polski głos, oryginał przyciszany): ok. 9 zł za godzinę.

## Telefon → telewizor

Ustawienia → „Odbierz (TV)” na telewizorze, „Wyślij na TV” na telefonie (ta sama sieć Wi-Fi).
Przesyłany jest klucz Gemini i listy Xtream, M3U i MAC; listy z plików zostają na urządzeniu.

## Budowanie

GitHub Actions (`.github/workflows/build.yml`) buduje APK przy każdym commicie — pobierasz go
z zakładki Actions → Artifacts.

Zasady wgrywania zmian:
- zmienione pliki `.kt` wgrywaj **jednym commitem** (inaczej pośrednie buildy będą czerwone),
- **nigdy nie podmieniaj `app/debug.keystore`** — dzięki niemu aktualizacje instalują się na wierzch
  bez utraty list, kluczy i ulubionych.
