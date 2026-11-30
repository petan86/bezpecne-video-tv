# Bezpečné video 0.5.0

Aplikace používá už jen oficiální rozhraní YouTube a Googlu.

## Novinky

- NewPipe Extractor je nahrazený vlastní knihovnou `youtube-official`, která
  používá jen oficiální rozhraní: YouTube IFrame přehrávač, YouTube Data API v3,
  oEmbed a veřejné RSS kanály.
- Videa hraje oficiální YouTube přehrávač přes celou obrazovku.
  **OK** pozastaví nebo spustí video, **šipky vlevo/vpravo** posunou o 10 s.
- Po skončení videa se místo přehrávače ukáže obrazovka **Další video**
  s odpočtem a tlačítky **Přehrát hned** / **Zpět na videa**.
- Hledání ve Správci používá YouTube Data API se SafeSearch a ukazuje jen
  videa, která jde přehrát v aplikaci. Napoprvé si aplikace řekne o API klíč.
- Odkazy na kanál s @jménem se dohledávají přes oficiální API, ne stahováním
  stránek YouTube.

## Co se změnilo

- Nabídka kvality a titulků od aplikace zmizela, řídí je přímo YouTube přehrávač.
- Videa, jejichž autor zakázal přehrávání mimo YouTube, nejdou pustit; aplikace to oznámí.
- Bez přihlášeného YouTube Premium může přehrávač zobrazovat reklamy.
- Přednostní výběr českého zvuku (např. CrunchLabs) už aplikace neřídí.
- Hledání vyžaduje vlastní bezplatný API klíč (asi 100 hledání denně).
