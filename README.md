# Brawl Recompiled for Android

An unofficial Android build of [Brawl Recompiled](https://github.com/josiahg2502-glitch/BrawlRecompiled) by
JosiahG: **Super Smash Bros. Brawl** statically recompiled to native ARM64 code with
[WiiCompiled](https://github.com/patchzyy/Wiicompiled), no emulator. Made for Android handhelds (tested on the
AYN Thor) and phones with a controller. All the credit for the port itself goes to JosiahG and the WiiCompiled
authors; this fork adds the Android app and its features. If you are JosiahG and want this taken down, open an
issue and it will be.

**No game data or game code is included.** You make the game from your own copy, one of two ways:

- **On the device (no PC needed):** the *builder* APK holds only the tools: a translator, clang and lld, and the
  game-independent runtime. Pick your disc image in the app and the device translates and compiles the game
  itself (about 50 minutes on the AYN Thor). This APK contains nothing from the game, so it can be shared.
- **On a PC:** the PC builder below makes an APK with the game already compiled in. That APK contains code
  translated from your disc and is for you alone. Don't share it.

### US and European region switching

The on-device builder (0.5.11 and later) and [dual-region PC build](wiicompiled/projects/brawl/PAL.md#combined-local-launcher)
automatically detect US (RSBE01) and European PAL (RSBP01) discs. To switch
between regions, import your own **European PAL ISO** alongside your US copy.
Once both are installed, use the switch below **Play**. You only need to
import and build each copy once. PAL supports English, French, German, Spanish and Italian.

**Mods are region-specific.** Each region keeps its own installed mods, active
mod selection, saves and settings. Switch back to pick up where you left off.
For example, Super Smash REX stays on the US side while you play PAL. On the
AYN Thor we switched US → PAL → US and completed a four-player REX match
without reinstalling or reselecting the mod.

### Android features

- Runs natively on arm64 Android 11+ with Vulkan; any controller works as a GameCube controller
- Dual-screen handhelds (AYN Thor): a companion on the bottom screen with a live match HUD (damage, stocks, the
  match clock, CPU labels) and every fighter's special moves and the controls; touching it never takes the
  controller away from the game. With a BrawlEx mod such as REX, the mod's added fighters show up by name in the
  HUD and in the Moves list
- External screens (USB-C, docks): the game starts on the external screen, with no companion; unplugged, it comes
  back to the device without restarting
- Mods: Settings > Mods > Add a mod installs a build from its Wii download (a .zip, a .raw SD image, or the folder a .rar or .7z
  was extracted to), and picks Auto, Vanilla Brawl or one SD card build (REX, Project+, Project+Ex, Brawl Minus,
  Legacy XP). The app's folder (SD for mods, saves, settings) is in the Files app as "Brawl Recompiled".
  See [Installing mods on Android](MODS-ANDROID.md)
- Single-screen devices (AYN Odin, Retroid Pocket, phones) just run the game
- Touch controls for phones and tablets: an on-screen GameCube controller (analog stick, A, B, X, Y, L, R, Z, a
  C-stick and Start). It shows while no controller is connected and hides when one is (Settings > Controls: Auto,
  On or Off, and its opacity)
- Speed work for handhelds: graphics commands are decoded on their own thread, the hot threads stay off the slow
  CPU cores, big stage display lists are cached, and REX's patched fighter module runs natively instead of
  interpreted. On the AYN Thor a 4-fighter REX match on Kalos League holds 60 fps. Switches for comparing (`adb shell
  setprop <name> <value>`, all live): `debug.brawl.gxthread 0` decodes graphics on the game thread again,
  `debug.brawl.affinity 0|1|2` (any core / off the slow cores, the default / game thread on the fastest core),
  `debug.brawl.dlcache 0` the old display-list cache
- Renders at the screen's resolution by default, up to 1080p (a 4-fighter REX match on Kalos League holds 60 fps at
  1080p on the AYN Thor). Faster devices can pick Match screen (full) or a fixed scale up to 4x in Settings > Display

### Building the APK (Windows or Linux PC)

You need your own Brawl disc (USA, RSBE01) as a `.wbfs` (split `.wbf1` parts are joined automatically), a plain
`.iso`, or a folder from Dolphin's *Extract Entire Disc* (convert `.rvz`/`.wia`/`.ciso` to `.iso` in Dolphin first),
an x86-64 PC with 8 GB of RAM or more, about 25 GB of free space, and Python 3.9+ (the Windows launcher offers to
install it).

1. Download this repository (*Code > Download ZIP*, or `git clone`) and unpack it somewhere with a short path
   (on Windows, e.g. `C:\BrawlAndroid`).
2. Start the builder: **`Build for Android.cmd`** on Windows, **`build-for-android.sh`** on Linux. It opens in your
   browser (it runs on your PC only).
3. Pick your copy of Brawl, accept the Android SDK license terms, and press **Build the app**.
4. Plug in your device with USB debugging on and press **Install**.

The first build downloads its tools into `toolchain/` (Android SDK + NDK, CMake, Ninja, JDK 21, Gradle, .NET 8;
about 3 GB), then translates and compiles the game: about an hour of CPU time, 15 to 40 minutes on most PCs. Logs
go to `build-logs/`. Without the GUI: `python tools/android-builder/builder.py <disc> --accept-android-licenses`.

On first start the app asks for the game's files: copy the extracted disc folder (the build leaves one in
`Disc/DATA`), or a zip of it, to the device and pick it. Your saves stay in the app's folder.

