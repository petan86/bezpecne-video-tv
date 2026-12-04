# Bezpečné video

Vlastní rodičovská aplikace pro Android TV / Google TV s ručně povolenými YouTube videi.

## První verze

- oddělené profily Matýsek a Filípek,
- vlastní profily vytvořené přímo na TV (Správce → Nový profil),
- přidávání videí přímo na TV: Správce → Přidat nové video, výsledky hledání jako dlaždice, podržením OK „Přidat do profilu“,
- samostatný seznam povolených videí pro každé dítě,
- rodičovská část chráněná PINem,
- přidání videa běžným YouTube odkazem,
- přehrávání oficiálním YouTube přehrávačem (IFrame Player API) ovládaným dálkovým ovladačem,
- televizní launcher, landscape rozhraní a ovládání dálkovým ovladačem,
- přednastavený povolený kanál Toto je Slivki pro Matýska,
- vyhledávání videí přímo z rodičovské správy bez opisování odkazu,
- povolení jednotlivého videa nebo celého kanálu přímo z výsledků vyhledávání,
- kontrola, stažení a spuštění aktualizace přímo z rodičovské správy,
- tmavé televizní prostředí a galerie náhledů konkrétních videí z povolených kanálů,
- domovská obrazovka inspirovaná ovládáním YouTube pro TV se čtyřmi náhledy v řadě,
- přednastavený český kanál Tlapková patrola pro Filípka,
- přednastavený kanál CrunchLabs pro Matýska,
- přednastavený kanál Every Brick pro Matýska,
- přednastavený kanál Kidibli pro Filípka,
- česká a rodičem ručně povolená videa se v kategorii Vše zobrazují před anglickými,
- zahřátí YouTube přehrávače, hardwarová akcelerace, webová cache a paralelní načítání náhledů,
- CrunchLabs je řazený jako český obsah a přehrávač preferuje české rozhraní a jazyk,
- webová obrazovka pro přihlášení a ověření YouTube Premium.

Výchozí rodičovský PIN je `2468`; při prvním spuštění ho změňte.

Od verze 0.1.23 lze videa přidávat z telefonu: **Rodičovská správa → Přidat video z mobilu – QR kód**. Telefon a TV musí být na stejné domácí síti. [Návod k přidávání z mobilu](PRIDAVANI_Z_MOBILU.md).

Od verze 0.1.21 lze procházet celý veřejný archiv povolených kanálů po 50 položkách. Je potřeba vlastní YouTube Data API klíč: [návod k nastavení](ARCHIV_KANALU.md). Aplikace ukládá náhledy a seznamy do paměti a zachovává galerii při návratu z videa.

## Galerie a pokračování (0.1.22)

Galerie vykresluje jen viditelné karty a blízké okolí. Náhledy mají paměťovou cache 8 MB a diskovou cache 32 MB s expirací po 7 dnech. Nejde o stahování samotných videí.

Rozkoukaná videa se ukládají samostatně pro každý profil a objevují se nahoře v sekci **Pokračovat ve sledování**. Obvyklý stisk OK naváže na uložený čas (s návratem o dvě sekundy). Podržení OK otevře nabídku **Přehrát od začátku**. Po zhlédnutí alespoň 95 % se video označí jako zhlédnuté. Historie nikdy sama neuděluje povolení: po odebrání videa či kanálu se už takový obsah nenabízí.

Ukládá se maximálně 100 záznamů na profil, na úvodní obrazovce je nejvýše 8 rozkoukaných videí. Stav se ukládá každých 5 sekund a při odchodu; při násilném ukončení může několik posledních sekund chybět. Živá vysílání, pokud je přehrávač rozpozná, se do pokračování neukládají. Tato funkce nevyžaduje API klíč.

Ověření: `gradlew :app:assembleDebug :app:lintDebug :app:testDebugUnitTest` a `node tests/player.test.cjs`. Na reálné TV zkontrolujte posouvání většího archivu, načtení další stránky, návrat z videa, podržení OK a rozdílné pozice stejného videa v obou profilech.

## Sestavení aplikace

Otevřete složku v Android Studiu a spusťte konfiguraci `app`. Projekt vyžaduje JDK 17 a Android SDK 36.

## Přehrávání a oficiální rozhraní YouTube

Od verze 0.5.0 aplikace používá jen oficiální rozhraní Googlu, soustředěná ve vlastní
knihovně [youtube-official](youtube-official/):

- **přehrávání**: oficiální YouTube IFrame přehrávač přes celou obrazovku. Aplikace ho
  nikdy nepřekrývá; OK pozastaví / spustí, šipky vlevo a vpravo posunou o 10 s.
  Kvalitu a titulky řídí přímo YouTube.
- **hledání** (Správce → Přidat nové video): YouTube Data API v3 se SafeSearch
  a jen s videi, která lze vložit do přehrávače. Je potřeba vlastní API klíč
  (zdarma, asi 100 hledání denně), aplikace si o něj sama řekne.
- **archiv kanálů a odkazy s @jménem**: YouTube Data API v3 (stejný klíč).
- **názvy videí**: veřejné rozhraní oEmbed, **novinky kanálů bez klíče**: veřejný RSS kanál.

Některá videa autoři nepovolují přehrávat mimo YouTube; aplikace to oznámí. Bez
přihlášeného YouTube Premium může přehrávač zobrazovat reklamy.

## Časové limity

