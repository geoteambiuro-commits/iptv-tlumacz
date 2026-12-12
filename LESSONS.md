# Lekcje

Zapisywane przez skill raport-po-akcji (MKM Labs) po każdym raporcie po akcji. Przeczytaj ten plik przed rozpoczęciem nowego zadania w tym projekcie. Każdy wpis ma być konkretny i sprawdzalny.

## 2026-12-12 · Przy zmianie namespace/applicationId w projekcie Android wyślij build.gradle.kts, AndroidManifest.xml i pliki .kt w JEDNYM commicie — niezgodność kompiluje się bez błędu, ale aplikacja nie startuje
- Plan: zmiana pakietu pl.geomiar.iptvtlumacz → pl.iptvtlumacz, wgranie plików partiami przez przeglądarkę GitHub.
- Wynik: GitHub Actions dał zielony build, APK zainstalował się, ale aplikacja nie uruchamiała się i nie pokazywała nawet ekranu awaryjnego.
- Przyczyna: w folderze app leżał build.gradle.kts z namespace = "pl.geomiar.iptvtlumacz", a kod był już w pl.iptvtlumacz. AGP kompiluje to bez błędu; system nie znajduje klasy startowej i ubija proces przed jakimkolwiek kodem aplikacji.
- Tagi: android, gradle, github-actions, poprawka-wprowadzona

## 2026-12-12 · GitHub Actions podpisuje każdy debugowy build nowym losowym kluczem — bez commitowanego app/debug.keystore każda aktualizacja wymaga odinstalowania aplikacji i utraty danych
- Plan: wydawanie kolejnych wersji APK z Actions i instalowanie ich na wierzch poprzedniej.
- Wynik: instalacja na wierzch odrzucana przez Androida, trzeba było odinstalować aplikację i wpisywać klucze od nowa.
- Przyczyna: runner GitHuba to czysta maszyna, debug.keystore generuje się losowo przy każdym buildzie.
- Rozwiązanie: keystore wygenerowany raz (keytool, ważność 10950 dni, hasło "android", alias androiddebugkey), zacommitowany jako app/debug.keystore i wskazany w signingConfigs.getByName("debug").
- Tagi: android, github-actions, podpisywanie, poprawka-wprowadzona

## 2026-12-12 · W LazyColumn nad playlistą IPTV nie używaj key = { url + name } — playlisty M3U zawierają duplikaty i lista wywala się przy renderowaniu
- Plan: klucz pozycji dla stabilności przewijania listy kanałów.
- Wynik: ryzyko natychmiastowej awarii po wczytaniu playlisty (te same kanały w wielu grupach).
- Przyczyna: Compose wymaga unikalnych kluczy; duplikat rzuca IllegalArgumentException przy kompozycji.
- Tagi: android, compose, iptv, poprawka-wprowadzona

## 2026-12-12 · Zmiany w kilku plikach .kt dostarczaj jako jeden ZIP „Pliki-do-wgrania” do wgrania jednym commitem
- Plan: wgrywanie zmienionych plików partiami (osobny commit na folder).
- Wynik: każdy commit odpalał build; pośrednie (#2, #3) były czerwone, bo kod odwoływał się do plików, których jeszcze nie było.
- Przyczyna: GitHub Actions buduje przy każdym pushu, a pliki zależą od siebie nawzajem.
- Tagi: github-actions, wdrozenie, poprawka-wprowadzona

## 2026-12-12 · W tym środowisku nie uruchomisz pobranych narzędzi (ktlint z GitHuba zablokowany) ani nie pobierzesz Android SDK (maven.google.com, dl.google.com: 403) — składnię Kotlina sprawdzaj skryptem Pythona, kompilację zostaw GitHub Actions
- Plan: sprawdzić składnię 10 plików Kotlina parserem ktlint przed wysłaniem.
- Wynik: uruchomienie pobranego ktlint zablokowała kontrola bezpieczeństwa; prosty licznik nawiasów z regex dał fałszywe alarmy na surowych napisach """…""".
- Przyczyna: polityka środowiska; regex nie rozumie surowych napisów Kotlina ani szablonów ${…}.
- Rozwiązanie: tokenizer w Pythonie (ktcheck.py) obsługujący "…", """…""", 'x', komentarze i ${…} — sprawdza parowanie nawiasów i napisów. To kontrola składni, nie kompilacja: błędy typów wyjdą dopiero w Actions.
- Tagi: srodowisko, kotlin, weryfikacja
