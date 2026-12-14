package com.wither.nsmbw;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;

/** Read-only checks against the Android runtime's FindCodes and Gecko::Install. */
final class ModDiagnostics {
    private final StringBuilder details = new StringBuilder();
    private final StringBuilder warnings = new StringBuilder();

    private void warn(String text) { warnings.append("\n• ").append(text); }
    boolean hasWarnings() { return warnings.length() != 0; }
    String report() { return details.toString() + warnings; }

    static ModDiagnostics unavailable() {
        ModDiagnostics result = new ModDiagnostics();
        result.warn("Could not read the mod selection or SD folder. Check Config.toml and storage access.");
        return result;
    }

    private static File find(File parent, String name) {
        File direct = new File(parent, name);
        if (direct.isFile()) return direct;
        File[] matches = parent.listFiles(f -> name.equalsIgnoreCase(f.getName()) && f.isFile());
        return matches == null || matches.length == 0 ? null : matches[0];
    }

    static ModDiagnostics inspect(File sd, String id, String chosen, List<String> builds) {
        ModDiagnostics result = new ModDiagnostics();
        result.details.append("Region: ").append(id).append("\nSelection: ")
                .append(chosen.isEmpty() ? "Auto" : chosen).append("\n");
        String codes = id + ".GCT";
        String other = id.equals("RSBE01") ? "RSBP01.GCT" : "RSBE01.GCT";
        if ("vanilla".equalsIgnoreCase(chosen)) {
            result.details.append("Mods disabled. Select a build in Settings → Mods to enable it.");
            return result;
        }
        String selected = chosen;
        if (chosen.isEmpty()) {
            for (String b : builds) {
                if (!b.contains("/")) { selected = b; break; }
            }
            if (selected.isEmpty()) {
                if (!builds.isEmpty()) {
                    result.warn("Auto skips nested folders. Move SD/" + builds.get(0) + " directly under SD.");
                } else if (find(sd, codes) != null) {
                    result.warn("Move the mod from the SD root into its own build folder, including " + codes + ".");
                } else {
                    File[] dirs = sd.listFiles(File::isDirectory);
                    if (dirs == null) return unavailable();
                    for (File dir : dirs) {
                        if (find(dir, other) != null || find(dir, "gc.txt") != null
                                || dir.getName().equalsIgnoreCase("rex_") || new File(dir, "pf").isDirectory()) {
                            result.warn("SD/" + dir.getName() + " needs " + codes
                                    + (find(dir, other) == null ? "." : ". Found " + other + " for a different region."));
                            break;
                        }
                    }
                    result.details.append("No SD build found for ").append(id).append(".");
                }
                return result;
            }
        }
        if (!builds.contains(selected)) {
            result.warn("Selected build missing or lacks " + codes + ". The game may fall back to another build or vanilla.");
            return result;
        }
        File dir = new File(sd, selected);
        result.details.append("Build: SD/").append(selected).append("\n");
        if (selected.contains("/")) result.warn("Nested build. Mods with fixed paths may need this folder directly under SD.");
        File gct = find(dir, codes);
        if (gct == null) {
            result.warn("Missing " + codes + ". Reimport the matching Wii build.");
            return result;
        }
        result.details.append(codes).append(": ").append(gct.length()).append(" bytes\n");
        try (DataInputStream in = new DataInputStream(new FileInputStream(gct))) {
            if (gct.length() < 16 || in.readLong() != 0x00d0c0de00d0c0deL) {
                result.warn("Invalid Gecko code header. Replace " + codes + " with the original file.");
            } else if (gct.length() % 8 != 0) {
                result.warn("The code list may be truncated. Re-extract the mod.");
            }
        } catch (IOException e) {
            result.warn("Cannot read " + codes + ".");
        }
        result.checkConfig(find(dir, "gc.txt"), id, gct.length());
        File pf = new File(dir, "pf");
        result.details.append("pf folder: ").append(pf.isDirectory() ? "present" : "absent").append("\n");
        if (dir.getName().equalsIgnoreCase("rex_")) {
            if (!id.equals("RSBE01")) result.warn("REX requires US Brawl.");
            for (String file : new String[]{"pf/system/common2.pac", "pf/module/sy_core.rel"}) {
                if (new File(dir, file).length() == 0) result.warn("REX file missing or empty: " + file + ". Import the full rex_ folder.");
            }
        } else if (new File(dir, "BOOST.GCT").isFile() && new File(pf, "BrawlEx").isDirectory()) {
            result.warn("If this is REX, check that its build folder is named rex_ directly under SD.");
        }
        if (!result.hasWarnings()) result.details.append("Basic file checks passed. Launch the game to verify loading.");
        return result;
    }

