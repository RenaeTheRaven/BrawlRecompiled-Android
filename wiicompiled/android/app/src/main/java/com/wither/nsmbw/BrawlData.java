package com.wither.nsmbw;

/** Brawl fighter names and special moves for the bottom-screen companion, by the game's ftKind. */
final class BrawlData {
    private BrawlData() {}

    /** One fighter: name, then Neutral B, Side B, Up B, Down B, Final Smash. */
    static final class Fighter {
        final int kind;
        final String name;
        final String[] moves;
        Fighter(int kind, String name, String... moves) {
            this.kind = kind;
            this.name = name;
            this.moves = moves;
        }
    }

    static final String[] MOVE_LABELS = {"B", "Side B", "Up B", "Down B", "Final Smash"};

    /** In character-select order; Pokémon Trainer's three Pokémon are separate fighters in the game. */
    static final Fighter[] FIGHTERS = {
        new Fighter(0x00, "Mario", "Fireball", "Cape", "Super Jump Punch", "F.L.U.D.D.", "Mario Finale"),
        new Fighter(0x01, "Donkey Kong", "Giant Punch", "Headbutt", "Spinning Kong", "Hand Slap", "Konga Beat"),
        new Fighter(0x02, "Link", "Hero's Bow", "Gale Boomerang", "Spin Attack", "Bomb", "Triforce Slash"),
        new Fighter(0x03, "Samus", "Charge Shot", "Missile", "Screw Attack", "Bomb", "Zero Laser"),
        new Fighter(0x05, "Kirby", "Inhale", "Hammer", "Final Cutter", "Stone", "Cook Kirby"),
        new Fighter(0x06, "Fox", "Blaster", "Fox Illusion", "Fire Fox", "Reflector", "Landmaster"),
        new Fighter(0x07, "Pikachu", "Thunder Jolt", "Skull Bash", "Quick Attack", "Thunder", "Volt Tackle"),
        new Fighter(0x1b, "Diddy Kong", "Peanut Popgun", "Monkey Flip", "Rocketbarrel Boost", "Banana Peel", "Rocketbarrel Barrage"),
        new Fighter(0x0d, "Zelda", "Nayru's Love", "Din's Fire", "Farore's Wind", "Transform (Sheik)", "Light Arrow"),
        new Fighter(0x0e, "Sheik", "Needle Storm", "Chain", "Vanish", "Transform (Zelda)", "Light Arrow"),
        new Fighter(0x17, "Pit", "Palutena's Arrow", "Angel Ring", "Wings of Icarus", "Mirror Shield", "Palutena's Army"),
        new Fighter(0x16, "Meta Knight", "Mach Tornado", "Drill Rush", "Shuttle Loop", "Dimensional Cape", "Galaxia Darkness"),
        new Fighter(0x1e, "Squirtle", "Water Gun", "Withdraw", "Waterfall", "Pokémon Change", "Triple Finish"),
        new Fighter(0x1f, "Ivysaur", "Bullet Seed", "Razor Leaf", "Vine Whip", "Pokémon Change", "Triple Finish"),
        new Fighter(0x1d, "Charizard", "Flamethrower", "Rock Smash", "Fly", "Pokémon Change", "Triple Finish"),
        new Fighter(0x22, "Ike", "Eruption", "Quick Draw", "Aether", "Counter", "Great Aether"),
        new Fighter(0x0c, "Peach", "Toad", "Peach Bomber", "Peach Parasol", "Vegetable", "Peach Blossom"),
        new Fighter(0x04, "Yoshi", "Egg Lay", "Egg Roll", "Egg Throw", "Yoshi Bomb", "Super Dragon"),
        new Fighter(0x0f, "Ice Climbers", "Ice Shot", "Squall Hammer", "Belay", "Blizzard", "Iceberg"),
        new Fighter(0x20, "King Dedede", "Inhale", "Waddle Dee Toss", "Super Dedede Jump", "Jet Hammer", "Waddle Dee Army"),
        new Fighter(0x0b, "Bowser", "Fire Breath", "Flying Slam", "Whirling Fortress", "Bowser Bomb", "Giga Bowser"),
        new Fighter(0x15, "Wario", "Chomp", "Wario Bike", "Corkscrew", "Wario Waft", "Wario-Man"),
        new Fighter(0x19, "Olimar", "Pikmin Pluck", "Pikmin Throw", "Pikmin Chain", "Pikmin Order", "End of Day"),
        new Fighter(0x1a, "Lucas", "PK Freeze", "PK Fire", "PK Thunder", "PSI Magnet", "PK Starstorm"),
        // Unlockable fighters
        new Fighter(0x08, "Luigi", "Fireball", "Green Missile", "Super Jump Punch", "Luigi Cyclone", "Negative Zone"),
        new Fighter(0x09, "Captain Falcon", "Falcon Punch", "Raptor Boost", "Falcon Dive", "Falcon Kick", "Blue Falcon"),
        new Fighter(0x0a, "Ness", "PK Flash", "PK Fire", "PK Thunder", "PSI Magnet", "PK Starstorm"),
        new Fighter(0x11, "Marth", "Shield Breaker", "Dancing Blade", "Dolphin Slash", "Counter", "Critical Hit"),
        new Fighter(0x12, "Mr. Game & Watch", "Chef", "Judge", "Fire", "Oil Panic", "Octopus"),
        new Fighter(0x13, "Falco", "Blaster", "Falco Phantasm", "Fire Bird", "Reflector", "Landmaster"),
        new Fighter(0x14, "Ganondorf", "Warlock Punch", "Flame Choke", "Dark Dive", "Wizard's Foot", "Beast Ganon"),
        new Fighter(0x18, "Zero Suit Samus", "Paralyzer", "Plasma Whip", "Plasma Wire", "Flip Jump", "Power Suit Samus"),
        new Fighter(0x21, "Lucario", "Aura Sphere", "Force Palm", "Extreme Speed", "Double Team", "Aura Storm"),
        new Fighter(0x23, "R.O.B.", "Robo Beam", "Arm Rotor", "Robo Burner", "Gyro", "Diffusion Beam"),
        new Fighter(0x25, "Jigglypuff", "Rollout", "Pound", "Sing", "Rest", "Puff Up"),
        new Fighter(0x29, "Toon Link", "Hero's Bow", "Boomerang", "Spin Attack", "Bomb", "Triforce Slash"),
        new Fighter(0x2c, "Wolf", "Blaster", "Wolf Flash", "Fire Wolf", "Reflector", "Landmaster"),
        new Fighter(0x2e, "Snake", "Hand Grenade", "Remote Missile", "Cypher", "C4", "Grenade Launcher"),
        new Fighter(0x2f, "Sonic", "Homing Attack", "Spin Dash", "Spring Jump", "Spin Charge", "Super Sonic"),
    };

