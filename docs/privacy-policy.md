# unoMaps privacy policy (draft, not published)

The same words as the app's Settings > Privacy policy page.

Last updated 29 December 2026

## In short

No accounts, no ads, no analytics. To draw the map, plan routes, search and show reports, the phone sends servers what they need for it, including where you are.

## Your IP address

Without a relay: Requests go straight to the server, which sees your IP address.

With a relay: Requests are encrypted and go through a relay, [relay]. The relay sees your IP address but not the request; the server sees the request but not your address. This works only if the two are run by different people.

Our server software does not log requests or addresses. The company hosting a server may keep its own connection logs.

## What our servers receive

- **Planning a route:** Start, destination and route options; for a truck also its size, weight and whether it carries dangerous goods. Reports are fetched for the areas along the route, which shows roughly where it goes. In a downloaded area the phone plans the route itself and asks the server only for a way round a jam, or if it finds no route.
- **Driving:** The map areas around you (about 250 km² each), to fetch warnings and traffic. Without a route also your latest positions, to tell which road you are on and what is ahead; in a downloaded area the phone works this out itself. Once a minute, without any identifier, the area you are in, to count drivers nearby; this is forgotten after 3 minutes.
- **Search and places:** What you type and your position, rounded to about 1 km. The point or area, if you long-press the map or look for a kind of place. For a place you open: which one it is, and a route to it from where you are. On a route, the road ahead, to find filling stations, rest areas and tolls on it.
- **Downloaded maps:** Which area you download: the map comes from the map server, everything else from ours. Areas are renewed by themselves before they grow old, also with the app closed, which tells both again; this can be switched off.
- **Reviews:** To show them: the area around the places on screen. If you publish one: your rating and text, the name you sign with, if any, the place and the time. It is public under CC BY 4.0 through Mangrove Reviews (Switzerland), and each place has its own key unless you link your reviews. You can delete a review, but not copies others have made.
- **Reports and votes:** What you report, where and when, the direction, a code for the road name and GPS accuracy; for an unmarked police car also its make, if you give it. Signed with a one-time key, without a name. Other drivers see it, and other unoMaps servers, which others may run, get a copy. Later the app asks whether your reports and likes were confirmed, so the server knows this phone is interested in them. If you switch it on, passing an unconfirmed report without answering is sent too.
- **Speed sharing (on until you turn it off):** Your speed on short stretches of road, without the first and last 300 m of a trip. In a queue it is sent right away, sometimes while you are still standing in it. You can turn this off in Settings, Map.
- **Proof that this is a real phone:** Once a day: a code made from the Android ID and the date, and a certificate from the security chip describing the phone, its software and this app. It keeps one person from posing as many and is not sent with your reports.

## Other companies and apps

- **OpenFreeMap:** The phone fetches the map straight from OpenFreeMap, which sees your IP address and the part of the map you look at.
- **Place information:** Our server asks Photon (komoot), Overpass, Wikipedia, Wikimedia, Mangrove Reviews and Open Charge Map for you. They get the search, place or area in question, not your IP address.
- **Voice:** Directions are read out by the phone's speech engine. Voice search uses the phone's speech recognition, which may send the recording to its maker, such as Google. Each has its own privacy terms.
- **Servers you add:** They receive the same data as ours, under their operator's rules. Opening the Servers page asks each of your servers whether it is there.
- **Plugins:** A plugin you turn on is told which map areas are around you and along your routes. It gets your exact position and your reports only if you allow it, and handles them under its own terms.
- **List of servers:** Fetched only when you open “Find servers”. The server it comes from sees your IP address.

## How long it is kept

Routes and searches: never saved to disk. The server keeps recent results in memory so it can answer faster, but not who asked for them.

Your position: not saved.

Speed: half an hour, in memory only.

Daily phone code: until the end of the day.

Reports and votes: up to 2 days.

Which reports were counted as trusted: up to 3 days.

Map errors, with the place and time: up to 90 days.

## What stays on your phone

Saved and recent places, searches, your reviews and their keys, settings, truck profiles, trips and driving scores (a file of trips leaves the phone only when you export one), drones heard, and the map areas and search results you viewed recently. It goes when you delete the app. It is copied off the phone only if you make a backup or turn on automatic ones; that file goes where you choose, and is encrypted only if you set a password.

