# Installing mods on Android

Brawl Recompiled for Android plays Brawl's big Wii mods (Super Smash REX, Project+, Project+Ex, Brawl Minus,
Legacy XP) from a virtual SD card, the way a Wii does. You install a mod from inside the app: no PC and no hidden
folders. Mods need no rebuild of the game.

You need builder **0.5.9 or newer** and a game that is already built (the start screen shows **Play**).
For the tested US Smash Universe card, import the full RAW image with its codes, gameconfig.txt and PROJECTM/pf files. The launcher recognizes the exact code list and runs part of the battle module in the interpreter to correct airborne movement. Check mod diagnostics for the compatibility message.


## Mods in builder 0.5.11 and later

Import your European PAL ISO alongside your US game to enable switching.
Select the region under **Play** before adding a mod. RAW images, ZIP files
and extracted folders must include the matching code file, `RSBE01.GCT` for US
or `RSBP01.GCT` for PAL. Renaming a file cannot convert a mod between regions.

The builder stores mods in `Android/data/local.brawlrecompiled/files/`
under `SD` (US) or `RSBP01/SD` (PAL). Each region remembers its own mod selection.
Switching regions preserves both sets of mods. The examples below use the US region.

## 1. Download the mod's Wii version

Get the mod's **Wii / console** download (not the Dolphin or "netplay" one):

| Mod | Download | File |
|---|---|---|
| Super Smash REX | [rexbuild.site/downloads](https://www.rexbuild.site/downloads) | Wii .rar |
| Project+ | [projectplusgame.com](https://projectplusgame.com) | Wii "Lite" .zip |
| Project+Ex | [KingJigglypuff/project-plus-ex](https://github.com/KingJigglypuff/project-plus-ex/releases) | Wii .zip |
| Brawl Minus | [brawlminus.net](https://brawlminus.net/) | Console .zip |
| Legacy XP | [unofficialsmashlegacy.weebly.com](https://unofficialsmashlegacy.weebly.com/legacy-xp.html) | Wii |

Save it to your device (your Downloads folder is fine).

## 2. If it is a .rar or .7z, extract it first

A **.zip** or a FAT16/FAT32 **.raw** SD card image can be used as it is: skip to step 3.

A **.rar** or **.7z** (REX is a .rar) has to be extracted first, with a file manager app that can open them (for
example ZArchiver or RAR from the Play Store): open the file, choose **Extract**, and remember the folder it makes.
Keep the whole extracted folder; the app finds the part it needs inside.

## 3. Add it in the app

1. Open **Brawl Recompiled** and tap **Settings**, then **Mods**.
2. Tap **Add a mod…**.
3. Choose **From a .zip** and pick the zip, **From a .raw SD card image** and pick a local image, or **From an extracted folder** and pick the folder you extracted
   (tap **Use this folder**, then **Allow**).
4. Wait for the copy to finish. The app says **"Added … to the SD card, and chose it"**.
5. Tap **Play**. The game starts with the mod.

That's it. The app looks inside what you picked for the mod's build (the folder holding `RSBE01.GCT`, such as
`rex_` or `Project+`), copies only that onto the SD card, and selects it.

## Switching between mods, or playing unmodded Brawl

**Settings > Mods** lists every mod you added:

- **Auto** uses the first matching build directly under SD and skips nested folders.
- **Vanilla Brawl (no mods)** plays the original game, whatever is installed.
- Or tap a mod by name to play that one.

The choice applies the next time you tap Play. In the game, **Options > Mods > Build to play** switches too
(it takes effect after a restart).

## Check a mod installation (0.5.13 and later)

Open **Settings > Mods > Check mods** to see the selected region and build,
Gecko code file, matching configuration and any installation warnings.
REX users should check that `gc.txt` sits beside `RSBE01.GCT` inside `SD/rex_`.
Warnings after import or before Play let you review the files or play anyway.

File checks alone cannot confirm that a mod ran. Launch the selected mod once,
return to the launcher and check **Latest run** for Gecko messages and SD reads.
The latest run may refer to another build if you changed mods since playing.
Tap **Copy report** to share the report, or use **Export Logs…** for a ZIP
containing `mod-diagnostics.txt` and the runtime logs. Review file paths before posting.

## Costumes, stages and other add-ons

Add-ons made for a mod (for example costumes from [Brawl Vault](https://forums.kc-mm.com/Gallery/)) go into that
mod's `pf` folder, exactly as on a Wii's SD card:

1. In **Settings > Mods > Check mods**, tap **Open in Files**. The system's Files app opens the app's folder, also listed in the
   Files app's side menu as **Brawl Recompiled** ("Mods (SD), saves and settings").
2. Open **SD**, then the mod's folder (for REX, `rex_`), then `pf`, and copy the add-on's files to where its
   instructions say.

Adding a mod again (an update, say) replaces the files it brings and keeps the ones you added.

## Removing a mod

Tap **Open in Files**, open **SD**, long-press the mod's folder and delete it.

## Copying mods from a PC instead

Connect the device over USB and copy the mod's build folder (the one holding `RSBE01.GCT`, such as `rex_`) into
`Android/data/local.brawlrecompiled/files/SD`. The **SD** folder is always there, so it is ready to copy into.

## Troubleshooting

- **"No Wii SD card build in there (no RSBE01.GCT)"**: what you picked isn't a mod's Wii download. Check you
  downloaded the Wii / console version, and that a .rar or .7z was extracted (pick the extracted folder, not the
  archive).
- **The game starts unmodded**: check **Settings > Mods** isn't on **Vanilla Brawl**.
- **Not enough space**: mods are big (REX is several GB once extracted). After adding one, the downloaded archive
  and the extracted folder can be deleted; the app keeps its own copy.
- **Online and LAN play**: every player needs the same mod (or all vanilla), ideally added from the same download.