Správce → **⏱ Časové limity**: denní limit pro každý profil (bez limitu, 30, 45, 60, 90, 120 min).
Počítá se jen skutečné přehrávání. V profilu je vidět zbývající čas. Po vypršení se video zastaví
a ukáže se „Pro dnešek je to všechno“; rodič může s PINem přidat 15, 30 nebo 60 minut jen pro dnešek.
Limity se slaďují mezi TV a propojeným tabletem, odkoukaný čas se počítá na každém zařízení zvlášť.

## Tablet a telefon s Androidem

Stejné APK funguje i na tabletu a telefonu jako samostatná dětská aplikace: vlastní profily,
povolená videa a přehrávání, bez TV. Videa se přidávají z aplikace YouTube na tom samém zařízení:
**Sdílet → Bezpečné video → profil**. Ve stejné nabídce je i položka *Poslat do televize…*.
Správce na tabletu ukáže návod a tlačítko *Otevřít YouTube*.

### Společné profily s TV

Tablet nebo telefon lze propojit s TV (Správce → **Propojit s TV**, nebo QR kódem z TV). TV je
domácí centrála: zařízení si pamatuje své změny (nové profily, přidaná a odebraná videa,
kanály, kategorie), doma je pošle do TV (`POST /api/sync/ops`) a převezme stav TV
(`GET /api/sync/state`). Slaďuje se při otevření aplikace, každou minutu a krátce po každé změně.
Mimo domov zařízení funguje se svou kopií. Rozkoukaná videa a PIN zůstávají pro každé zařízení zvlášť.

## Sdílení videí z telefonu (bez API klíče)

V aplikaci YouTube na telefonu: **Sdílet → Bezpečné video → profil**. Video se přes domácí
Wi-Fi hned uloží do TV.

- **Android telefon:** stejné APK jako na TV. Na telefonu se aplikace spustí v režimu sdílení
  (pozná to podle toho, že zařízení není televize), objeví se v nabídce Sdílet a televizi najde
  sama (DNS-SD `_bezpecnevideo._tcp`), jinak si řekne o adresu. Aktualizuje se stejně jako na TV.
- **Spárování QR kódem:** ve Správci na TV je QR kód. Telefon ho naskenuje fotoaparátem a otevře
  stránku TV `/sdilet`, která si zapamatuje kód. Na Androidu nabídne APK a tlačítko
  *Spárovat aplikaci* (odkaz `bezpecnevideo://pair`), na iPhonu ukáže zkratku.
- **iPhone:** zkratka s jedinou akcí *Otevřít URL* `http://<TV>:<port>/sdilet?url=` + *Vstup zkratky*.
  Sdílet → Bezpečné video otevře stránku s náhledem a tlačítky profilů.
- Na TV to obsluhují `GET /api/share/profiles` (JSON), `GET /api/share/profiles.txt`
  (jména profilů, jedno na řádek) a `POST /api/share/add` s JSON `{"url": …, "profile": …}`
  a hlavičkou `X-Bezpecne-Video: <kód z TV>`. Odpověď je čitelná věta, například „✓ Přidáno – Matýsek: …“.
- **Párování (DEV):** stránka správy z PC i sdílení z telefonu vyžadují šestimístný kód, který TV
  ukazuje jen ve Správci (za PINem). Prohlížeč i telefon si ho pamatují. Tlačítko **Nový kód**
  odpojí všechna dosud spárovaná zařízení. Po 10 chybných kódech se zadávání na minutu zablokuje.

## Stabilní a vývojová verze na jedné TV

Aplikace má dvě varianty, které jdou nainstalovat vedle sebe:

| Varianta | Větev | Název na TV | Balíček | Aktualizace z GitHubu | Port správy z PC |
|---|---|---|---|---|---|
| `stable` | `main` | Bezpečné video | `cz.petr.bezpecnevideo` | běžná vydání `vX.Y.Z` | 32795 |
| `dev` | `develop` | Bezpečné video DEV (ikona s nápisem DEV) | `cz.petr.bezpecnevideo.dev` | jen předběžná vydání `vX.Y.Z-dev.N` | 32796 |

- Každá varianta má **vlastní data**: profily, povolená videa, PIN i API klíč. DEV začíná
  prázdná s výchozím PINem `2468`.
- Stabilní aplikace předběžná (pre-release) vydání nevidí, takže ji DEV verze nikdy nepřepíše.
- Sestavení: `gradlew :app:assembleStableDebug` nebo `gradlew :app:assembleDevDebug`.
- Vydání DEV: zvýšit `devBuild` v `app/build.gradle.kts`, sestavit `assembleDevDebug` a na GitHubu
  vytvořit **pre-release** s tagem `v<verze>-dev.<devBuild>` a přiloženým `app-dev-debug.apk`.
- První instalace DEV na TV: stáhnout `app-dev-debug.apk` z GitHubu, např. aplikací
  *Downloader*, nebo `adb install app-dev-debug.apk`. Další verze už nabídne aplikace sama.

### Návrat ke starší verzi

Android nedovolí běžnou instalací přejít na nižší verzi. Možnosti:

1. **Vyzkoušet jen DEV:** když DEV nefunguje, stačí ji odinstalovat. Stabilní aplikace zůstane
   beze změny.
2. **Vrátit stabilní aplikaci a zachovat data:** stáhnout starší APK z GitHub Releases
   a z počítače spustit `adb install -r -d app-debug.apk`. Funguje, protože jde o ladicí sestavení.
3. **Bez počítače:** odinstalovat a nainstalovat starší APK. Tím se ale smažou profily,
   povolená videa a PIN.

## Licence

Projekt je distribuován pod GPL-3.0-or-later, viz [LICENSE.md](LICENSE.md). Používá
ZXing a AndroidX RecyclerView.
