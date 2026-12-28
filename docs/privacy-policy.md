# unoMaps privacy policy (draft, not published)

The same words as the app's Settings > About > Privacy policy page.

Last updated 28 December 2026

## In short

There are no accounts, advertising or analytics. But a map app cannot work without servers: to draw the map, plan a route, search or show reports, your phone sends them data, including where you are.

## Your internet address

Without a relay: Right now requests go straight to the server, so that server receives your internet (IP) address along with each request.

With a relay: Right now requests are sealed and sent through a relay at [relay]. The relay sees your IP address but cannot read the request; the server reads the request but does not see your address. This protects you only if someone other than the server's operator runs the relay.

Our server software does not log requests or addresses. It may hold what a service answered in memory for a while, with nothing about who asked, so as not to ask again. A company hosting a server may keep its own connection logs.

## What our servers receive

- **Planning a route:** Start, destination and your route choices, again each time the route is planned anew. For a truck also its size and weight, rounded up, and whether it carries dangerous goods. The map areas along every route are requested too, for what is reported on it, and again while you look at it or drive it, which shows roughly where it goes. In an area you have downloaded, the phone plans the route itself: start and destination are then sent only to find a way round a jam or when the phone cannot find one.
- **Driving:** The map areas around you (each about 250 km²), to fetch reports, cameras, traffic, truck limits and declared drone flights. Without a route, also your latest positions, to tell which road you are on, and short route questions about what is ahead. In a downloaded area the phone answers these itself. Once a minute while driving, the phone also marks which area it is in, with no identifier, so that drivers nearby can be counted; the mark is forgotten after 3 minutes.
- **Downloaded maps:** Only if you download an area: the map server is asked for all its map, and our server for the routing and search data, cameras and truck limits of its areas (each about 250 km²).
- **Search and places:** What you type, with your position rounded to about 1 km. When you long-press the map or ask what is nearby: that exact point or the area. When you search for a kind of place, such as a pharmacy: the area around you, or around the town you name. When you open a place found by its name: which object of the map it is, to fetch its hours and phone number, and a route to it from where you are, to show how long the drive takes. If you search by voice, your phone's own speech app listens and may send what you say to its maker, such as Google; unoMaps gets only the words.
- **Opening hours:** To show them, where the places found stand (to about 100 m), not their names.
- **Wikipedia:** For a place with an article, its title; a server fetches the summary and picture for you.
- **Photos:** For a place with a photo on Wikimedia Commons, the photo's name or the place's Wikidata number; a server fetches it for you.
- **Charging stations:** For a charging station you look at, its position; where a server's operator offers it, the server asks Open Charge Map for you.
- **Reviews:** To show them, the small area around the places on screen, not their names. When you publish a review: your stars and words, the name you sign with if you give one, the place and the time. It is public for anyone, under CC BY 4.0, signed with a key made for that place only, unless you choose to link it: linked reviews share one key, so anyone can see the same person wrote them. You can delete it in the app, but copies others have made stay.
- **Reports and votes:** What you report (for an unmarked police car also its make, if you name it), the place, direction, a code for the road name, GPS accuracy and time, signed with a one-time key and no name. Other drivers see it, and it is copied to other unoMaps servers, which may be run by others. Later the app asks whether your reports and likes were confirmed, which tells the server this phone is interested in them.
- **Speed sharing (on unless you turn it off, in Settings):** Short pieces of road with the speed you drove them, never the first 300 m of a trip, nor the last 300 m. A queue is sent sooner, so that others hear of it in time: on a main road once you are 50 m past that piece, on a motorway or expressway while you still stand in it.
- **Permission to report:** Once a day: a code made from your phone's Android ID and the date, and a certificate from the phone's security chip describing the phone, its software and this app. It stops one person posing as many. It is not sent with your reports.

## Other companies

