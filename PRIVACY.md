# Zásady ochrany osobních údajů – Bezpečné video

*English version below.*

Platí pro aplikaci **Bezpečné video** z Google Play (balíček `cz.petr.bezpecnevideo.play`).
Účinnost od: DOPLNIT DATUM VYDÁNÍ

## Stručně

- Aplikace **nesbírá žádné osobní údaje** a nic neposílá autorovi aplikace.
- Nemá **reklamy**, **analytiku** ani **účty**.
- Vše, co rodič nastaví, zůstává **jen v zařízení**, kde aplikace běží (a v TV, se kterou ho rodič
  sám propojí v domácí síti).

## Co aplikace ukládá v zařízení

- Profily (jméno nebo přezdívka a obrázek, které zadá rodič).
- Seznam videí povolených rodičem, jejich názvy a kategorie, a fronta videí poslaných přes Sdílet,
  která ještě čekají na přiřazení dítěti (sdílí se jen s vašimi propojenými zařízeními v domácí síti).
- Rozkoukaná videa (kde dítě skončilo) a dnes odkoukaný čas kvůli časovým limitům.
- Rodičovský PIN, uložený jen jako bezpečný otisk (hash), ne jako čitelný text.
- Kód pro spárování počítače nebo telefonu v domácí síti.

Tyto údaje se nezálohují do cloudu a smažou se odinstalováním aplikace nebo vymazáním jejích dat.

## Spojení s YouTube

- Videa se přehrávají **oficiálním vloženým přehrávačem YouTube** v režimu se zvýšenou ochranou
  soukromí (`youtube-nocookie.com`). Při přehrávání platí
  [zásady ochrany soukromí Googlu](https://policies.google.com/privacy) a
  [smluvní podmínky YouTube](https://www.youtube.com/t/terms). U videí označených jako „pro děti“
  YouTube podle svých pravidel nezobrazuje personalizované reklamy.
- Když rodič přidá odkaz, aplikace si u YouTube zjistí název videa (veřejné rozhraní oEmbed).
  Posílá se jen identifikátor videa.

## Přidávání videí

Na tabletu nebo telefonu rodič přidá video v aplikaci: vloží odkaz, nebo v aplikaci YouTube zvolí
Sdílet → Bezpečné video. Po otevření okna „Přidat nové video“ aplikace jednou nahlédne do schránky,
a pokud je v ní odkaz na YouTube, předvyplní ho. Schránku nikam neposílá ani neukládá.

## Domácí síť

Rodič může přidávat videa také ze stránky v počítači nebo telefonu ve **stejné domácí síti**. Stránku poskytuje
přímo aplikace, jen když je zapnutá, a chrání ji kód, který je vidět ve Správci (za PINem). Data
neopouštějí domácí síť a neprocházejí žádným serverem autora.

Rodič může také **propojit tablet nebo telefon s TV** (Správce → Propojit s TV, s kódem z TV). Propojená
zařízení si pak přímo v domácí síti vyměňují profily, povolená videa, kategorie a časové limity, aby
měla stejný obsah. TV se v domácí síti ohlašuje (mDNS), aby ji tablet našel. Rozkoukaná videa a PIN se
nevyměňují. Propojení lze kdykoli zrušit ve Správci.

## Děti

Aplikace je určená dětem pod dohledem rodičů. Děti v ní nic nevyplňují ani nesdílejí; obsah vybírá
výhradně rodič.

## Kontakt

Autor aplikace: Petr. E-mail: DOPLNIT KONTAKTNÍ E-MAIL

Změny těchto zásad budou zveřejněné na této stránce.

---

# Privacy Policy – Safe Video

Applies to the **Safe Video** app (Bezpečné video) from Google Play (package `cz.petr.bezpecnevideo.play`).
Effective from: FILL IN RELEASE DATE

## In short

- The app **collects no personal data** and sends nothing to the app's author.
- It has **no ads**, **no analytics** and **no accounts**.
- Everything a parent sets up stays **only on the device** where the app runs (and on a TV the parent
  links it with on the home network).

## What the app stores on the device

- Profiles (a name or nickname and a picture chosen by the parent).
- The list of videos the parent allowed, with their titles and categories, and the queue of videos
  sent with Share that still wait to be given to a child (shared only with your own linked devices on the home network).
- Watch progress (where a child stopped) and today's watching time for the time limits.
- The parent PIN, stored only as a secure hash, not as readable text.
- A code that pairs a computer or phone on the home network.

This data is not backed up to the cloud and is deleted when the app is uninstalled or its data is cleared.

## Connection to YouTube

- Videos play in the **official embedded YouTube player** in privacy-enhanced mode
  (`youtube-nocookie.com`). During playback the [Google Privacy Policy](https://policies.google.com/privacy)
  and the [YouTube Terms of Service](https://www.youtube.com/t/terms) apply. For videos marked
  "made for kids", YouTube does not show personalized ads under its own rules.
- When a parent adds a link, the app asks YouTube for the video title (public oEmbed interface).
  Only the video identifier is sent.

## Adding videos

On a tablet or phone the parent adds a video in the app: paste a link, or in the YouTube app choose
Share → Safe Video. When the "Add a new video" window opens, the app looks at the clipboard once and,
if it holds a YouTube link, fills it in. The clipboard is never sent anywhere or stored.

## Home network

A parent can also add videos from a page on a computer or phone on the **same home network**. The app
itself serves this page, only while it is open, and the page is protected by a code shown in the Parent
area (behind the PIN). The data does not leave the home network and does not pass through any server
of the author.

A parent can also **link a tablet or phone with the TV** (Parent area → Link with TV, using the code shown
on the TV). Linked devices then exchange profiles, allowed videos, categories and time limits directly on
the home network so they show the same content. The TV announces itself on the home network (mDNS) so
the tablet can find it. Watch progress and the PIN are not exchanged. The link can be removed at any
time in the Parent area.

## Children

The app is meant for children under parental supervision. Children do not fill in or share anything;
the parent alone chooses the content.

## Contact

App author: Petr. E-mail: FILL IN CONTACT E-MAIL

Changes to this policy will be published on this page.