## Legal basis (GDPR)

Routes, search, warnings and reports: to provide the service you ask for, art. 6(1)(b) GDPR.

Abuse protection and speed sharing: the legitimate interest of drivers, art. 6(1)(f) GDPR.

Drone listening: your consent, art. 6(1)(a) GDPR, which you can withdraw by turning it off.

## Your rights and contact

You can ask what data is held about you, have it corrected or erased, object to its use, and complain to the data protection authority, in Poland the President of UODO. Nothing is tied to a name or account, so we usually cannot tell which data is yours.

## Who is responsible

The operator of each server, at the contact address the app shows.

---

# Polityka prywatności unoMaps (szkic, nieopublikowany)

Te same słowa co w aplikacji: Ustawienia > Polityka prywatności.

Ostatnia zmiana: 29 grudnia 2026

## W skrócie

Bez kont, reklam i analityki. Aby pokazać mapę i zgłoszenia, wyznaczyć trasę lub coś znaleźć, telefon wysyła serwerom potrzebne do tego dane, w tym Twoje położenie.

## Twój adres IP

Bez serwera pośredniczącego: Zapytania trafiają bezpośrednio do serwera, więc ten serwer widzi Twój adres IP.

Z serwerem pośredniczącym: Zapytania są szyfrowane i przechodzą przez serwer pośredniczący [adres]. Widzi on Twój adres IP, ale nie treść zapytania; serwer docelowy widzi treść, ale nie adres. Działa to tylko wtedy, gdy oba serwery prowadzą różne osoby.

Nasze oprogramowanie nie zapisuje zapytań ani adresów IP. Firma hostująca serwer może prowadzić własne logi połączeń.

## Co otrzymują nasze serwery

- **Wyznaczanie trasy:** Początek, cel i opcje trasy, a dla ciężarówki także wymiary, masa i informacja o ładunku niebezpiecznym. Zgłoszenia są pobierane dla obszarów wzdłuż trasy, więc widać, którędy mniej więcej biegnie. W pobranym obszarze telefon sam wyznacza trasę, a serwer pyta tylko o objazd korka lub gdy trasy nie znajdzie.
- **Jazda:** Obszary mapy wokół Ciebie (każdy ok. 250 km²), aby pobrać ostrzeżenia i dane o ruchu. Bez wyznaczonej trasy także ostatnie pozycje, aby ustalić, którą drogą jedziesz i co jest przed Tobą; w pobranym obszarze telefon robi to sam. Raz na minutę, bez żadnego identyfikatora, obszar, w którym jesteś, aby policzyć kierowców w pobliżu; ta informacja znika po 3 minutach.
- **Wyszukiwanie i miejsca:** Wpisany tekst i Twoja pozycja zaokrąglona do ok. 1 km. Punkt lub obszar, gdy przytrzymasz palec na mapie albo szukasz rodzaju miejsca. Dla otwartego miejsca: które to miejsce i trasa do niego z Twojego położenia. W trasie: jej dalszy przebieg, aby znaleźć stacje paliw, MOP-y i bramki opłat.
- **Pobrane mapy:** Informacja, który obszar pobierasz: mapę z serwera map, a pozostałe dane z naszego.
- **Opinie:** Aby je pokazać: obszar wokół miejsc na ekranie. Gdy publikujesz opinię: ocena, tekst, podpis, jeśli go podasz, miejsce i czas. Opinia jest publiczna na licencji CC BY 4.0 w serwisie Mangrove Reviews (Szwajcaria), a każde miejsce ma osobny klucz, chyba że połączysz swoje opinie. Opinię możesz usunąć, ale nie kopie zrobione przez innych.
- **Zgłoszenia i głosy:** Treść zgłoszenia, miejsce, czas, kierunek jazdy, kod nazwy drogi i dokładność GPS, a przy nieoznakowanym radiowozie także marka, jeśli ją podasz. Zgłoszenie jest podpisane jednorazowym kluczem, bez imienia. Widzą je inni kierowcy, a kopię dostają inne serwery unoMaps, które mogą prowadzić inne osoby. Później aplikacja pyta, czy Twoje zgłoszenia i polubienia potwierdzono, więc serwer wie, że ten telefon się nimi interesuje. Jeśli włączysz tę opcję, wysyłana jest też informacja o minięciu niepotwierdzonego zgłoszenia bez odpowiedzi.
- **Udostępnianie prędkości (domyślnie włączone):** Prędkość na krótkich odcinkach drogi, bez pierwszych i ostatnich 300 m przejazdu. W korku wysyłana jest od razu, czasem gdy jeszcze w nim stoisz. Możesz to wyłączyć w Ustawieniach, w sekcji Mapa.
- **Potwierdzenie, że to prawdziwy telefon:** Raz dziennie: kod utworzony z identyfikatora Androida i daty oraz certyfikat z układu zabezpieczeń, opisujący telefon, jego oprogramowanie i tę aplikację. Dzięki temu nikt nie może podszywać się pod wielu kierowców. Nie jest wysyłane razem ze zgłoszeniami.