    /**
     * Every fighter the companion knows: Brawl's, then a BrawlEx mod's added fighters (REX, Project+Ex...) by name.
     * Set once per game start by {@link #loadMod}; mod fighters have no moves listed.
     */
    private static volatile Fighter[] roster = FIGHTERS;

    static Fighter[] roster() {
        return roster;
    }

    static Fighter byKind(int kind) {
        if (kind == 0x10) kind = 0x0f;  // Nana: the second Ice Climber
        if (kind == 0x30) kind = 0x0b;  // Giga Bowser: Bowser's Final Smash form
        if (kind == 0x31) kind = 0x15;  // Wario-Man: Wario's Final Smash form
        for (Fighter f : roster) if (f.kind == kind) return f;
        return null;
    }

    static int indexOfKind(int kind) {
        final Fighter f = byKind(kind);
        if (f == null) return -1;
        final Fighter[] all = roster;
        for (int i = 0; i < all.length; i++) if (all[i] == f) return i;
        return -1;
    }

    static String nameOf(int kind) {
        if (kind == 0x30) return "Giga Bowser";
        if (kind == 0x31) return "Wario-Man";
        final Fighter f = byKind(kind);
        return f != null ? f.name : "Fighter " + kind;
    }

    /**
     * Adds the fighters of the mod build the game runs (Config.toml [mods] sd_codes, as the Mods setting writes it):
     * BrawlEx gives each one a FighterConfig file named by its fighter id, which is the ftKind the HUD reads.
     */
    static void loadMod(android.content.Context context) {
        Fighter[] next = FIGHTERS;
        try {
            String build = AppFiles.modBuild(context);
            if (build.isEmpty()) {
                final java.util.List<String> builds = AppFiles.modBuilds(context);
                build = builds.isEmpty() ? "" : builds.get(0);
            }
            if (!build.isEmpty() && !build.equals("vanilla")) {
                next = withMod(new java.io.File(new java.io.File(AppFiles.dataDir(context), "SD"), build));
            }
        } catch (java.io.IOException | RuntimeException e) {
            android.util.Log.w("BrawlData", "cannot read the mod's fighters", e);
        }
        roster = next;
    }

