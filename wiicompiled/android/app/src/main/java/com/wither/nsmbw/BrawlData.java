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

    static Fighter byKind(int kind) {
        if (kind == 0x10) kind = 0x0f;  // Nana: the second Ice Climber
        if (kind == 0x30) kind = 0x0b;  // Giga Bowser: Bowser's Final Smash form
        if (kind == 0x31) kind = 0x15;  // Wario-Man: Wario's Final Smash form
        for (Fighter f : FIGHTERS) if (f.kind == kind) return f;
        return null;
    }

    static int indexOfKind(int kind) {
        final Fighter f = byKind(kind);
        if (f == null) return -1;
        for (int i = 0; i < FIGHTERS.length; i++) if (FIGHTERS[i] == f) return i;
        return -1;
    }

    static String nameOf(int kind) {
        if (kind == 0x30) return "Giga Bowser";
        if (kind == 0x31) return "Wario-Man";
        final Fighter f = byKind(kind);
        return f != null ? f.name : "Fighter " + kind;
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
