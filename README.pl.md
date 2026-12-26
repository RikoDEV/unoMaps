<h1 align="center">
  <img src="docs/images/logo.svg" alt="unoMaps" width="420">
</h1>

<p align="center"><a href="README.md">English</a> · <b>Polski</b></p>

**Mapy i nawigacja dla kierowców w Polsce, z anonimowymi zgłoszeniami z drogi.** Fotoradary, policja, zagrożenia,
odcinkowe pomiary prędkości i ograniczenia dla ciężarówek. Bez kont, bez reklam, a serwer może postawić każdy.

> **Wczesna wersja.** Aplikacja była sprawdzana tylko na emulatorach, nie na prawdziwym telefonie ani w samochodzie.
> Nie polegaj na niej w trasie.

## Instalacja

<p align="center">
  <a href="https://github.com/RikoDEV/unoMaps/releases/latest"><img src="https://raw.githubusercontent.com/machiav3lli/oandbackupx/034b226cea5c1b30eb4f6a6f313e4dadcbb0ece4/badge_github.png" alt="Pobierz z GitHuba" height="80"></a>
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/RikoDEV/unoMaps"><img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Pobierz przez Obtainium" height="80"></a>
</p>

<p align="center">Android 10 lub nowszy. Na GitHubie wybierz dla telefonu plik <b>arm64-v8a</b>; <b>universal</b> pasuje do każdego
obsługiwanego urządzenia, ale jest większy. Obtainium dba też o aktualizacje.</p>

| ![Nawigacja z podpowiedzią pasów ruchu](docs/images/navigation.jpg) | ![Ostrzeżenie o policji podczas jazdy nocą](docs/images/police.jpg) | ![Średnia prędkość na odcinkowym pomiarze](docs/images/section-control.jpg) |
|:---:|:---:|:---:|
| **Prowadzi** | **Ostrzega** | **Pilnuje średniej** |

## Znajdź drogę

| ![Mapa](docs/images/map.jpg) | ![Wyszukiwanie miejsca](docs/images/search.jpg) | ![Trasa przed wyruszeniem](docs/images/route.jpg) |
|:---:|:---:|:---:|
| Mapa stworzona do jazdy, jasna lub ciemna | Miejsca i adresy wraz z odległością | Czas i dystans; dodaj przystanki lub porównaj trasy |

Nawigacja podpowiada pasy ruchu, pokazuje ograniczenie obok Twojej prędkości i sygnalizację świetlną na trasie, mówi po
polsku lub angielsku i wyznacza nową trasę, gdy zjedziesz ze starej.

## W trasie

| ![Fotoradar przed Tobą przy zbyt dużej prędkości](docs/images/camera.jpg) | ![Pytanie, czy policja nadal tam stoi](docs/images/still-there.jpg) | ![Panel zgłoszeń](docs/images/report.jpg) |
|:---:|:---:|:---:|
| **Fotoradary:** odległość, a na czerwono, gdy jedziesz za szybko | **Nadal tam?** Jedno dotknięcie i zgłoszenia są aktualne | **Zgłoś** dwoma dotknięciami, po swojej lub drugiej stronie |

- Ostrzeżenia działają na trasie i bez niej, w **trybie jazdy**, także w tle i w trybie obrazu w obrazie.
- **Odcinkowy pomiar prędkości** pokazuje Twoją średnią i pozostały dystans.
- Tylko to, co Cię dotyczy: Twój kierunek i Twoja droga. Policja po drugiej stronie jest odpowiednio oznaczona.
- Zgłoszenie, którego nikt nie potwierdził, jest oznaczone jako **niepotwierdzone**.
- Bez konta i nazwiska: zgłoszenie podpisuje jednorazowy klucz z dziennej puli, którego serwer nie powiąże z Twoim
  telefonem.
- Poza Polską ostrzeżenia o policji i fotoradarach są wyłączone.

## Ciężarówki i wtyczki

| ![Ustawienia ciężarówki](docs/images/truck.jpg) | ![Strona wtyczek](docs/images/plugins.jpg) | ![Ostrzeżenie pochodzące z wtyczki](docs/images/plugin-warning.jpg) |
|:---:|:---:|:---:|
| Trasy według prawdziwych wymiarów i masy pojazdu | Wtyczki są wyłączone, dopóki ich nie włączysz | Ostrzeżenie z wtyczki nosi jej nazwę |

- **Ciężarówki:** ostrzeżenia o niskich wiaduktach, ograniczeniach masy i zakazach ruchu. Ograniczenia na mapie są
  niepełne: **stosuj się do znaków.**