- **OpenFreeMap:** The map pictures come straight from OpenFreeMap, which receives your IP address and which part of the map you look at.
- **Mangrove Reviews (Open Reviews Association, Switzerland):** Our server passes it the area asked about and the reviews you publish, not your IP address.
- **Photon (komoot) and Overpass:** Our server passes them your search text and rounded position, or the point or area you asked about, not your IP address.
- **Speech:** Directions are read out by your phone's speech engine, which has its own privacy terms.
- **Servers you add:** A server you add in Settings receives the same data, under its owner's rules.
- **Plugins you turn on:** A plugin is another app. It is told the map areas around you and along your routes; your exact position, and your reports, only if you allow each. It handles them under its own terms. What it sends is not passed to our servers.
- **List of servers:** Only when you open "Find servers", the app fetches the published list from its host, which receives your IP address. Nothing else is sent.

## How long it is kept

- **Routes, searches, positions:** Used to answer and not written down.
- **Reports and votes:** Up to two days.
- **Speed pieces:** Half an hour, in memory only.
- **Daily phone code:** A fingerprint of it until the day ends. Which reports have earned a trust stamp: up to three days.
- **Map errors you report:** The kind, place, time and direction, and the speed limit you picked, for the operator to correct the map: 90 days at most.

## What stays on your phone

Saved and recent places, past searches, your reviews and their keys, settings, truck profiles, trips and driving scores, what the drone listener hears, and, to open quickly, where the map was last left, the map around places you have looked at and recent answers to searches, place lists, reviews and articles ("Forget recent" in the search clears those answers). It is not backed up, and deleting the app deletes it.

## Why the data may be used (GDPR)

- **To do what you ask:** Routes, search, warnings and your reports (art. 6(1)(b)).
- **To stop abuse:** The daily phone code and limits on floods of requests (art. 6(1)(f)).
- **To show how the roads are going:** Speed sharing, in our and all drivers' legitimate interest (art. 6(1)(f)); you may object by turning it off.
- **Because you turned it on:** Drone listening; turn it off at any time (art. 6(1)(a)).

## Your rights and contact

You may ask what is held about you, have it corrected or erased, object, and complain to the President of the Personal Data Protection Office (UODO). Nothing is tied to a name or account, so we usually cannot tell which records are yours.

## Who is responsible

Each server's operator answers for the data sent to it: write to the address it gives below. unoMaps is not released yet, and a lawyer has not reviewed this text.

---

# Polityka prywatności unoMaps (szkic, nieopublikowany)

Ostatnia zmiana: 28 grudnia 2026

## W skrócie

Nie ma kont, reklam ani analityki. Aplikacja z mapami nie działa jednak bez serwerów: aby narysować mapę, wyznaczyć trasę, wyszukać lub pokazać zgłoszenia, telefon wysyła im dane, w tym Twoje położenie.

## Twój adres internetowy

Bez przekaźnika: Teraz zapytania trafiają bezpośrednio do serwera, więc ten serwer otrzymuje Twój adres IP razem z każdym zapytaniem.

Z przekaźnikiem: Teraz zapytania są zapieczętowane i idą przez przekaźnik [przekaźnik]. Przekaźnik widzi Twój adres IP, ale nie odczyta zapytania; serwer czyta zapytanie, ale nie widzi adresu. Chroni to tylko wtedy, gdy przekaźnik prowadzi ktoś inny niż operator serwera.

Nasze oprogramowanie serwerowe nie zapisuje zapytań ani adresów. Odpowiedzi usług może przez pewien czas trzymać w pamięci, bez związku z tym, kto pytał, aby nie pytać o to samo ponownie. Firma, która hostuje serwer, może prowadzić własne dzienniki połączeń.

## Co otrzymują nasze serwery