    private static Fighter[] withMod(java.io.File build) throws java.io.IOException {
        final java.io.File dir = findDir(build, "pf/BrawlEx/FighterConfig");
        if (dir == null) return FIGHTERS;
        final java.io.File[] files = dir.listFiles();
        if (files == null) return FIGHTERS;
        final java.util.List<Fighter> added = new java.util.ArrayList<>();
        final java.util.Set<String> names = new java.util.HashSet<>();
        final java.util.Set<String> shown = new java.util.HashSet<>();  // display names taken, so two never look alike
        for (Fighter v : FIGHTERS) shown.add(v.name.toLowerCase(java.util.Locale.ROOT));
        java.util.Arrays.sort(files);
        for (java.io.File f : files) {
            final String n = f.getName();
            if (!n.regionMatches(true, 0, "Fighter", 0, 7) || !n.toLowerCase(java.util.Locale.ROOT).endsWith(".dat")
                    || n.length() != 13) continue;
            final int kind;
            try {
                kind = Integer.parseInt(n.substring(7, 9), 16);
            } catch (NumberFormatException e) {
                continue;
            }
            if (kind <= 0x31 && (byKindIn(FIGHTERS, kind) != null || kind == 0x10 || kind == 0x1c || kind >= 0x30)) {
                continue;  // Brawl's own fighters (and Nana, Pokémon Trainer, the Final Smash forms) keep their data
            }
            final String internal = internalName(f);
            if (internal == null || !names.add(internal.toUpperCase(java.util.Locale.ROOT))) continue;
            String name = displayName(internal);
            if (!shown.add(name.toLowerCase(java.util.Locale.ROOT))) {
                name = name + " (mod)";
                shown.add(name.toLowerCase(java.util.Locale.ROOT));
            }
            added.add(new Fighter(kind, name));
        }
        if (added.isEmpty()) return FIGHTERS;
        added.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        final Fighter[] all = java.util.Arrays.copyOf(FIGHTERS, FIGHTERS.length + added.size());
        for (int i = 0; i < added.size(); i++) all[FIGHTERS.length + i] = added.get(i);
        return all;
    }

    private static Fighter byKindIn(Fighter[] list, int kind) {
        for (Fighter f : list) if (f.kind == kind) return f;
        return null;
    }

    /** A folder under the build, matching names without case (SD cards are FAT; the files keep the mod's case). */
    private static java.io.File findDir(java.io.File root, String path) {
        java.io.File at = root;
        for (String part : path.split("/")) {
            final java.io.File[] kids = at.listFiles(java.io.File::isDirectory);
            if (kids == null) return null;
            java.io.File hit = null;
            for (java.io.File k : kids) if (k.getName().equalsIgnoreCase(part)) { hit = k; break; }
            if (hit == null) return null;
            at = hit;
        }
        return at;
    }