## Inne firmy i aplikacje

- **OpenFreeMap:** Telefon pobiera mapę bezpośrednio z OpenFreeMap, który widzi Twój adres IP i oglądany fragment mapy.
- **Informacje o miejscach:** Nasz serwer pyta w Twoim imieniu Photon (komoot), Overpass, Wikipedię, Wikimedia, Mangrove Reviews i Open Charge Map. Otrzymują one wyszukiwany tekst, miejsce lub obszar, ale nie Twój adres IP.
- **Głos:** Komunikaty czyta syntezator mowy w telefonie. Wyszukiwanie głosowe korzysta z rozpoznawania mowy w telefonie, które może wysłać nagranie do swojego producenta, np. Google. Obowiązują ich własne zasady prywatności.
- **Dodane przez Ciebie serwery:** Otrzymują te same dane co nasze, na zasadach swojego operatora.
- **Wtyczki:** Włączona wtyczka dowiaduje się, jakie obszary mapy są wokół Ciebie i wzdłuż Twoich tras. Dokładne położenie i zgłoszenia otrzymuje tylko za Twoją zgodą i przetwarza je na własnych zasadach.
- **Lista serwerów:** Pobierana tylko po otwarciu „Znajdź serwery”. Serwer, z którego pochodzi, widzi Twój adres IP.

## Jak długo dane są przechowywane

Trasy i wyszukiwania: nigdy nie są zapisywane na dysku. Serwer trzyma ostatnie wyniki w pamięci, żeby szybciej odpowiadać, ale nie zapamiętuje, kto o nie pytał.

Twoje położenie: nie jest zapisywane.

Prędkość: pół godziny, tylko w pamięci.

Dzienny kod telefonu: do końca dnia.

Zgłoszenia i głosy: do 2 dni.

Informacja, które zgłoszenia uznano za wiarygodne: do 3 dni.

Błędy mapy, z miejscem i czasem: do 90 dni.

## Co zostaje w telefonie

Zapisane i ostatnie miejsca, wyszukiwania, Twoje opinie i ich klucze, ustawienia, profile ciężarówek, przejazdy i oceny stylu jazdy, wykryte drony oraz ostatnio oglądane obszary mapy i wyniki wyszukiwania. Te dane znikają po usunięciu aplikacji. Ich kopia powstaje tylko wtedy, gdy ją utworzysz lub włączysz automatyczne kopie; plik trafia tam, gdzie wskażesz, i jest zaszyfrowany tylko wtedy, gdy ustawisz hasło.

## Podstawa prawna (RODO)

Trasy, wyszukiwanie, ostrzeżenia i zgłoszenia: świadczenie usługi, art. 6 ust. 1 lit. b RODO.

Ochrona przed nadużyciami i udostępnianie prędkości: prawnie uzasadniony interes kierowców, art. 6 ust. 1 lit. f RODO.

Nasłuch dronów: Twoja zgoda, art. 6 ust. 1 lit. a RODO, którą możesz wycofać, wyłączając nasłuch.

## Twoje prawa i kontakt

Możesz zapytać, jakie dane o Tobie mamy, zażądać ich sprostowania lub usunięcia, sprzeciwić się ich przetwarzaniu i złożyć skargę do Prezesa UODO. Dane nie są powiązane z nazwiskiem ani kontem, więc zwykle nie wiemy, które są Twoje.

## Administrator danych

Operator każdego serwera, pod adresem kontaktowym widocznym w aplikacji.