- **Wyznaczanie trasy:** Początek, cel i ustawienia trasy, ponownie przy każdym przeliczeniu. Dla ciężarówki także wymiary i masa zaokrąglone w górę oraz informacja o ładunku niebezpiecznym. Dla każdej trasy pobierane są też obszary mapy wzdłuż niej, aby pokazać zgłoszenia, i ponownie, gdy ją oglądasz lub nią jedziesz; widać stąd, którędy mniej więcej biegnie.
- **Jazda:** Obszary mapy wokół Ciebie (każdy ok. 250 km²), aby pobrać zgłoszenia, kamery, ruch, ograniczenia dla ciężarówek i zgłoszone loty dronów. Bez trasy także ostatnie pozycje, aby rozpoznać drogę, i krótkie zapytania o to, co jest przed Tobą. Raz na minutę podczas jazdy telefon zaznacza też, w którym obszarze jest, bez żadnego identyfikatora, aby policzyć kierowców w pobliżu; znacznik znika po 3 minutach.
- **Pobrane mapy:** Tylko gdy pobierzesz obszar: serwer map dostaje zapytanie o całą jego mapę, a nasz serwer o dane do tras i wyszukiwania, fotoradary i ograniczenia dla ciężarówek w jego częściach (każda ok. 250 km²).
- **Wyszukiwanie i miejsca:** Wpisany tekst i pozycja zaokrąglona do ok. 1 km. Po długim naciśnięciu mapy lub pytaniu o okolicę: dokładnie ten punkt albo ten obszar. Przy szukaniu rodzaju miejsca, np. apteki: obszar wokół Ciebie albo wokół podanej miejscowości. Po otwarciu miejsca znalezionego po nazwie: który to obiekt mapy, aby pobrać godziny otwarcia i telefon, oraz trasa do niego z Twojego położenia, aby pokazać czas dojazdu.
- **Godziny otwarcia:** Aby je pokazać, położenie znalezionych miejsc (z dokładnością ok. 100 m), bez ich nazw.
- **Wikipedia:** Dla miejsca z artykułem jego tytuł; serwer pobiera opis i zdjęcie za Ciebie.
- **Zdjęcia:** Dla miejsca ze zdjęciem w Wikimedia Commons nazwa zdjęcia albo numer miejsca w Wikidanych; serwer pobiera je za Ciebie.
- **Stacje ładowania:** Dla oglądanej stacji ładowania jej położenie; jeśli operator serwera to oferuje, serwer pyta Open Charge Map za Ciebie.
- **Opinie:** Aby je pokazać, mały obszar wokół miejsc na ekranie, bez ich nazw. Gdy publikujesz opinię: gwiazdki i tekst, podpis, jeśli go podasz, miejsce i czas. Jest jawna dla każdego, na licencji CC BY 4.0, podpisana kluczem utworzonym tylko dla tego miejsca, chyba że wybierzesz połączenie: połączone opinie mają wspólny klucz, więc każdy zobaczy, że pisze je ta sama osoba. Możesz ją usunąć w aplikacji, ale kopie zrobione przez innych zostają.
- **Zgłoszenia i głosy:** Co zgłaszasz, miejsce, kierunek, kod nazwy drogi, dokładność GPS i czas, podpisane jednorazowym kluczem, bez imienia. Widzą to inni kierowcy, a dane są kopiowane na inne serwery unoMaps, które mogą prowadzić inne osoby. Później aplikacja pyta, czy Twoje zgłoszenia i polubienia potwierdzono, więc serwer wie, że ten telefon się nimi interesuje.
- **Udostępnianie prędkości (włączone, dopóki go nie wyłączysz w Ustawieniach):** Krótkie odcinki drogi z prędkością przejazdu, nigdy pierwsze ani ostatnie 300 m trasy. Korek jest wysyłany wcześniej, by inni dowiedzieli się na czas: na drodze głównej, gdy miniesz ten odcinek o 50 m, na autostradzie i drodze ekspresowej już wtedy, gdy w nim stoisz.
- **Pozwolenie na zgłaszanie:** Raz dziennie: kod z identyfikatora Androida i daty oraz certyfikat z układu zabezpieczeń telefonu, opisujący telefon, jego oprogramowanie i tę aplikację. Dzięki temu jedna osoba nie udaje wielu. Nie jest wysyłany razem ze zgłoszeniami.

