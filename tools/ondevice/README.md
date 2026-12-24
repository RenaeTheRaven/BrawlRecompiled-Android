# The on-device builder

An APK anyone can share: it holds **no code or data from the game**. On first start the player picks their own disc
image (`.wbfs`, split `.wbfs` + `.wbf1`, or `.iso`) or an extracted disc folder, and the phone builds the game itself:

| Step | What runs on the phone | Where it comes from |
| --- | --- | --- |
| Read your disc | `WiiDisc.java` (Wii disc decryption, Dolphin-style extraction) | port of `tools/extract_wbfs.py` |
| Link the game's modules | `BrawlModules.java` | port of `projects/brawl/tools/build_modules.py` |
| Translate | the translator (.NET 8, Mono runtime for `linux-bionic-arm64`; NativeAOT can't load its YAML) | `wiicompiled/translator` |
| Compile | clang 18.1.8 built for Android (`libclang.so`) | `build-llvm.sh` |
| Link | lld 18.1.8 (`liblld.so -flavor gnu`) + the prebuilt runtime kit | `build-llvm.sh`, `make_kit.py` |

The app then loads the library it built (`files/game-lib/libmain.so`) instead of one from the APK.

The ports are checked byte for byte against the PC tools: `BrawlModules` writes the same `brawl_modules.rel` and
`main_translate.dol` (the translator itself checks the latter's SHA-256 from `recomp.yml`), `WiiDisc` extracts the
same 5,319 files, and the translator on the phone writes the same 1,258 generated files as on the PC.

## Release signing

Use one dedicated signing key for all published builder updates. If no production
key exists, generate it once outside the checkout, then securely back up the
keystore and password separately. For example, with JDK 17:

```sh
umask 077
keytool -genkeypair -keystore "$HOME/brawl-release.p12" -storetype PKCS12 \
  -alias brawl -keyalg RSA -keysize 4096 -validity 12000
```

Before building, set `BRAWL_KEYSTORE` to the absolute path, `BRAWL_KEY_ALIAS`
to the alias, and supply `BRAWL_STORE_PASSWORD` and `BRAWL_KEY_PASSWORD`
through a secret manager (same password for the example above). Keep all
secrets out of source control. The PC and test scripts use `-PpersonalBuild`
for local debug signing. This option is incompatible with `-Pbuilder`.

After a successful build, run `apksigner verify --print-certs path/to/builder.apk`
and compare the SHA-256 certificate fingerprint with the release key's
`keytool -list -v` output before publishing. Publish the fingerprint with
the release. Warn users before changing keys. Android normally rejects
in-place updates with a different signer. Users should export and verify
their saves before uninstalling, which deletes private app data.

## Making the builder APK (maintainers, Linux PC)

You need one finished PC build first (it is where the prebuilt runtime and the compile/link recipe come from): run
`build-for-android.sh` with your own disc. Then, with the NDK 27.2 and .NET 8 SDK from that build's `toolchain/`:

```sh
NDK=toolchain/android-sdk/ndk/27.2.12479018
W=~/ondevice-work          # big: LLVM's build is ~10 GB

# 1. clang + lld for Android (about an hour)
curl -LO https://github.com/llvm/llvm-project/releases/download/llvmorg-18.1.8/llvm-project-18.1.8.src.tar.xz
mkdir -p $W/src/llvm && tar xJf llvm-project-18.1.8.src.tar.xz -C $W/src/llvm --strip-components=1
tools/ondevice/build-llvm.sh $W/src/llvm $W/llvm $NDK toolchain/cmake-4.3.3-linux-x86_64 toolchain/bin/ninja

# 2. OpenSSL 3 for Android (the translator hashes with it)
curl -LO https://github.com/openssl/openssl/releases/download/openssl-3.0.18/openssl-3.0.18.tar.gz
tar xzf openssl-3.0.18.tar.gz -C $W/src && cd $W/src/openssl-3.0.18
ANDROID_NDK_ROOT=$NDK PATH=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH \
  ./Configure android-arm64 -D__ANDROID_API__=30 shared no-tests no-engine && make -j8 build_libs && cd -

# 3. The translator, self-contained for Android (Mono)
toolchain/dotnet/dotnet publish -c Release -r linux-bionic-arm64 --self-contained \
  wiicompiled/translator/src/Translator.Cli/Translator.Cli.csproj -p:PublishAot=false \
  -p:DisableUnsupportedError=true -p:TreatWarningsAsErrors=false -o $W/translator

# 4. Its launcher (Android runs programs only from the native library folder)
$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android30-clang -O2 -s \
  -o $W/libdotnethost.so tools/ondevice/dotnet_host.c -ldl

# 5. Stage and package
NINJA=toolchain/bin/ninja python3 tools/ondevice/stage_builder.py --build wiicompiled/android-build --ndk $NDK \
  --llvm $W/llvm --translator $W/translator --openssl $W/src/openssl-3.0.18 --host $W/libdotnethost.so
cd wiicompiled/android && ../../toolchain/gradle-8.12.1/bin/gradle --no-daemon assembleRelease -Pbuilder
```

`make_kit.py` (run by `stage_builder.py`) takes everything from the PC build's own graph and refuses to copy any file
made from the game: the translated shards, the data blobs, `libmkw_base_shared.a` and `libmain.so` stay out.

## Files

- `build-llvm.sh`: clang + lld for `aarch64-linux-android30`, static libc++, AArch64 only.
- `make_kit.py`: the prebuilt runtime kit and `recipe.json` (compile flags per kind of generated source, the raw lld
  command line).
- `dotnet_host.c`: starts the translator through `hostfxr` (stands in for its apphost).
- `stage_builder.py`: assembles `wiicompiled/android/native-builder`.

## Dual-region release builder

Stage the standard US builder first. Follow [PAL preparation](../../wiicompiled/projects/brawl/PAL.md)
through the local PC build, then run from the repository root with Ninja on PATH
(or set NINJA). Use the same NDK as the PAL build.

```sh
bash tools/test-pal-import.sh "$US" "$PAL" "$OUT/experiment"
python3 tools/ondevice/stage_regions.py "$OUT/experiment" "$ANDROID_NDK"
```

Set REGIONS to the printed absolute assets directory. From wiicompiled/android run
`gradle assembleRelease -Pbuilder -PregionBuilder="$REGIONS"`. The APK lands under
`$REGIONS/../region-build/outputs/apk/release/`. Add `-PregionTest` only for an
isolated device test. Release builds keep the existing US application ID and
data paths. PAL uses RSBP01 for external data and separate internal build files.

Publish only the builder APK. Check both kit archives and exclude any prebuilt
game libraries, DOLs, RELs and disc data.