- **Wtyczki:** inne aplikacje mogą dostarczać ostrzeżenia z innych serwisów. Twoja dokładna pozycja i Twoje zgłoszenia
  trafią do wtyczki tylko wtedy, gdy na każde z nich pozwolisz. Zobacz
  [Writing a plugin](docs/wiki/Writing-a-Plugin.md) (po angielsku).

## I jeszcze

| ![Ustawienia](docs/images/settings.jpg) | <ul><li><b>Obszary offline:</b> mapa, trasy, wyszukiwanie, fotoradary i ograniczenia dla ciężarówek bez połączenia</li><li><b>Android Auto</b>, wypróbowane tylko na emulatorze Android Automotive</li><li><b>Ruch drogowy</b> od kierowców, którzy zgodzili się udostępniać prędkość</li><li><b>Przejazdy</b> z oceną jazdy, przechowywane w telefonie</li><li><b>Drony:</b> zgłoszone loty i zgłoszenia kierowców</li><li><b>Własne serwery:</b> wybierz je, udostępnij linkiem lub wskaż na podpisanej liście</li></ul> |
|:---:|:---|

<sub>Zrzuty ekranu pochodzą z emulatora z przykładowymi zgłoszeniami, przykładową wtyczką i lokalnymi serwerami. Dane
mapy © autorzy OpenStreetMap.</sub>

## Prywatność

Zapytania są zaszyfrowane (Oblivious HTTP). Gdy przechodzą przez pośrednika prowadzonego przez kogoś innego, pośrednik
widzi, kto pyta, ale nie o co, a serwer widzi, o co, ale nie kto. Aby działać, aplikacja nadal musi wysyłać serwerom dane,
w tym Twoje położenie: co i dokąd trafia, opisuje [polityka prywatności](docs/privacy-policy.md) (po angielsku).

## Szybki start dla programistów

Potrzebne są Android SDK i NDK, JDK oraz [Rust](https://rustup.rs).

```sh
rustup target add aarch64-linux-android x86_64-linux-android
cd app
./gradlew assembleDebug
adb install androidApp/build/outputs/apk/debug/androidApp-debug.apk
```

Wersja debug szuka serwerów na komputerze, na którym działa emulator. Bez nich zobaczysz mapę, ale bez zgłoszeń,
fotoradarów i tras. Jak je uruchomić, opisuje [Getting started](docs/wiki/Getting-Started.md).

## Dokumentacja

Dalsza dokumentacja jest po angielsku.

| Chcę | Przeczytaj |
|---|---|
| Zbudować i uruchomić aplikację | [Getting started](docs/wiki/Getting-Started.md) |
| Wiedzieć, co aplikacja daje kierowcy | [Using unoMaps](docs/wiki/Using-unoMaps.md) |
| Postawić serwer | [Running a server](docs/wiki/Running-a-Server.md) |
| Napisać wtyczkę | [Writing a plugin](docs/wiki/Writing-a-Plugin.md) |
| Zrozumieć, jak to wszystko działa razem | [Architecture](docs/wiki/Architecture.md) |
| Naprawić coś, co nie działa | [Troubleshooting](docs/wiki/Troubleshooting.md) |
| Pomóc w rozwoju | [CONTRIBUTING.md](CONTRIBUTING.md) |
| Zgłosić problem z bezpieczeństwem | [SECURITY.md](SECURITY.md) |

## Repozytorium

| Folder | Co zawiera |
|---|---|
| [app](app/README.md) | Aplikacja na Androida (Kotlin, Compose), biblioteka wtyczek i przykładowa wtyczka |
| [core](core) | Rdzeń w Ruście, wspólny dla aplikacji i serwerów |
| [server](server/README.md) | Węzeł, wystawca tokenów, pośrednik i importer map |
| [docs](docs) | Strony wiki, zrzuty ekranu i polityka prywatności |

## Licencja

Copyright (C) 2026 RikoDEV

Program jest wolnym oprogramowaniem na licencji GNU Affero General Public License w wersji 3 lub, według wyboru, dowolnej
późniejszej. Jest udostępniany bez żadnej gwarancji. Wiążąca jest angielska treść w pliku [LICENSE](LICENSE).

Jeśli prowadzisz dla innych zmieniony serwer, licencja wymaga, aby udostępnić im Twoje zmiany.

Jeden wyjątek: [app/plugin-api](app/plugin-api), biblioteka, na której powstają wtyczki, jest na licencji
[Apache License 2.0](app/plugin-api/LICENSE), więc wtyczka nie musi być na AGPL.

Dane mapy pochodzą z OpenStreetMap na licencji ODbL i pozostają na tej licencji.