    /** A FighterConfig (BrawlEx "FCFG") file's internal fighter name, at 0xB0. */
    private static String internalName(java.io.File f) throws java.io.IOException {
        final byte[] b = new byte[0xD0];
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            int got = 0;
            while (got < b.length) {
                final int r = in.read(b, got, b.length - got);
                if (r < 0) return null;
                got += r;
            }
        }
        if (b[0] != 'F' || b[1] != 'C' || b[2] != 'F' || b[3] != 'G') return null;
        int end = 0xB0;
        while (end < b.length && b[end] != 0) end++;
        final String s = new String(b, 0xB0, end - 0xB0, java.nio.charset.StandardCharsets.US_ASCII).trim();
        return s.isEmpty() ? null : s;
    }

    private static String displayName(String internal) {
        final String known = MOD_NAMES.get(internal.toUpperCase(java.util.Locale.ROOT));
        if (known != null) return known;
        // An unknown fighter: its internal name, made readable ("PhantomG" stays, "SHOVEL" becomes "Shovel").
        if (!internal.equals(internal.toUpperCase(java.util.Locale.ROOT))) return internal;
        return internal.charAt(0) + internal.substring(1).toLowerCase(java.util.Locale.ROOT);
    }

    /** BrawlEx internal names to the names players see, from Super Smash REX's fighter list (shared by other builds). */
    private static final java.util.Map<String, String> MOD_NAMES = new java.util.HashMap<>();
    static {
        final String[] pairs = {
        "ALUCARD", "Alucard", "BANJOKAZUI", "Banjo-Kazooie", "BAYONETTA", "Bayonetta", "BIGBOSS", "Big Boss",
        "BLACKKNIGHT", "Black Knight", "BLACKSHADOW", "Black Shadow", "BLAZIKEN", "Blaziken",
        "BLOOD", "Blood Falcon", "BOMBERMAN", "Bomberman", "BRAWLMK", "Meta Knight (Brawl)", "CHIEF", "Master Chief",
        "CHROM", "Chrom", "CHROMULT", "Chrom (Ultimate)", "CLOUD", "Cloud", "CORRIN", "Corrin", "DAISY", "Daisy",
        "DARKSAMUS", "Dark Samus", "DARKSAMUSULT", "Dark Samus (Ultimate)", "DEATHBORN", "Deathborn",
        "DEDEDESPECIAL", "King Dedede (Ultimate)", "DOMINO", "Sami", "DRAGONKING", "Dragon King",
        "DRLUIGI", "Dr. Luigi", "DRMARIO", "Dr. Mario", "FALCOSPECIAL", "Falco (Special)", "FIERCE", "Fierce Deity",
        "GENO", "Geno", "GIANTDK", "Giant D.K.", "GKOOPADRY", "Giga Dry Bowser", "GPURIN", "Big Jigglypuff",
        "GRENINJA", "Greninja", "HERO", "Hero", "INCINEROAR", "Incineroar", "ISAAC", "Isaac", "ISABELLE", "Isabelle",
        "JOKER", "Joker", "KAZUYA", "Kazuya Mishima", "KEN", "Ken", "KJOE", "Knuckle Joe", "KNUCKLES", "Knuckles",
        "KOOPADRY", "Dry Bowser", "KROOL", "King K. Rool", "KUMATORA", "Kumatora", "LANCER", "Elizabeth",
        "LITTLEMAC", "Little Mac", "LUCARIOMEGA", "Mega Lucario", "LUCASSPECIAL", "Lucas (Special)", "LUCINA", "Lucina",
        "LUCINAECHO", "Lucina (Echo)", "LYN", "Lyn", "MASKEDMAN", "Masked Man", "MEGAMAN", "Mega Man",
        "MEGAMANX", "Mega Man X", "METALFACE", "Metal Face", "METALMARIO", "Metal Mario",
        "METALSONIC", "Metal Sonic", "MEWTWO", "Mewtwo", "MEWTWOMEGA", "Mega Mewtwo Y", "MYTHRA", "Mythra",
        "NAVARRE", "Navarre", "NINTEN", "Ninten", "NU", "Nu-13", "PACMAN", "PAC-MAN", "PALUTENA", "Palutena",
        "PHANTOMG", "Phantom Ganon", "PICHU", "Pichu", "PIKMIN2", "Louie", "PIKMIN3", "Alph", "PITB", "Dark Pit",
        "POKELIZARDONM", "Mega Charizard X", "PRIMID", "Primid", "PYRA", "Pyra", "RICHTER", "Richter",
        "RIDLEY", "Ridley", "ROBIN", "Robin", "ROCK", "Rock", "ROY", "Roy", "ROYSPECIAL", "Roy (Special)", "RYU", "Ryu",
        "SANDBAG", "Sandbag", "SANS", "Sans", "SCEPTILE", "Sceptile", "SEPHIROTH", "Sephiroth", "SHADOW", "Shadow",
        "SHOVEL", "Shovel Knight", "SHULK", "Shulk", "SILVER", "Silver", "SIMON", "Simon", "SOL", "Sol Badguy",
        "SORA", "Sora", "SQUALL", "Squall", "SSUITLESS", "Suitless Samus", "SUBZERO", "Sub-Zero",
        "SUKAPON", "Sukapon", "SUPERSHADOW", "Super Shadow", "SUPERSONIC", "Super Sonic", "SWORDGANON", "Ganondorf (Sword)",
        "SZEROSUITHEELS", "Zero Suit Samus (Heels)", "TAILS", "Tails", "TERRY", "Terry", "TOAD", "Toad",
        "TOONZELDA", "Toon Zelda", "VECTORMAN", "VectorMan", "WADDLE", "Bandana Dee", "WALUIGI", "Waluigi",
        "WIIFIT", "Wii Fit Trainer", "WOLFSPECIAL", "Wolf (Special)", "YOUNGLINK", "Young Link", "YU", "Yu Narukami",
        "ZACK", "Zack", "ZAKOBALL", "Green Alloy", "ZAKOBLUE", "Blue Alloy", "ZAKOBOY", "Red Alloy",
        "ZAKOCHILD", "Yellow Alloy", "ZAKOGIRL", "Blue Alloy", "ZAKOGREEN", "Green Alloy", "ZAKORED", "Red Alloy",
        "ZAKOYELLOW", "Yellow Alloy", "ZERAORA", "Zeraora", "ZERO", "Zero"
        };
        for (int i = 0; i + 1 < pairs.length; i += 2) MOD_NAMES.put(pairs[i], pairs[i + 1]);
    }

    /** The Thor's buttons as the game sees them (aurora's default GameCube mapping). */
    static final String[][] CONTROLS = {
        {"Left stick", "Move · tilt up to jump · smash = flick + A"},
        {"Right stick", "C-stick: smash attacks (aerials in the air)"},
        {"A (bottom)", "Attack"},
        {"B (right)", "Special: tilt for Side / Up / Down B"},
        {"X (left) · Y (top)", "Jump"},
        {"L2 · R2", "Shield · + stick: roll / spot dodge · in air: air dodge"},
        {"R1", "Z: grab (shield + A also grabs) · throw item"},
        {"Smash Ball", "Hit it until it breaks, then B for the Final Smash"},
        {"D-pad", "Taunts (up / side / down)"},
        {"Start", "Pause"},
    };
}
