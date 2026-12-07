# Blitzer OSM

Prywatna aplikacja na Androida (11+) dla kierowcy ciężarówki:

- ostrzega dźwiękiem i głosem ok. 500 m przed stałym fotoradarem z bazy OpenStreetMap,
- pokazuje limit prędkości dla ciężarówki pow. 7,5 t (DE, PL, CZ, AT) na podstawie typu drogi z OSM
  i ostrzega przy przekroczeniu,
- działa w tle obok nawigacji,
- pozwala dodać fotoradar przyciskiem albo głosem: „dodaj fotoradar 60”, a „anuluj” cofa ostatnie dodanie,
- eksportuje Twoje fotoradary do plików GPX i .osm (do sprawdzenia i wysłania do OSM przez JOSM).

## Instalacja

Każda zmiana w gałęzi `main` automatycznie buduje APK (GitHub Actions).
Gotowy plik: zakładka **Releases → latest → blitzer-osm.apk**.

## Uwaga prawna

W Niemczech kierowca nie może używać ostrzegaczy o fotoradarach w czasie jazdy
(§ 23 ust. 1c StVO, 75 € i 1 punkt). Ostrzeganie o przekroczeniu limitu jest legalne.

Klucz podpisu (`app/blitzer.keystore`) jest w repozytorium celowo – repozytorium jest prywatne,
a dzięki stałemu kluczowi aktualizacje instalują się na starej wersji bez utraty danych.
