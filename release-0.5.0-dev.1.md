# Bezpečné video DEV 0.5.0-dev.1

První vývojová verze. Instaluje se **vedle** běžné aplikace, kterou nijak nemění.

## Instalace

- **TV:** stáhněte `app-dev-debug.apk`, například aplikací *Downloader*, nebo nainstalujte
  z počítače přes `adb install app-dev-debug.apk`. Na TV se objeví „Bezpečné video DEV“
  s ikonou s nápisem DEV.
- **Android telefon:** nainstalujte **stejný soubor**. V telefonu se aplikace sama přepne do
  režimu sdílení.
- Další DEV verze nabídne aplikace sama. Běžná aplikace DEV verze nevidí.

## Novinky oproti 0.4.x

- **Sdílení z telefonu bez API klíče:** YouTube → Sdílet → Bezpečné video DEV → profil.
  Video se přes domácí Wi-Fi hned uloží do TV. Pro iPhone je na stránce správy z PC
  návod na zkratku.
- **Jen oficiální rozhraní YouTube:** místo NewPipe vlastní knihovna `youtube-official`
  (oficiální YouTube přehrávač, YouTube Data API v3, oEmbed).
- **Ovládání přehrávače:** OK pozastaví nebo spustí video, šipka vlevo/vpravo posune o 10 s,
  podržení posouvá dál (po 10 s držení po 30 s).
- Po skončení videa obrazovka **Další video** s odpočtem.
- Hledání ve Správci používá YouTube Data API se SafeSearch a potřebuje bezplatný API klíč.
  Aplikace si o něj řekne.

## Omezení

- DEV má vlastní data: profily, videa, PIN (výchozí `2468`) i API klíč nastavte znovu.
- Kvalitu a titulky řídí YouTube přehrávač. Bez YouTube Premium se můžou objevit reklamy.
- Videa, která autor nepovolil přehrávat mimo YouTube, nejdou pustit.
