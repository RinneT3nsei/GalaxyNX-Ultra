package dev.nxnative.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import dev.peanuts.PeanutsPrefs;

/**
 * On-device Switch 1 / Switch 2 dump survey extractor for GalaxyNX Ultra.
 * Reads container probe metadata, NSO0/NRO0 headers & Build IDs, main.npdm memory layout,
 * control.nacp version, and RomFS file tree + 32-byte header magics without keeping any
 * copyrighted game binaries or secret key values. Produces a shareable .survey.txt report.
 */
final class DumpSurvey {
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private DumpSurvey() {}

    static void run(Activity a, List<File> inputs, String titleIdHint, String nameHint) {
        if (a == null || inputs == null || inputs.isEmpty()) return;
        AlertDialog progress = new dev.peanuts.ui.Sheet(a)
                .setTitle("Анализ дампа (Survey)")
                .setMessage("Чтение заголовков, ExeFS, NPDM и дерева RomFS…\nНикакие файлы игры не копируются надолго.")
                .setCancelable(false)
                .show();

        new Thread(() -> {
            StringBuilder report = new StringBuilder(16384);
            StringBuilder summary = new StringBuilder(1024);
            File outFile = null;
            try {
                outFile = executeSurvey(a, inputs, titleIdHint, nameHint, report, summary);
            } catch (Throwable t) {
                report.append("\n[ERROR] ").append(t.getClass().getSimpleName()).append(": ").append(t.getMessage()).append('\n');
                summary.append("\nОшибка анализа: ").append(t.getMessage());
            }
            final File saved = outFile;
            final String preview = summary.toString();
            final String fullText = report.toString();
            UI.post(() -> {
                try { progress.dismiss(); } catch (Throwable ignored) {}
                if (a.isFinishing() || a.isDestroyed()) return;
                dev.peanuts.ui.Sheet dlg = new dev.peanuts.ui.Sheet(a)
                        .setTitle("Отчёт анализа (Survey)")
                        .setMessage(preview + (saved != null ? "\n\nФайл сохранён:\n" + saved.getName() : ""))
                        .setNegativeButton("Закрыть", null)
                        .setNeutralButton("Скопировать", (d, w) -> {
                            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm != null) {
                                cm.setPrimaryClip(ClipData.newPlainText("GalaxyNX Survey", fullText));
                                Toast.makeText(a, "Отчёт скопирован в буфер", Toast.LENGTH_SHORT).show();
                            }
                        });
                if (saved != null && saved.isFile()) {
                    dlg.setPositiveButton("Поделиться отчётом", (d, w) -> shareReport(a, saved));
                }
                dlg.show();
            });
        }, "galaxynx-dump-survey").start();
    }

    private static void shareReport(Activity a, File reportFile) {
        try {
            Uri uri = LogProvider.uri(reportFile);
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_SUBJECT, "GalaxyNX Ultra dump survey: " + reportFile.getName())
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            send.setClipData(ClipData.newRawUri(reportFile.getName(), uri));
            a.startActivity(Intent.createChooser(send, "Отправить отчёт анализа"));
        } catch (Throwable t) {
            Toast.makeText(a, "Не удалось открыть меню отправки: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private static File executeSurvey(Activity a, List<File> inputs, String titleIdHint, String nameHint,
                                      StringBuilder r, StringBuilder sum) throws IOException {
        String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        r.append("# GalaxyNX Ultra On-Device Dump Survey\n");
        r.append("timestamp=").append(ts).append('\n');
        r.append("app_build=").append(Prefs.buildId()).append('\n');
        r.append("device=").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        GpuDriver.Info drv = GpuDriver.selected(a);
        r.append("gpu_driver=").append(drv == null ? "Adreno Stock" : drv.name).append('\n');

        // 1. Keys & firmware diagnostics (NEVER log secret key values — ONLY key names!)
        r.append("\n## 1. Keys & Firmware\n");
        File keysFile = PeanutsPrefs.keysFile(a);
        boolean keysLoaded = false;
        if (keysFile != null && keysFile.isFile()) {
            r.append("prod_keys_present=true (").append(keysFile.length()).append(" bytes)\n");
            summarizeKeyNames(keysFile, r);
            int krc = dev.peanuts.importer.Native.keys(keysFile.getPath());
            keysLoaded = (krc == 0);
            r.append("nximport_keys_rc=").append(krc);
            if (krc != 0) r.append(" err=").append(dev.peanuts.importer.Native.lastError());
            r.append('\n');
        } else {
            r.append("prod_keys_present=false\n");
        }
        r.append("firmware_fonts=").append(PeanutsPrefs.hasFonts(a)).append('\n');

        // 2. Inputs & Container Probe
        r.append("\n## 2. Inputs & Container Probe\n");
        String detectedTitleId = titleIdHint != null ? titleIdHint.toUpperCase(Locale.ROOT) : "";
        String detectedName = nameHint != null ? nameHint : "";
        List<File> containerFiles = new ArrayList<>();
        File dumpFolder = null;

        for (File f : inputs) {
            if (f == null || !f.exists()) continue;
            if (f.isDirectory()) {
                dumpFolder = f;
                r.append("input_dir=").append(f.getName()).append('\n');
            } else {
                containerFiles.add(f);
                r.append("input_file=").append(f.getName())
                        .append(" size=").append(f.length())
                        .append(" magic32=").append(readHeadHex(f, 32)).append('\n');
                if (keysLoaded && isSwitchContainer(f.getName())) {
                    String json = dev.peanuts.importer.Native.probe(f.getPath());
                    if (json != null && !json.isEmpty()) {
                        r.append("probe_json=").append(json).append('\n');
                        try {
                            JSONArray arr = new JSONArray(json);
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject o = arr.getJSONObject(i);
                                String appId = o.optString("app_id", "").toUpperCase(Locale.ROOT);
                                String tid = o.optString("title_id", "").toUpperCase(Locale.ROOT);
                                String nm = o.optString("name", "");
                                if (detectedTitleId.isEmpty() && !appId.isEmpty()) detectedTitleId = appId;
                                else if (detectedTitleId.isEmpty() && !tid.isEmpty()) detectedTitleId = tid;
                                if (detectedName.isEmpty() && !nm.isEmpty()) detectedName = nm;
                            }
                        } catch (Throwable ignored) {}
                    } else {
                        r.append("probe_error=").append(dev.peanuts.importer.Native.lastError()).append('\n');
                    }
                }
            }
        }

        sum.append("Игра: ").append(detectedName.isEmpty() ? "(не определена)" : detectedName);
        sum.append("\nTitle ID: ").append(detectedTitleId.isEmpty() ? "(не найден)" : detectedTitleId);
        if (detectedTitleId.startsWith("0400")) sum.append(" [Switch 2 / Ounce]");
        else if (detectedTitleId.startsWith("0100")) sum.append(" [Switch 1]");
        sum.append("\nФайлов: ").append(inputs.size());
        if (!keysLoaded) sum.append("\nКлючи: ошибка или не заданы");

        // 3. ExeFS extraction & header inspection (temporary dir always cleaned up!)
        r.append("\n## 3. ExeFS, NSO Build IDs & NPDM\n");
        File tmpExefs = new File(a.getCacheDir(), "survey_exefs_" + System.currentTimeMillis());
        try {
            if (dumpFolder != null) {
                List<File> exefsDirs = findExefsDirs(dumpFolder);
                if (exefsDirs.isEmpty()) r.append("exefs_dirs=none\n");
                for (File ed : exefsDirs) {
                    r.append("\n### ExeFS dir: ").append(relPath(dumpFolder, ed)).append('\n');
                    inspectExefsDir(ed, r, sum);
                }
            } else if (!containerFiles.isEmpty() && keysLoaded && !detectedTitleId.isEmpty()) {
                tmpExefs.mkdirs();
                String[] inPaths = new String[containerFiles.size()];
                for (int i = 0; i < containerFiles.size(); i++) inPaths[i] = containerFiles.get(i).getPath();
                int erc = dev.peanuts.importer.Native.extractExefs(
                        tmpExefs.getPath(), inPaths, detectedTitleId.toLowerCase(Locale.ROOT), null);
                r.append("extract_exefs_rc=").append(erc);
                if (erc != 0) {
                    String err = dev.peanuts.importer.Native.lastError();
                    r.append(" err=").append(err).append('\n');
                    sum.append("\nExeFS: ").append(err);
                } else {
                    r.append('\n');
                    File directTsv = new File(tmpExefs, "nsp-direct.tsv");
                    if (directTsv.isFile()) {
                        r.append("--- nsp-direct.tsv ---\n");
                        r.append(new String(Files.readAllBytes(directTsv.toPath()), StandardCharsets.UTF_8)).append('\n');
                    }
                    List<File> exefsDirs = findExefsDirs(tmpExefs);
                    for (File ed : exefsDirs) {
                        r.append("\n### Extracted ExeFS: ").append(relPath(tmpExefs, ed)).append('\n');
                        inspectExefsDir(ed, r, sum);
                    }
                }
            } else {
                r.append("extract_exefs=skipped (need prod.keys and detected title_id or dump folder)\n");
            }
        } finally {
            deleteTree(tmpExefs);
        }

        // 4. RomFS tree & magic bytes (zero RomFS copy)
        r.append("\n## 4. RomFS Tree & Header Magics\n");
        if (dumpFolder != null) {
            List<File> romfsDirs = findRomfsDirs(dumpFolder);
            if (romfsDirs.isEmpty()) r.append("romfs_dirs=none\n");
            for (File rd : romfsDirs) {
                r.append("### RomFS dir: ").append(relPath(dumpFolder, rd)).append('\n');
                inspectRomfsFolder(rd, r, sum);
            }
        } else if (!containerFiles.isEmpty() && keysLoaded) {
            StringBuilder spec = new StringBuilder("nsp:");
            for (int i = 0; i < containerFiles.size(); i++) {
                if (i > 0) spec.append('|');
                spec.append(containerFiles.get(i).getPath());
            }
            String listing = dev.peanuts.importer.Native.listRomfs(spec.toString(), 4000);
            if (listing == null || listing.isEmpty()) {
                String err = dev.peanuts.importer.Native.lastError();
                r.append("romfs_list_error=").append(err).append('\n');
                sum.append("\nRomFS: ").append(err);
            } else {
                summarizeRomfsListing(listing, r, sum);
            }
        } else {
            r.append("romfs_list=skipped\n");
        }

        String idTag = detectedTitleId.isEmpty() ? "unknown" : detectedTitleId;
        File out = new File(LogProvider.dir(a), "survey-" + idTag + "-" + ts + LogProvider.SURVEY);
        Files.write(out.toPath(), r.toString().getBytes(StandardCharsets.UTF_8));
        return out;
    }

    private static void summarizeKeyNames(File keysFile, StringBuilder r) {
        try {
            List<String> lines = Files.readAllLines(keysFile.toPath(), StandardCharsets.UTF_8);
            List<String> names = new ArrayList<>();
            int maxMaster = -1, maxApp = -1, maxTitleKek = -1;
            for (String line : lines) {
                String l = line.trim();
                if (l.isEmpty() || l.startsWith("#")) continue;
                int eq = l.indexOf('=');
                if (eq <= 0) continue;
                String k = l.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                names.add(k);
                maxMaster = Math.max(maxMaster, parseHexSuffix(k, "master_key_"));
                maxApp = Math.max(maxApp, parseHexSuffix(k, "key_area_key_application_"));
                maxTitleKek = Math.max(maxTitleKek, parseHexSuffix(k, "titlekek_"));
            }
            r.append("prod_keys_count=").append(names.size())
                    .append(" max_master_key=").append(maxMaster >= 0 ? String.format(Locale.ROOT, "%02x", maxMaster) : "none")
                    .append(" max_kak_app=").append(maxApp >= 0 ? String.format(Locale.ROOT, "%02x", maxApp) : "none")
                    .append(" max_titlekek=").append(maxTitleKek >= 0 ? String.format(Locale.ROOT, "%02x", maxTitleKek) : "none")
                    .append('\n');
            // List non-standard / Switch 2 key names (strictly names only, NEVER values!)
            StringBuilder extra = new StringBuilder();
            for (String k : names) {
                if (k.contains("ounce") || k.contains("mariko") || k.contains("sd_") || k.contains("header") || k.contains("s2") || k.contains("switch2")) {
                    if (extra.length() > 0) extra.append(", ");
                    extra.append(k);
                }
            }
            if (extra.length() > 0) r.append("prod_keys_notable_names=").append(extra).append('\n');
        } catch (IOException e) {
            r.append("prod_keys_read_error=").append(e.getMessage()).append('\n');
        }
    }

    private static int parseHexSuffix(String k, String prefix) {
        if (!k.startsWith(prefix)) return -1;
        try { return Integer.parseInt(k.substring(prefix.length()), 16); } catch (NumberFormatException e) { return -1; }
    }

    private static void inspectExefsDir(File dir, StringBuilder r, StringBuilder sum) {
        File[] files = dir.listFiles();
        if (files == null) return;
        Arrays.sort(files, Comparator.comparing(File::getName));
        StringBuilder modsSummary = new StringBuilder();
        for (File f : files) {
            if (!f.isFile()) continue;
            String name = f.getName();
            r.append("file=").append(name).append(" size=").append(f.length());
            byte[] head = readHead(f, 256);
            if (head.length >= 4) {
                String magic = ascii4(head, 0);
                r.append(" magic=").append(magic);
                if ("NSO0".equals(magic) && head.length >= 0x60) {
                    int flags = u32(head, 0x0C);
                    int textSz = u32(head, 0x18);
                    int roSz = u32(head, 0x28);
                    int dataSz = u32(head, 0x38);
                    String buildId = toHex(head, 0x40, 16);
                    r.append(" flags=0x").append(Integer.toHexString(flags))
                            .append(" build_id=").append(buildId)
                            .append(" text=").append(textSz)
                            .append(" ro=").append(roSz)
                            .append(" data=").append(dataSz);
                    if ((flags & 0x40) != 0) r.append(" [ZBIC]");
                    if (modsSummary.length() > 0) modsSummary.append(", ");
                    modsSummary.append(name).append('=').append(buildId.substring(0, 12));
                } else if ("NRO0".equals(magic) && head.length >= 0x20) {
                    int nflags = u32(head, 0x18);
                    r.append(" nro_flags=0x").append(Integer.toHexString(nflags));
                    if ((nflags & 1) != 0) r.append(" [COMPRESSED_NRO_23+]");
                } else if ("META".equals(magic) && head.length >= 0x80) {
                    int mflags = head[0x0C] & 0xFF;
                    int addrType = (mflags >> 1) & 0x07;
                    int prio = head[0x0E] & 0xFF;
                    int core = head[0x0F] & 0xFF;
                    int stackSz = u32(head, 0x18);
                    int sysRes = u32(head, 0x1C);
                    String title = trimAscii(head, 0x20, 16);
                    int aciOff = u32(head, 0x70);
                    r.append(" is64=").append((mflags & 1) != 0)
                            .append(" addr_space=").append(addrType)
                            .append(" prio=").append(prio)
                            .append(" core=").append(core)
                            .append(" stack=0x").append(Integer.toHexString(stackSz))
                            .append(" sys_res=0x").append(Integer.toHexString(sysRes))
                            .append(" npdm_name=").append(title);
                    byte[] full = readHead(f, Math.min((int) f.length(), 4096));
                    if (aciOff > 0 && aciOff + 0x18 <= full.length && "ACI0".equals(ascii4(full, aciOff))) {
                        long pid = u64(full, aciOff + 0x10);
                        r.append(String.format(Locale.ROOT, " aci_program_id=%016X", pid));
                    }
                    sum.append("\nNPDM: 64bit=").append((mflags & 1) != 0)
                            .append(" addrSpace=").append(addrType)
                            .append(" sysRes=0x").append(Integer.toHexString(sysRes));
                } else if (name.equalsIgnoreCase("control.nacp") && f.length() >= 0x3070) {
                    byte[] nacp = readHead(f, 0x3070);
                    String ver = trimAscii(nacp, 0x3060, 16);
                    r.append(" display_version=").append(ver);
                    if (!ver.isEmpty()) sum.append("\nВерсия: ").append(ver);
                }
            }
            r.append('\n');
            if ("sdk".equals(name) || "main".equals(name)) {
                scanModuleStrings(f, name, r);
            }
        }
        if (modsSummary.length() > 0) sum.append("\nМодули: ").append(modsSummary);
    }

    private static void scanModuleStrings(File f, String name, StringBuilder r) {
        // Lightweight scan of uncompressed bytes (up to 4 MiB) for SDK / Engine strings
        String[] needles = {
                "nnSdk-", "Ounce", "EpicGames+UnrealEngine", "UnrealEngine", "UE5",
                "SF_GLSL_SWITCH", "OodleLZ_Decompress", "glslcCompile", "NVN2", "nvn2", "Binned3"
        };
        byte[] buf = new byte[1 << 20];
        Map<String, String> found = new LinkedHashMap<>();
        try (FileInputStream in = new FileInputStream(f)) {
            long readTotal = 0;
            int n;
            while (readTotal < (8L << 20) && (n = in.read(buf)) > 0) {
                readTotal += n;
                String chunk = new String(buf, 0, n, StandardCharsets.ISO_8859_1);
                for (String needle : needles) {
                    if (found.containsKey(needle)) continue;
                    int idx = chunk.indexOf(needle);
                    if (idx >= 0) {
                        int end = idx;
                        while (end < n && end - idx < 64) {
                            int ch = buf[end] & 0xFF;
                            if (ch < 0x20 || ch >= 0x7F) break;
                            end++;
                        }
                        found.put(needle, chunk.substring(idx, end));
                    }
                }
            }
        } catch (IOException ignored) {}
        if (!found.isEmpty()) {
            r.append("strings_").append(name).append('=');
            boolean first = true;
            for (String v : found.values()) {
                if (!first) r.append(" | ");
                first = false;
                r.append(v);
            }
            r.append('\n');
        }
    }

    private static void summarizeRomfsListing(String listing, StringBuilder r, StringBuilder sum) {
        String[] lines = listing.split("\n");
        String header = lines.length > 0 && lines[0].startsWith("#SUMMARY") ? lines[0] : "";
        if (!header.isEmpty()) {
            r.append(header).append('\n');
            sum.append("\nRomFS: ").append(header.replace("#SUMMARY ", ""));
        }
        Map<String, long[]> extStats = new TreeMap<>();
        List<String[]> entries = new ArrayList<>();
        for (int i = header.isEmpty() ? 0 : 1; i < lines.length; i++) {
            String[] p = lines[i].split("\t", 3);
            if (p.length < 3) continue;
            long sz = 0;
            try { sz = Long.parseLong(p[0]); } catch (NumberFormatException ignored) {}
            entries.add(p);
            String ext = extOf(p[2]);
            long[] st = extStats.computeIfAbsent(ext, k -> new long[2]);
            st[0]++;
            st[1] += sz;
        }
        r.append("\n### RomFS Extensions\n");
        for (Map.Entry<String, long[]> e : extStats.entrySet()) {
            r.append(String.format(Locale.ROOT, "ext=%-10s count=%-6d bytes=%d\n", e.getKey(), e.getValue()[0], e.getValue()[1]));
        }
        entries.sort((x, y) -> Long.compare(parseLongSafe(y[0]), parseLongSafe(x[0])));
        r.append("\n### Largest & Key RomFS Files (size | magic32 | path)\n");
        int shown = 0;
        for (String[] p : entries) {
            String path = p[2];
            String lower = path.toLowerCase(Locale.ROOT);
            boolean keyFile = lower.endsWith(".pak") || lower.endsWith(".utoc") || lower.endsWith(".ucas")
                    || lower.endsWith(".nro") || lower.endsWith(".bnsh") || lower.endsWith(".bahs")
                    || lower.contains("shader");
            if (shown < 120 || (keyFile && shown < 300)) {
                r.append(p[0]).append('\t').append(p[1].isEmpty() ? "-" : p[1]).append('\t').append(path).append('\n');
                shown++;
            }
        }
    }

    private static void inspectRomfsFolder(File root, StringBuilder r, StringBuilder sum) {
        List<File> files = new ArrayList<>();
        collectFiles(root, files, 4000);
        long totalBytes = 0;
        Map<String, long[]> extStats = new TreeMap<>();
        for (File f : files) {
            long sz = f.length();
            totalBytes += sz;
            String ext = extOf(f.getName());
            long[] st = extStats.computeIfAbsent(ext, k -> new long[2]);
            st[0]++;
            st[1] += sz;
        }
        r.append("#SUMMARY files=").append(files.size()).append(" bytes=").append(totalBytes).append('\n');
        sum.append("\nRomFS (папка): ").append(files.size()).append(" файлов");
        for (Map.Entry<String, long[]> e : extStats.entrySet()) {
            r.append(String.format(Locale.ROOT, "ext=%-10s count=%-6d bytes=%d\n", e.getKey(), e.getValue()[0], e.getValue()[1]));
        }
        files.sort((a, b) -> Long.compare(b.length(), a.length()));
        int shown = 0;
        for (File f : files) {
            if (shown++ >= 120) break;
            r.append(f.length()).append('\t').append(readHeadHex(f, 32)).append('\t').append(relPath(root, f)).append('\n');
        }
    }

    private static void collectFiles(File dir, List<File> out, int limit) {
        if (out.size() >= limit) return;
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            if (out.size() >= limit) return;
            if (f.isDirectory()) collectFiles(f, out, limit);
            else if (f.isFile()) out.add(f);
        }
    }

    private static List<File> findExefsDirs(File root) {
        List<File> out = new ArrayList<>();
        findNamedDirs(root, "exefs", out, 0);
        if (out.isEmpty() && (new File(root, "main.npdm").isFile() || new File(root, "main").isFile())) out.add(root);
        return out;
    }

    private static List<File> findRomfsDirs(File root) {
        List<File> out = new ArrayList<>();
        findNamedDirs(root, "romfs", out, 0);
        return out;
    }

    private static void findNamedDirs(File dir, String want, List<File> out, int depth) {
        if (depth > 4 || dir == null || !dir.isDirectory()) return;
        if (dir.getName().equalsIgnoreCase(want)) { out.add(dir); return; }
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) if (f.isDirectory()) findNamedDirs(f, want, out, depth + 1);
    }

    private static boolean isSwitchContainer(String name) {
        String l = name.toLowerCase(Locale.ROOT);
        return l.endsWith(".nsp") || l.endsWith(".xci") || l.endsWith(".nsz") || l.endsWith(".xcz");
    }

    private static byte[] readHead(File f, int max) {
        int want = (int) Math.min(f.length(), max);
        if (want <= 0) return new byte[0];
        byte[] b = new byte[want];
        try (FileInputStream in = new FileInputStream(f)) {
            int got = 0;
            while (got < want) {
                int n = in.read(b, got, want - got);
                if (n <= 0) break;
                got += n;
            }
            return got == want ? b : Arrays.copyOf(b, got);
        } catch (IOException e) {
            return new byte[0];
        }
    }

    private static String readHeadHex(File f, int max) {
        byte[] b = readHead(f, max);
        return toHex(b, 0, b.length);
    }

    private static String toHex(byte[] b, int off, int len) {
        if (b == null || off >= b.length) return "";
        int end = Math.min(b.length, off + len);
        char[] c = new char[(end - off) * 2];
        for (int i = off, j = 0; i < end; i++) {
            int v = b[i] & 0xFF;
            c[j++] = HEX[v >>> 4];
            c[j++] = HEX[v & 0x0F];
        }
        return new String(c);
    }

    private static String ascii4(byte[] b, int off) {
        if (off + 4 > b.length) return "";
        StringBuilder sb = new StringBuilder(4);
        for (int i = off; i < off + 4; i++) {
            int c = b[i] & 0xFF;
            sb.append(c >= 0x20 && c < 0x7F ? (char) c : '.');
        }
        return sb.toString();
    }

    private static String trimAscii(byte[] b, int off, int len) {
        StringBuilder sb = new StringBuilder();
        for (int i = off; i < Math.min(b.length, off + len); i++) {
            int c = b[i] & 0xFF;
            if (c == 0) break;
            if (c >= 0x20 && c < 0x7F) sb.append((char) c);
        }
        return sb.toString().trim();
    }

    private static int u32(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
    }

    private static long u64(byte[] b, int o) {
        return (u32(b, o) & 0xFFFFFFFFL) | (((long) u32(b, o + 4)) << 32);
    }

    private static long parseLongSafe(String s) {
        try { return Long.parseLong(s); } catch (NumberFormatException e) { return 0; }
    }

    private static String extOf(String path) {
        int sl = path.lastIndexOf('/');
        String nm = sl >= 0 ? path.substring(sl + 1) : path;
        int dot = nm.lastIndexOf('.');
        return dot >= 0 && dot < nm.length() - 1 ? nm.substring(dot).toLowerCase(Locale.ROOT) : "(none)";
    }

    private static String relPath(File root, File f) {
        String rp = root.getPath(), fp = f.getPath();
        return fp.startsWith(rp) ? fp.substring(rp.length()) : f.getName();
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] list = f.listFiles();
        if (list != null) for (File c : list) deleteTree(c);
        f.delete();
    }
}