    private void checkConfig(File file, String id, long bytes) {
        long start = 0x800022a8L, end = 0x80003000L;
        boolean active = false, matched = false;
        if (file != null) {
            if (file.length() > 262144) {
                warn("gc.txt is unusually large. Check its contents.");
                return;
            }
            try (BufferedReader reader = Files.newBufferedReader(file.toPath())) {
                for (String raw; (raw = reader.readLine()) != null;) {
                    String line = raw.replaceAll("\\s", "").toLowerCase(Locale.ROOT);
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    if (line.endsWith(":")) {
                        active = line.length() == 7;
                        for (int i = 0; active && i < 6; i++) {
                            char ch = line.charAt(i);
                            active = ch == '?' || Character.toUpperCase(ch) == id.charAt(i);
                        }
                        matched |= active;
                    } else if (active && (line.startsWith("codeliststart=") || line.startsWith("codelistend="))) {
                        String hex = line.substring(line.indexOf('=') + 1).replaceFirst("^0x", "").split("#", 2)[0];
                        long address = Integer.parseUnsignedInt(hex, 16) & 0xffffffffL;
                        if (line.startsWith("codeliststart=")) start = address;
                        else end = address;
                    }
                }
            } catch (IOException | NumberFormatException e) {
                warn("Cannot parse gc.txt. Restore the original file for this build.");
                return;
            }
        }
        details.append("gc.txt: ").append(file == null ? "absent (defaults)" :
                matched ? "matching section" : "no matching section (defaults)").append("\n");
        if (end <= start || bytes > end - start) {
            warn("The code list does not fit (" + bytes + " bytes, " + Math.max(0, end - start)
                    + " available). Check gc.txt beside the GCT for " + id + ".");
        }
    }

    // Bounded reads. A prior run may have used a different selection.
    static String lastRun(File logs) {
        File latest = null;
        File[] dirs = logs.listFiles(File::isDirectory);
        if (dirs != null) for (File dir : dirs) {
            File log = new File(dir, "console.log");
            if (log.isFile() && (latest == null || log.lastModified() > latest.lastModified())) latest = log;
        }
        if (latest == null) return "\n\nNo runtime log yet.";
        StringBuilder out = new StringBuilder("\n\nLatest run: ").append(latest.getParentFile().getName());
        try (RandomAccessFile log = new RandomAccessFile(latest, "r")) {
            byte[] data = new byte[(int)Math.min(log.length(), 2 * 1024 * 1024)];
            log.readFully(data);
            int count = 0;
            boolean read = false;
            for (String line : new String(data, java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                if (line.contains("File Read  (SD):")) read = true;
                int index = line.indexOf("[gecko]");
                if (index < 0) continue;
                if (++count <= 6) out.append("\n").append(line.substring(index, Math.min(line.length(), index + 240)));
            }
            if (count == 0) out.append("\nNo Gecko messages in the first 2 MiB. Check the selection and console.log.");
            if (read) out.append("\nSD file reads recorded.");
        } catch (IOException e) {
            out.append("\nCould not read console.log.");
        }
        return out.toString();
    }
}
