# Google Play – větev `google-play`

Zjednodušená veřejná verze: rodič povolí konkrétní videa z YouTube, dítě vidí jen je.
Balíček `cz.petr.bezpecnevideo.play`, port v domácí síti 32797. Běží na Android TV / Google TV,
tabletu i telefonu.

Oproti rodinné verzi chybí: kanály, vyhledávání, YouTube API klíč, samoaktualizace, nativní přehrávač
(NewPipe), aplikace pro telefon, služba na popředí a spouštění po zapnutí. Výchozí PIN není,
rodič ho nastaví při prvním spuštění.

## Jak rodič přidává videa

- **Tablet / telefon:** v aplikaci YouTube Sdílet → Bezpečné video → video čeká ve frontě (bez PINu,
  dětem se nezobrazí) → Správce → Videa → Fronta → vybrat → přiřadit profilu. Nebo Správce →
  Přidat nové video → vložit odkaz (ze schránky se předvyplní).
- **TV:** stránka v počítači nebo telefonu na stejné Wi-Fi (adresa a QR kód ve Správci).
- **Tablet ↔ TV:** na tabletu Správce → Propojit s TV → kód z TV. Pak se profily, videa, kategorie a
  limity slaďují samy v domácí síti (tablet se ptá každých 15 s, když je aplikace otevřená; TV je
  centrum, službu `_bvplay._tcp` ohlašuje přes mDNS).

## Ikona

Dvě varianty: `res/drawable-nodpi/app_icon.png` („Safe video“, výchozí pro všechny jazyky) a
`res/drawable-cs-nodpi/app_icon.png` („Bezpečné video“ pro češtinu); stejně `tv_banner.png`.
Do Play Console nahrajte 512×512 ikonu `app_icon_en.png` jako výchozí a `app_icon_cs.png` jako
lokalizovanou grafiku pro češtinu.

## 1. Upload key (jednou)

```
keytool -genkeypair -v -keystore C:\klice\bezpecne-video-upload.jks -alias upload -keyalg RSA -keysize 4096 -validity 10000
```

Do kořene repozitáře `keystore.properties` (je v `.gitignore`, nikdy necommitovat):

```
storeFile=C:/klice/bezpecne-video-upload.jks
storePassword=...
keyAlias=upload
keyPassword=...
```

Klíč i hesla si zálohujte mimo počítač. V Play Console zapněte **Play App Signing**.

## 2. Sestavení

```
gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:bundleRelease
```

Výsledek: `app/build/outputs/bundle/release/app-release.aab`. Před každým nahráním zvyšte
`versionCode` v `app/build.gradle.kts`.

## 3. Play Console – odpovědi

| Sekce | Odpověď |
|---|---|
| Aplikace / hra | Aplikace, zdarma |
| Kategorie | Rodičovství (Parenting) |
| Cílová skupina | Rodiče; obsah aplikace nastavuje rodič. Pokud zvolíte i věk do 12 let, platí program Families – aplikace ho splňuje (žádné reklamy, žádná analytika, žádné SDK třetích stran). |
| Reklamy | Ne |
| Bezpečnost dat | Aplikace nesbírá ani nesdílí žádná data (vše zůstává v zařízení), takže další otázky formuláře odpadají. |
| Zásady ochrany soukromí | URL na `PRIVACY.md` (např. GitHub Pages nebo raw stránka repozitáře) |
| Hodnocení obsahu (IARC) | Nástroj / utilita, žádné násilí, žádná komunikace mezi uživateli, žádné nákupy |
| Přístup k aplikaci | „Při prvním spuštění si recenzent nastaví libovolný PIN (např. 1234) a vytvoří profil. Video přidá ve Správci → Přidat nové video vložením odkazu, např. https://www.youtube.com/watch?v=… , nebo sdílením z aplikace YouTube.“ |
| Android TV | Zapnout formát TV; banner 320×180 je v aplikaci. Nahrát TV snímky obrazovky 1920×1080. |

## 4. Uzavřené testování (nový osobní účet)

12 testerů musí být přihlášeno **14 dní bez přerušení**. Testery si zajišťujete sami: e-mailový
seznam nebo Google skupina v Play Console → Testování → Uzavřené testování. Pak žádost o produkční
přístup.

## 5. Grafika

- Ikona 512×512 PNG.
- Grafika funkce (feature graphic) 1024×500.
- Snímky obrazovky: telefon (min. 2), tablet 7" a 10", TV 1920×1080.
- Banner v aplikaci má český text „Bezpečné video“; pro angličtinu doporučuji varianty
  `drawable-nodpi-cs/` (česky) a výchozí `drawable-nodpi/` (anglicky „Safe Video“).

## 6. Text obchodu

### Čeština

**Název (max 30):** Bezpečné video pro děti

**Krátký popis (max 80):** Děti sledují jen videa z YouTube, která jim rodič sám povolil.

**Dlouhý popis:**

Bezpečné video je jednoduchý přehrávač pro děti. Rodič vybere konkrétní videa z YouTube a dítě
vidí jen je – žádné doporučené video navíc, žádné vyhledávání, žádné nekonečné posouvání.

• Profil pro každé dítě s vlastními videi
• Denní časové limity
• Pokračování tam, kde dítě skončilo
• Správce chráněný rodičovským PINem
• Přidání videa: v YouTube Sdílet → Bezpečné video, vložením odkazu, nebo z počítače na stejné Wi-Fi
• Na televizi s Android TV / Google TV, tabletu i telefonu
• Bez reklam aplikace, bez účtů, bez sběru dat

Videa přehrává oficiální přehrávač YouTube. Aplikace není spojena se společností Google ani YouTube.

### English

**Title (max 30):** Safe Video for Kids

**Short description (max 80):** Kids watch only the YouTube videos a parent has approved.

**Full description:**

Safe Video is a simple player for children. A parent picks specific YouTube videos and the child sees
only those – no extra recommended videos, no search, no endless scrolling.

• A profile for each child with their own videos
• Daily screen-time limits
• Continue where the child stopped
• Parent area protected by a PIN
• Add a video: Share → Safe Video in the YouTube app, paste a link, or from a computer on the same Wi-Fi
• Works on Android TV / Google TV, tablets and phones
• No in-app ads, no accounts, no data collection

Videos play in the official YouTube player. The app is not affiliated with Google or YouTube.