## Inne firmy

- **OpenFreeMap:** Obrazy mapy pochodzą bezpośrednio z OpenFreeMap, który otrzymuje Twój adres IP i informację, jaki fragment mapy oglądasz.
- **Mangrove Reviews (Open Reviews Association, Szwajcaria):** Nasz serwer przekazuje mu obszar, o który pytasz, i opinie, które publikujesz, ale nie Twój adres IP.
- **Photon (komoot) i Overpass:** Nasz serwer przekazuje im wpisany tekst i zaokrągloną pozycję albo wskazany punkt lub obszar, ale nie Twój adres IP.
- **Mowa:** Wskazówki czyta silnik mowy Twojego telefonu, który ma własne zasady prywatności.
- **Serwery, które dodasz:** Serwer dodany w Ustawieniach otrzymuje te same dane na zasadach swojego właściciela.
- **Włączone wtyczki:** Wtyczka to osobna aplikacja. Dostaje obszary mapy wokół Ciebie i wzdłuż Twoich tras; dokładne położenie i zgłoszenia tylko, gdy na to pozwolisz. Obchodzi się z nimi według własnych zasad. To, co przysyła, nie trafia na nasze serwery.
- **Lista serwerów:** Tylko po otwarciu „Znajdź serwery” aplikacja pobiera opublikowaną listę z jej serwera, który otrzymuje Twój adres IP. Nic więcej nie jest wysyłane.

## Jak długo dane są przechowywane

- **Trasy, wyszukiwania, pozycje:** Służą do odpowiedzi i nie są zapisywane.
- **Zgłoszenia i głosy:** Do dwóch dni.
- **Odcinki prędkości:** Pół godziny, tylko w pamięci.
- **Dzienny kod telefonu:** Jego skrót do końca dnia. Które zgłoszenia dały pieczęć zaufania: do trzech dni.
- **Zgłoszone błędy mapy:** Rodzaj, miejsce, czas i kierunek oraz wybrane ograniczenie prędkości, aby operator mógł poprawić mapę: najwyżej 90 dni.

## Co zostaje w telefonie

Zapisane i ostatnie miejsca, poprzednie wyszukiwania, Twoje opinie i ich klucze, ustawienia, profile ciężarówek, przejazdy i ocena stylu jazdy oraz to, co usłyszy nasłuch dronów. Nie trafia do kopii zapasowej i znika po usunięciu aplikacji.

## Podstawy przetwarzania (RODO)

- **Aby zrobić to, o co prosisz:** Trasy, wyszukiwanie, ostrzeżenia i Twoje zgłoszenia (art. 6 ust. 1 lit. b).
- **Aby zapobiegać nadużyciom:** Dzienny kod telefonu i ograniczanie zalewu zapytań (art. 6 ust. 1 lit. f).
- **Aby pokazać, jak jadą drogi:** Udostępnianie prędkości, w prawnie uzasadnionym interesie wszystkich kierowców (art. 6 ust. 1 lit. f); możesz się sprzeciwić, wyłączając je.
- **Bo tak ustawiono:** Nasłuch dronów; możesz go wyłączyć w każdej chwili (art. 6 ust. 1 lit. a).

## Twoje prawa i kontakt

Możesz zapytać, jakie dane o Tobie mamy, żądać ich sprostowania lub usunięcia, wnieść sprzeciw i złożyć skargę do Prezesa UODO. Dane nie są powiązane z imieniem ani kontem, więc zwykle nie potrafimy wskazać, które są Twoje.

## Kto odpowiada za dane

Za dane wysyłane na serwer odpowiada jego operator: napisz na podany niżej adres. unoMaps nie zostało jeszcze wydane, a tekstu nie sprawdził prawnik.
