# Pomagalo

Nativna Android aplikacija za **Teenage Engineering EP-133 K.O. II** preko **USB-C** kabela (bez rootanja i bez računala).

---

## Što uključuje

### 1. `SVIRAJ` — Dodirni MIDI kontroler
- **Klavijatura i ljestvice (za `KEYS` mod na EP-133):**
  - Multi-touch kromatska klavijatura (2 oktave) + ljestvice (*Dur, Mol, Pentatonika, Bluz, Dorijska*) s izborom osnovnog tona i oktave.
  - **Akordi jednim dodirom** (*Off / Trijada / Septakord*).
- **12 padova osjetljivih na jačinu (Grupe A, B, C, D):**
  - Točan K.O. II raspored (`7 8 9 / 4 5 6 / 1 2 3 / . 0 ENT`) s provjerenim MIDI notama (`A: 36–47`, `B: 48–59`, `C: 60–71`, `D: 72–83`).
- **Transport, MIDI Clock i FX:**
  - `▶ PLAY / ■ STOP`, podešavanje tempa (**BPM** + 24 PPQN MIDI Clock Out), izbor MIDI kanala (`Ch 1–16`), te klizači za **FX X (CC 12)**, **FX Y (CC 13)** i **MOD (CC 1)**.

### 2. `SAMPLEOVI` — Upravljanje sampleovima (svih 999 slotova preko USB-MIDI SysEx)
- Pregled svih zauzetih slotova (filtriranje po bankama `001–099` … `900–999`) i ukupno zauzeće memorije.
- **▶ Sviraj KO2** — preslušavanje samplea izravno na EP-133 hardveru.
- **⬇ Valni oblik / Spremi WAV** — preuzimanje samplea s EP-133, prikaz valnog oblika, lokalno preslušavanje i spremanje kao `.wav`.
- **⬆ Učitaj WAV (s Trim + Mono 46.875 Hz editorom)** — odaberi `.wav` s telefona/tableta, odreži početak i kraj prstom na valnom obliku, automatski konvertiraj u nativni **46.875 Hz** format (s opcijom Mono radi uštede 50% memorije) i pošalji u bilo koji slot (`1–999`).
- **✕ Obriši** — sigurno brisanje odabranog slota uz potvrdu.

### 3. `PROJEKTI` — Backup i Restore projekata (P01–P09)
- Pregled projekata na uređaju.
- **Backup pojedinog projekta (`.tar`)** ili **Backup svih projekata odjednom (`.zip`)**.
- **Vrati (Restore) projekt (`.tar`)** s automatskim ponovnim učitavanjem na EP-133.

---

## Upute za korištenje

1. Instaliraj [`dist/Pomagalo-v1.1.apk`](dist/Pomagalo-v1.1.apk) na svoj Android tablet ili telefon (Android 8+).
2. Spoji **EP-133 K.O. II** i Android uređaj **USB-C podatkovnim kabelom** i uključi EP-133.
3. Otvori **Pomagalo** — gornja točkica automatski pozeleni čim prepozna EP-133 (po potrebi pritisni **Traži USB**).
4. **Preporučene MIDI postavke na EP-133** (`SHIFT + ERASE` → upiši kod → `ENTER`):
   - `110` (`mid.chn.all`) — svi padovi primaju i šalju MIDI (`A: 36–47`, `B: 48–59`, `C: 60–71`, `D: 72–83`) i FX X/Y (`CC 12/13`) rade.
   - `101` (`mid.clk.in`) — EP-133 prati BPM i `▶ PLAY` / `■ STOP` iz aplikacije (`CLK:Auto` ili `CLK:App`).
   - `102` (`mid.clk.out`) — aplikacija prati BPM i `PLAY/STOP` sa samplera (`CLK:Auto` ili `CLK:KO2`).
   - Tipka `KEYS` na EP-133 — za sviranje kromatske klavijature i akorda iz aplikacije.

---

## Kompajliranje iz koda
```bash
./build-apk.sh
# Rezultat: dist/Pomagalo-v1.1.apk
```