### Building on the device

Download **BrawlRecompiled-builder.apk** from [Releases](https://github.com/RenaeTheRaven/BrawlRecompiled-Android/releases)
(or make it yourself: [tools/ondevice/README.md](tools/ondevice/README.md)). It contains no game code or data, only
the build tools, so it can be shared.

**What you need**

- An arm64 device with Android 11+ and Vulkan. The builder checks total RAM automatically. At 8 GiB or less,
  it uses one worker and stores intermediate translation data on disk. A first build can take several hours.
  On larger devices, compilation drops to one worker if Android reports memory pressure, less than 2 GiB
  available, or severe thermal throttling. It restores workers gradually when conditions improve.
- About 12 GB free per region during the build (8 for the game files, 3 to 4 for the build). About 0.5 GB of the build is kept
  afterwards so that app updates take seconds (see below)
- Your own **Super Smash Bros. Brawl**, US (RSBE01) or PAL (RSBP01), disc revision 1, as a `.wbfs` (split: the `.wbfs` and its `.wbf1`), a plain
  `.iso`, or the folder Dolphin's *Extract Entire Disc* makes (or a zip of it). Convert `.rvz`/`.wia`/`.ciso` to
  `.iso` in Dolphin first

**Build and play**

**Updating from stable 0.5.15 or 0.5.16?** Install 0.5.17 over it. Keep your existing installation and saves.
The experimental Test 1 and Test 2 apps use separate storage. Back up their saves before removing them.

**Updating from 0.5.14 or earlier? Back up your saves before uninstalling.** Version 0.5.15 switched from the Android debug certificate to a dedicated release certificate. Android will reject an in-place update from 0.5.14 or earlier. Future official builds will use the new key.

1. Close the game. Copy the entire Brawl Recompiled folder from the Android Files app to a computer or another location outside the app. With ADB you can use `adb pull /sdcard/Android/data/local.brawlrecompiled/files Brawl-backup`.
2. Verify your backup opens and contains your saves, including `autosv0.bin` and `autosv1.bin` for each region you play. Keep your original disc image. If you cannot verify the backup, **do not uninstall**.
3. Uninstall the old app, install the new builder and rebuild from your own disc. Select the matching region and use **Import Save…** with the backed-up NAND title's `data` folder (US 52534245, PAL 52534250). Keep the backup until you verify your progress.

**Fresh installation**

1. Install the APK and open it. If switching from a PC build, follow the backup steps above first.
2. Tap **Import Disc Image (.wbfs / .iso)…** and pick your disc (for a split `.wbfs`, select both files), or
   **Import from Extracted Game Data Folder…** / **Import Game Data Zip…** for a Dolphin extract. The app reads the
   disc and checks the game.
3. Tap **Build the Game**. The app links the game's modules, translates its code, compiles about 600 files and
   links the game: about 40 to 50 minutes on the AYN Thor. Keep it charging. You can leave the app while it builds;
   a build that gets stopped carries on where it left off. **Export Logs…** saves build, runtime and crash
   diagnostics as a ZIP. Crash reports are also kept in the app's **Brawl Recompiled > Logs** folder in Files.
4. When it says the game is built, tap **Play**.

**Build time and display (0.5.12)**

The launcher and build notification show estimated time remaining. Early estimates
use approximate Thor timings and worker count. Compilation uses recent measured progress
and excludes files already built. **Keep screen awake while building** is on by
default while the launcher is visible. The build can continue in the background,
but normal display timeout applies there. This does not change system sleep,
fan or OLED settings.

**Import a save (0.5.12)**

Select the matching game region and tap **Import Save…**. Choose the extracted
Brawl `data` folder or a ZIP of that one folder. Include both `autosv0.bin` and
`autosv1.bin` and the other save files. For Dolphin or Brawl Recompiled, look
under `NAND/title/00010000/52534245/data` (US) or `52534250/data` (PAL).
Encrypted Wii `data.bin` exports must be extracted first.

Confirm replacement only if you want to replace all progress for the active region.
The app moves the previous save to **Save backups** in the region's files directory
(US at the app root, PAL under `RSBP01`). To restore it, import that backup folder.

**Smash Universe (0.5.14)**

For US Brawl, import the complete SD image, ZIP or extracted folder. If an older import only installed the codes folder, reimport the full card and select PROJECTM under **Settings > Mods**. See the [mod guide](MODS-ANDROID.md) for compatibility details.

**Mod diagnostics (0.5.13)**

If the game starts without your mod, open **Settings > Mods > Check mods**.
Use **Copy report** to share the selection, file checks and recent runtime evidence.
**Export Logs…** includes the same report as `mod-diagnostics.txt`.

**Mods (REX, Project+ and more)**

Step by step, with download links: **[Installing mods on Android](MODS-ANDROID.md)**.

In **Settings > Mods**, tap **Add a mod…** and pick the build's Wii (console) download: its .zip, a FAT16/FAT32 .raw SD image, or for a .rar
or .7z (REX's is one) the folder you extracted it to with a file manager. The app finds the build inside (the folder
holding `RSBE01.GCT` for US or `RSBP01.GCT` for PAL), copies it onto the virtual SD card and chooses it; the same menu switches
between builds (Auto picks the first one found) and Vanilla Brawl. Mods need no rebuild. The SD card is the `SD` (US) or `RSBP01/SD` (PAL)
folder of the app's folder, which the system's Files app lists as **Brawl Recompiled** (Settings > Mods > Check mods > Open in
Files): costumes and stages for a build's `pf` folder can be copied in there. On a dual-screen device the
companion reads the mod's BrawlEx fighter list, so REX's added fighters (Lyn, Sora, Elizabeth, Dragon King and the
rest, about 110) appear by name on the HUD cards and in the Moves list. Their move lists aren't included; Brawl's
own fighters keep theirs.

**App updates**

The device keeps the game's compiled code after a build. When an update only changes the app or its runtime, the
launcher shows **Update the Game**, which links the game again in a few seconds. An update that changes how the game
is translated or compiled asks for a full build again. (Coming from builder 0.5.3, which didn't keep the compiled
code, the first update needs one full build.) Builder 0.5.4 to 0.5.10 is a relink only.

### Licenses

WiiCompiled (`wiicompiled/`) is GPL-3.0, and so are this fork's Android additions. The rest of Brawl Recompiled
(the PC launcher, server and tools) is JosiahG's and has no license of its own; it is kept here as it is upstream.
The modules are linked with addresses from [doldecomp/brawl](https://github.com/doldecomp/brawl) (CC0), which the
build downloads.

---

*The original README for the PC version follows.*

## Brawl Recompiled (PC)

A native PC port of **Super Smash Bros. Brawl** (Wii, 2008), made by statically recompiling the game's PowerPC code
(main.dol and all 126 `.rel` modules) to C++ with [WiiCompiled](https://github.com/patchzyy/Wiicompiled). No
emulator: the game runs as a Windows program.

![Donkey Kong vs the Ice Climbers on Castle Siege, rendered at 4K](screenshots/05_castle_siege.jpg)

**Work in progress.** What works today: boot, saves, every menu tested so far, VS battles, the attract demos,
Classic mode's start, and the Subspace Emissary's opening (cutscenes and the first battle). Project+ and
Project+Ex load from the virtual SD card and play matches with their own characters and stages; REX, Brawl
Minus and Legacy XP load the same way (see Mods).

## Screenshots

Rendered at 4K (shown here at 1080p).

| | |
|---|---|
| ![Opening](screenshots/01_opening.jpg) | ![Main menu](screenshots/02_main_menu.jpg) |
| ![Character select](screenshots/03_character_select.jpg) | ![Stage select](screenshots/04_stage_select.jpg) |
| ![Castle Siege](screenshots/06_castle_siege_2.jpg) | ![The Subspace Emissary: Kirby](screenshots/07_subspace_kirby.jpg) |
| ![The Subspace Emissary: Kirby vs Mario](screenshots/08_subspace_vs.jpg) | ![The Subspace Emissary's first battle](screenshots/09_subspace_battle.jpg) |
| ![REX's roster](screenshots/10_rex_roster.jpg) | ![A REX match: Ivysaur vs Incineroar](screenshots/11_rex_match.jpg) |
| ![The options menu](screenshots/12_options_menu.jpg) | ![Save states and fast-forward](screenshots/13_save_states_fast_forward.jpg) |
| ![Cheats](screenshots/14_cheats.jpg) | ![The giant fighters cheat](screenshots/16_giant_fighters_cheat.jpg) |

![Battlefield on a 32:9 screen: more of the stage, the HUD kept in the middle](screenshots/15_ultrawide_32x9.jpg)

## Features

- Up to 4K and beyond (render resolution up to 8x), the game's own 16:9, and Fill Window for ultrawide screens up
  to 32:9: more of the stage to the sides, menus and HUD kept in proportion
- 120 fps frame interpolation, on by default (180 and 240 too; the game itself runs at 60)
- An options menu inside the game, in Brawl's own style (F10, Home on a controller, or OPTIONS on the title card):
  graphics, audio, controls, gameplay, cheats, mods, online play and updates. No separate launcher: the game starts
  straight away, and its title card has START, OPTIONS and ONLINE buttons for a controller, the mouse or a touch screen
- Save states (F5 / F7, three slots), fast-forward (F8, 2x to 4x) and fast menus
- Cheats: Gecko codes in Dolphin's format, switched on and off while you play; nine tested codes come with it
- Every gamepad is a GameCube controller, with its buttons remappable in the game (Nintendo or by-position
  layouts); keyboard and mouse for any player; real Wii Remotes over Bluetooth
- Installs from your own disc image (.iso, .ciso, .wbfs) or an already extracted game folder, and updates itself
- Saves in `UserData\NAND`, compatible in layout with a Wii's
- A virtual SD card (`UserData\SD`), so the game's own SD features and SD-based mods work
- Gecko codes and Project+-style mods (see below)
- Online play between Brawl Recompiled players (see below)
- Windows (with a build for processors without AVX2) and Linux / Steam Deck

**No game data is included**: the game's files are read from your own copy of the game.

## Mods

Brawl mods are installed the way they are on a Wii's SD card:

- **The SD card** is the folder `Play\UserData\SD` (made at the game's first start; while it is empty the game
  has no card). Options > Mods > Add a mod copies a build in from its extracted download, or copy a mod's SD card
  contents into it yourself (for Project+: the
  `Project+`, `private` and `apps` folders from the Wii download). At start the game gets a FAT32 card
  (`UserData\Cache\sd_card.raw`, rebuilt only when the folder changes) whose files are read straight from that
  folder, so a mod takes no extra disk space; files the game writes to the card go back into the folder when it
  exits. A card over 2 GiB is an SDHC card, which Brawl reads only with a
  mod's SDHC support (Project+ has it). A Dolphin `sd.raw` placed at `UserData\sd.raw` is used directly instead.
- **Gecko codes**: the `RSBE01.GCT` of the card folder chosen in Options > Mods ("Build to play",
  `[mods] sd_codes` in `Config.toml`), else the first folder with one (`UserData\SD\Project+\RSBE01.GCT`), else
  `UserData\Codes\RSBE01.gct`, is installed with USB Loader GX's code handler, honouring a `gc.txt` beside it
  (code list address, hook type, pokes) exactly as the mods' own loaders do: the handler runs once before the
  game's first instruction and then at every frame.
- Code the codes patch runs in a built-in PowerPC interpreter; everything else stays native. Modules a mod
  replaces (every fighter in Project+, the character select and the whole melee engine in Project+Ex and REX)
  run in the interpreter too, at full speed.

Several builds can share one card; "Build to play" picks the one that runs, and "Vanilla Brawl (no mods)" plays
the unmodded game whatever the card holds (no codes and no card). The builds tried, each copied from
its Wii (console / "hackless") download into `UserData\SD` as the folder named here:

| Build | Card folder | Get it from |
|---|---|---|
| Project+ 3.2.1 (Knuckles, Mewtwo, Roy, …) | `Project+` | [projectplusgame.com](https://projectplusgame.com) (Wii "Lite") |
| Project+Ex 1.7 (BrawlEx: Ridley, Waluigi, Sceptile, Dark Samus, …) | `P+Ex` | [KingJigglypuff/project-plus-ex](https://github.com/KingJigglypuff/project-plus-ex/releases) (Wii zip) |
| Super Smash REX Release 0½ (PMEX Remix's successor, 100+ fighters) | `rex_` | [rexbuild.site/downloads](https://www.rexbuild.site/downloads) (Wii .rar) |
| Brawl Minus 5.1.5 | `Minusery` | [brawlminus.net](https://brawlminus.net/) (Console zip) |
| Legacy XP 2.11 | `LegacyXP` | [unofficialsmashlegacy.weebly.com](https://unofficialsmashlegacy.weebly.com/legacy-xp.html) (Wii) |

Only that folder is needed (the downloads' `apps`, `private`, `codes` and loader files are for a real Wii). Setting
up the card after adding a build takes seconds (the title card shows it). Costumes, stages and movesets from [Brawl Vault](https://forums.kc-mm.com/Gallery/)
install into a build's `pf` folder exactly as on a Wii.

## Online play

Press **F9** in the game (or Options > Online):

- **Host a room** for 2 to 4 players: list it publicly, or keep it to friends, who join with its 5-letter room code.
- **Find rooms** shows public rooms, rooms on your network and rooms over [Tailscale](https://tailscale.com).
- **Join with a code** takes a friend's room code (or an IP address).
- Starting a room hands everyone the host's save and restarts every game into the match together.

### Multiple local players on LAN

Use matching builds with shared LAN support (Android 0.5.17) and the same game region and mods on every device. Connect controllers in player
order. Choose **Host a room**, set the total capacity to 2–4, choose **This network only**, then set
**Players on this device**. Leave at least one seat for another device. Guests can use **Find rooms** or
enter the host IP and choose how many seats to take when more than one is free.

For two players on Thor and two on Linux, host a four-player room with two local players and join with two.
The host controls P1 and P2. The guest's first and second controllers control P3 and P4. Public and
room-code games still use one player per device.

For SD folder mods, LAN sessions build a temporary virtual card from the active folder. Use the same
version and files on all devices. Writes to this temporary card stay separate from your installed mod.
The host keeps the game save. If room discovery cannot cross your router, save the host IP in the
Android launcher’s network devices list, then open **Find rooms**.

Run `tools/test-lan-ports.sh` after building the Linux engine to check the lobby and UDP input relay.

### Internet connections

Over the internet the games connect directly to each other, with no port forwarding: a free matchmaking server only
introduces them (see `server/`). A few home and mobile connections can't be reached that way; if a code never
connects, Tailscale gets around it.

Every player needs the same build: vanilla, or the same mod (the Mods page; online with a mod is new, and works best
when everyone's `UserData\SD` folder is a copy of the same download). The games run in lockstep: each
frame's controller input is all that is sent, and the games check every frame that they still match. A player's
own controller (port 1) is their player number in the room. Each frame waits for every player's input, so a slow
connection adds input delay (2 to 8 frames, picked from the ping when the room starts). Cross-play with Dolphin
(Brawl Online, Slippi-style netplay) is not possible: those run an emulator, and the games would not stay in step.

## Building from source

You need Windows, Python 3, 16 GB of RAM and your own disc image (USA, RSBE01). The toolchain is shared with the
Super Paper Mario port's `toolchain\` folder.

```powershell
# Extract your disc image to Disc\DATA, then:
copy Disc\DATA\sys\main.dol game\main.dol
# Every module pre-linked at its home, plus main_translate.dol (main.dol with the resident modules and the
# Gecko code handler) for the translation:
python wiicompiled\projects\brawl\tools\build_modules.py Disc\DATA\files\module extras\brawl-decomp\config\RSBE01_02 game\brawl_modules.rel wiicompiled game\main.dol
powershell -ExecutionPolicy Bypass -File tools\build-brawl.ps1 -SkipTools
```

`build-brawl.ps1` translates the game and compiles it into `Play\SuperSmashBrosBrawl.exe` and
`Play\engine_usa.dll` (`-SkipTranslate` recompiles only the runtime). The function map comes from the
[Brawl decompilation](https://github.com/doldecomp/brawl), cloned into `extras\brawl-decomp`.

The release (`Brawl Recompiled.exe` plus a hidden `engine\` folder) is made by `tools\build-launcher.ps1` (the
launcher, Windows and Linux, with a portable .NET SDK) and `tools\package-brawl.ps1 -Zip`; `tools\build-linux.sh`
and `tools\package-linux.sh` make the Linux download in WSL from the same translation.

| Folder | What it is |
|---|---|
| `wiicompiled/translator` | PowerPC to C++ static recompiler (C#) |
| `wiicompiled/runtime` | Runtime and Wii SDK HLE (OS, DVD, NAND, SD, WPAD/KPAD, AX audio, VI, GX) |
| `wiicompiled/aurora-main` | Aurora: Wii GX on WebGPU (Dawn / Direct3D 12) |
| `wiicompiled/projects/brawl` | This game's project: function map, module layout, code handler, tools |
| `launcher` | The launcher (WinForms; `linux\` is the same pages in Avalonia) |
| `tools` | Build and packaging scripts |

## Credits

- **Port:** JosiahG
- **[WiiCompiled](https://github.com/patchzyy/Wiicompiled)** (the recompiler and runtime) by patchzyy and
  contributors, GPLv3
- **Aurora** by Luke Street, MIT; Dawn, SDL3 and the other components listed in
  [`wiicompiled/THIRD-PARTY-NOTICES.md`](wiicompiled/THIRD-PARTY-NOTICES.md)
- **Gecko code handler:** USB Loader GX's `codehandleronly` (Gecko OS), GPL
- **[FatFs](http://elm-chan.org/fsw/ff/)** by ChaN (the SD card image), 1-clause BSD
- **Dolphin Emulator** for the reference behaviour of the SD slot and data files (DSP coefficients, Wii system
  files), GPL-2.0-or-later
- Symbol names from the [Brawl decompilation](https://github.com/doldecomp/brawl) and Dolphin's signature database

## License

GPLv3, see [`wiicompiled/LICENSE`](wiicompiled/LICENSE). Bundled third-party components keep their own licenses.

Super Smash Bros. Brawl and all related characters are trademarks and copyrights of Nintendo, HAL Laboratory and
their respective owners. This is an unofficial fan project, not affiliated with or endorsed by Nintendo. This
repository contains no game code or data; the game's disc data is read from your own copy of the game.
