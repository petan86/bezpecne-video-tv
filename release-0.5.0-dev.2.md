# Bezpečné video DEV 0.5.0-dev.2

Druhá vývojová verze. Aktualizuje DEV aplikaci na TV i v telefonu, běžnou aplikaci nemění.

## Novinky

- **Párování kódem:** správa z PC i sdílení z telefonu nově potřebují šestimístný kód.
  Najdete ho na TV ve **Správci** dole („Kód pro telefon a PC“). Prohlížeč i telefon si ho
  pamatují. Tlačítko **Nový kód** odpojí všechna dosud spárovaná zařízení. Po 10 chybných
  kódech se zadávání na minutu zablokuje.
- **iPhone zkratka:** do obou akcí „Získat obsah URL“ přidejte hlavičku
  `X-Bezpecne-Video` = kód z TV (dřív byla jen v jedné akci s hodnotou `1`).
  Postup je na stránce správy z PC.
- **Změna PINu** ve Správci (tlačítko 🔒 Změnit PIN, nový PIN se zadává dvakrát).
- **Mazání vlastních profilů** ve správě z PC (tlačítko Smazat profil).

Po aktualizaci si telefon a prohlížeč jednou řeknou o kód z TV.
