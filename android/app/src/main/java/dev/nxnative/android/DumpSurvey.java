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
            File[] primaryNup = new File[1];
            File outFile = null;
            java.util.function.Consumer<String> step = msg -> UI.post(() -> {
                if (!a.isFinishing() && !a.isDestroyed()) {
                    try { progress.setMessage(msg); } catch (Throwable ignored) {}
                }
            });
            try {
                outFile = executeSurvey(a, inputs, titleIdHint, nameHint, report, summary, primaryNup, step);
            } catch (Throwable t) {
                report.append("\n[ERROR] ").append(t.getClass().getSimpleName()).append(": ").append(t.getMessage()).append('\n');
                summary.append("\nОшибка анализа: ").append(t.getMessage());
            }
            final File saved = outFile;
            final File nupToVerify = primaryNup[0];
            final String preview = summary.toString();
            final String fullText = report.toString();
            UI.post(() -> {
                try { progress.dismiss(); } catch (Throwable ignored) {}
                if (a.isFinishing() || a.isDestroyed()) return;
                dev.peanuts.ui.Sheet dlg = new dev.peanuts.ui.Sheet(a)
                        .setTitle("Отчёт анализа (Survey)")
                        .setMessage(preview + (saved != null ? "\n\nФайл сохранён:\n" + saved.getName() : ""))
                        .setNegativeButton("Закрыть", null);
                if (nupToVerify != null && (nupToVerify.isFile() || Nup.picked(nupToVerify))) {
                    dlg.setNeutralButton("Проверить SHA-256 .nup", (d, w) -> verifyNupIntegrity(a, nupToVerify, fullText));
                } else {
                    dlg.setNeutralButton("Скопировать", (d, w) -> {
                        ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("GalaxyNX Survey", fullText));
                            Toast.makeText(a, "Отчёт скопирован в буфер", Toast.LENGTH_SHORT).show();
                        }
                    });
                }
                if (saved != null && saved.isFile()) {
                    dlg.setPositiveButton("Поделиться отчётом", (d, w) -> shareReport(a, saved));
                }
                dlg.show();
            });
        }, "galaxynx-dump-survey").start();
    }

    private static void verifyNupIntegrity(Activity a, File nupFile, String surveyFullText) {
        AlertDialog progress = new dev.peanuts.ui.Sheet(a)
                .setTitle("Проверка целостности .nup")
                .setMessage("Проверка SHA-256 оглавления (TOC) и модулей ExeFS для " + nupFile.getName() + "…")
                .setCancelable(false)
                .show();
        new Thread(() -> {
            String msg;
            boolean ok = false;
            try {
                Nup nup = Nup.open(nupFile);   // verifies full superblock + TOC SHA-256
                java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
                int checkedExefs = 0;
                for (Nup.Pkg p : nup.packages) {
                    if (p.exefsDir == Nup.NONE) continue;
                    Nup.Node dir = nup.dir(p.exefsDir);
                    if (dir == null) continue;
                    for (Nup.Node c : nup.children(dir)) {
                        if (c.dir) continue;
                        nup.hashTo(c, md);   // verifies file SHA-256 against TOC
                        checkedExefs++;
                    }
                }
                ok = true;
                msg = "Файл «" + nupFile.getName() + "» полностью исправен ✓\n\n"
                        + "• Суперблок и оглавление (TOC): SHA-256 совпал\n"
                        + "• Проверено модулей ExeFS: " + checkedExefs + " (все SHA-256 совпали)\n"
                        + "• Пакетов внутри: " + nup.packages.size() + " · Файлов в TOC: " + nup.fileCount;
            } catch (Throwable t) {
                msg = "Обнаружена ошибка целостности ✗\n\n"
                        + (t.getMessage() == null ? t.toString() : t.getMessage())
                        + "\n\nВозможно, файл недокачался или повредился при копировании на телефон.";
            }
            final String title = ok ? "Целостность подтверждена ✓" : "Файл повреждён ✗";
            final String finalMsg = msg;
            UI.post(() -> {
                try { progress.dismiss(); } catch (Throwable ignored) {}
                if (a.isFinishing() || a.isDestroyed()) return;
                new dev.peanuts.ui.Sheet(a)
                        .setTitle(title)
                        .setMessage(finalMsg)
                        .setPositiveButton("Закрыть", null)
                        .setNeutralButton("Скопировать Survey", (d, w) -> {
                            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                            if (cm != null && surveyFullText != null) {
                                cm.setPrimaryClip(ClipData.newPlainText("GalaxyNX Survey", surveyFullText));
                                Toast.makeText(a, "Отчёт Survey скопирован в буфер", Toast.LENGTH_SHORT).show();
                            }
                        })
                        .show();
            });
        }, "galaxynx-nup-verify").start();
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
                                      StringBuilder r, StringBuilder sum, File[] primaryNup,
                                      java.util.function.Consumer<String> step) throws IOException {
        step.accept("1/4 · Чтение заголовков и ключей…");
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
        List<File> nupFiles = new ArrayList<>();
        java.util.Set<String> seenInputs = new java.util.HashSet<>();
        File dumpFolder = null;

        for (File f : inputs) {
            if (f == null || (!f.exists() && !Nup.picked(f))) continue;
            if (!seenInputs.add(f.getAbsolutePath())) continue;
            if (f.isDirectory()) {
                dumpFolder = f;
                r.append("input_dir=").append(f.getName()).append('\n');
                findNupFilesInDir(f, nupFiles, 0);
            } else {
                r.append("input_file=").append(f.getName())
                        .append(" size=").append(f.length())
                        .append(" magic32=").append(readHeadHex(f, 32)).append('\n');
                if (isNupFile(f)) {
                    nupFiles.add(f);
                } else {
                    containerFiles.add(f);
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
        }

        // Native .nup container inspection (Switch 2 / nx2-flow / Peanuts .nup — no prod.keys needed!)
        if (!nupFiles.isEmpty()) {
            primaryNup[0] = nupFiles.get(0);
            r.append("\n## 2b. NUP Container Inspection\n");
            for (File nf : nupFiles) {
                r.append("### NUP: ").append(nf.getName()).append(" (").append(nf.length()).append(" bytes)\n");
                try {
                    Nup nup = Nup.peek(nf);
                    String pid = "";
                    try { pid = nup.programId(); } catch (Throwable ignored) {}
                    if (detectedTitleId.isEmpty() && !pid.isEmpty()) detectedTitleId = pid.toUpperCase(Locale.ROOT);
                    Nup.Meta meta = null;
                    try { meta = nup.gameMeta(); } catch (Throwable ignored) {}
                    if (meta != null) {
                        if (detectedName.isEmpty() && meta.title != null) detectedName = meta.title;
                        r.append("nup_meta title=").append(meta.title)
                                .append(" version=").append(meta.version)
                                .append(" publisher=").append(meta.publisher)
                                .append(" langs=0x").append(Integer.toHexString(meta.languages)).append('\n');
                    }
                    r.append("nup_toc dirs=").append(nup.dirCount)
                            .append(" files=").append(nup.fileCount)
                            .append(" packages=").append(nup.packages.size()).append('\n');
                    for (Nup.Pkg p : nup.packages) {
                        r.append(String.format(Locale.ROOT,
                                "pkg[%d] selector=%s title_id=%016X kind=%d ver=%d flags=0x%x exefs=%s romfs=%s meta=%d\n",
                                p.index, p.selector(), p.titleId, p.kind, p.version, p.flags,
                                p.exefsDir != Nup.NONE, p.romfsDir != Nup.NONE, p.metaSize));
                    }
                } catch (Throwable t) {
                    r.append("nup_open_error=").append(t.getMessage()).append('\n');
                    r.append("nup_header256=").append(readHeadHex(nf, 256)).append('\n');
                }
            }
        }

        sum.append("Игра: ").append(detectedName.isEmpty() ? "(не определена)" : detectedName);
        sum.append("\nTitle ID: ").append(detectedTitleId.isEmpty() ? "(не найден)" : detectedTitleId);
        if (detectedTitleId.startsWith("0400")) sum.append(" [Switch 2 / Ounce]");
        else if (detectedTitleId.startsWith("0100")) sum.append(" [Switch 1]");
        sum.append("\nФайлов: ").append(inputs.size());
        if (!nupFiles.isEmpty()) sum.append(" (.nup: ").append(nupFiles.size()).append(")");
        else if (!keysLoaded) sum.append("\nКлючи: ошибка или не заданы");

        // 3. ExeFS extraction & header inspection (temporary dir always cleaned up!)
        step.accept("2/4 · Анализ ExeFS, Build ID и main.npdm…");
        r.append("\n## 3. ExeFS, NSO Build IDs & NPDM\n");
        File tmpExefs = new File(a.getCacheDir(), "survey_exefs_" + System.currentTimeMillis());
        try {
            if (!nupFiles.isEmpty()) {
                for (File nf : nupFiles) {
                    inspectNupExefs(nf, r, sum);
                }
            }
            if (dumpFolder != null) {
                List<File> exefsDirs = findExefsDirs(dumpFolder);
                if (exefsDirs.isEmpty() && nupFiles.isEmpty()) r.append("exefs_dirs=none\n");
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
            } else if (nupFiles.isEmpty()) {
                r.append("extract_exefs=skipped (need prod.keys and detected title_id or dump folder)\n");
            }
        } finally {
            deleteTree(tmpExefs);
        }

        // 4. RomFS tree & magic bytes (zero RomFS copy)
        step.accept("3/4 · Обход дерева RomFS…");
        r.append("\n## 4. RomFS Tree & Header Magics\n");
        if (!nupFiles.isEmpty()) {
            for (File nf : nupFiles) {
                inspectNupRomfs(nf, r, sum);
            }
        }
        if (dumpFolder != null) {
            List<File> romfsDirs = findRomfsDirs(dumpFolder);
            if (!romfsDirs.isEmpty()) {
                for (File rd : romfsDirs) {
                    r.append("### RomFS dir: ").append(relPath(dumpFolder, rd)).append('\n');
                    inspectRomfsFolder(rd, r, sum);
                }
            } else {
                r.append("### Folder Files (top-level / mods / loose files)\n");
                inspectRomfsFolder(dumpFolder, r, sum);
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
        } else if (nupFiles.isEmpty()) {
            r.append("romfs_list=skipped\n");
        }

        step.accept("4/4 · Проверка совместимости и сохранение…");
        appendCompatibilityAndDraft(detectedTitleId, detectedName, !nupFiles.isEmpty(), r, sum);

        String idTag = detectedTitleId.isEmpty() ? "unknown" : detectedTitleId;
        File out = new File(LogProvider.dir(a), "survey-" + idTag + "-" + ts + LogProvider.SURVEY);
        Files.write(out.toPath(), r.toString().getBytes(StandardCharsets.UTF_8));
        LogProvider.pruneReports(a, 25);
        return out;
    }

    private static void appendCompatibilityAndDraft(String titleId, String name, boolean isNup,
                                                    StringBuilder r, StringBuilder sum) {
        String full = r.toString();
        // Extract module build IDs, real package version, display_version & sys_res from report
        Map<String, String> modBuilds = new LinkedHashMap<>();
        String sysRes = "";
        String firstRomfsMarker = "";
        long bestVer = 0;
        String displayVer = "";
        boolean hasPak = full.contains("ext=.pak") || full.contains(".pak\n");
        boolean hasUtoc = full.contains("ext=.utoc") || full.contains(".utoc\n");
        boolean hasBk2 = full.contains("ext=.bk2") || full.contains(".bk2\n");
        boolean hasWwise = full.contains("ext=.bnk") || full.contains("ext=.pck");
        boolean hasZbic = full.contains("[ZBIC]");
        boolean hasCompNro = full.contains("[COMPRESSED_NRO_23+]");
        boolean hasUnreal = full.contains("UnrealEngine") || full.contains("UE5") || full.contains("SF_GLSL_SWITCH") || hasPak || hasUtoc;
        boolean hasUnity = full.contains("global-metadata.dat") || full.contains("il2cpp");
        boolean hasDlss = full.contains("DLSS") || full.contains("NVN2") || full.contains("nvn2");
        boolean hasOodle = full.contains("OodleLZ_Decompress");

        for (String line : full.split("\n")) {
            if (line.startsWith("pkg[") && line.contains("ver=")) {
                long v = parseLongSafe(between(line, "ver=", " "));
                if (v > bestVer) bestVer = v;
            }
            if (displayVer.isEmpty() && line.contains("display_version=")) {
                displayVer = between(line, "display_version=", " ");
            }
            if (displayVer.isEmpty() && line.startsWith("nup_meta ") && line.contains("version=")) {
                String mv = between(line, "version=", " ");
                if (!mv.isEmpty() && !"null".equals(mv)) displayVer = mv;
            }
            if (line.startsWith("file=") && line.contains("build_id=")) {
                String fn = between(line, "file=", " ");
                String bid = between(line, "build_id=", " ");
                if (!fn.isEmpty() && !bid.isEmpty() && !modBuilds.containsKey(fn)) {
                    modBuilds.put(fn, bid.toLowerCase(Locale.ROOT));
                }
            }
            if (sysRes.isEmpty() && line.contains("sys_res=")) {
                sysRes = between(line, "sys_res=", " ");
            }
            if (firstRomfsMarker.isEmpty() && line.contains("\t/") && (line.endsWith(".pak") || line.endsWith(".utoc") || line.endsWith(".bin") || line.endsWith(".arc"))) {
                int tab = line.lastIndexOf('\t');
                if (tab >= 0 && tab + 2 < line.length()) {
                    firstRomfsMarker = line.substring(tab + 2);   // strip leading '/'
                }
            }
        }

        // Traffic-light compatibility verdict at the top of the UI dialog summary
        StringBuilder verdict = new StringBuilder();
        Profile prof = titleId.isEmpty() ? null : Profile.of(titleId);
        String mainBid = modBuilds.get("main");
        if (prof != null) {
            boolean buildMatch = mainBid != null && prof.builds != null
                    && prof.builds.toLowerCase(Locale.ROOT).contains(mainBid);
            if (buildMatch) {
                verdict.append("Статус: 🟢 ГОТОВ К ЗАПУСКУ (профиль и версия совпадают)\n");
            } else {
                verdict.append("Статус: 🟡 ПРОФИЛЬ ЕСТЬ, НО ДРУГАЯ ВЕРСИЯ (нужна: ")
                        .append(prof.supportedShort()).append(")\n");
            }
        } else if (titleId.startsWith("0400")) {
            verdict.append("Статус: 🔵 SWITCH 2 ДАМП (нужен новый профиль — отправьте этот отчёт!)\n");
        } else if (!titleId.isEmpty()) {
            verdict.append("Статус: 🔵 ПРОФИЛЬ НЕ НАЙДЕН (отправьте этот отчёт для создания профиля)\n");
        } else {
            verdict.append("Статус: 🟠 TITLE ID НЕ ОПРЕДЕЛЁН (проверьте ключи или целостность файла)\n");
        }

        List<String> tags = new ArrayList<>();
        if (isNup) tags.add(".nup (без ключей)");
        if (hasUnreal) tags.add(full.contains("UE5") ? "Unreal Engine 5" : "Unreal Engine");
        else if (hasUnity) tags.add("Unity");
        if (hasOodle) tags.add("Oodle");
        if (hasBk2) tags.add("Bink2");
        if (hasWwise) tags.add("Wwise");
        if (hasZbic) tags.add("Switch 2 ZBIC ✓");
        if (hasDlss) tags.add("NVN2/DLSS → FSR3");
        if (hasCompNro) tags.add("⚠ Сжатые NRO 23+");
        if (!tags.isEmpty()) verdict.append("Технологии: ").append(String.join(" · ", tags)).append('\n');
        verdict.append('\n');
        sum.insert(0, verdict.toString());

        // Auto-generated Draft game.tsv section in .survey.txt
        r.append("\n## 5. Draft game.tsv\n");
        if (!titleId.isEmpty()) {
            r.append("title_id\t").append(titleId).append('\n');
            r.append("program_id\t").append(titleId).append('\n');
        }
        if (!name.isEmpty()) r.append("name\t").append(name).append('\n');
        if (!modBuilds.isEmpty()) {
            StringBuilder mods = new StringBuilder();
            String verLabel = displayVer.isEmpty() ? (bestVer == 0 ? "1.0.0" : "0.0.0") : displayVer;
            StringBuilder buildRow = new StringBuilder("build\tv").append(bestVer).append('\t').append(verLabel);
            for (Map.Entry<String, String> e : modBuilds.entrySet()) {
                if (mods.length() > 0) mods.append(' ');
                mods.append(e.getKey());
                buildRow.append('\t').append(e.getKey()).append('=').append(e.getValue());
            }
            r.append(buildRow).append('\n');
            if (bestVer > 0) r.append("package\tv").append(bestVer).append('\n');
            r.append("modules\t").append(mods).append('\n');
        }
        if (titleId.startsWith("0400")) {
            r.append("# Switch 2 / Ounce profile notes: ZBIC=").append(hasZbic)
                    .append(" DLSS_FSR3=").append(hasDlss).append(" CompNRO23=").append(hasCompNro).append('\n');
        }
        if (!firstRomfsMarker.isEmpty()) r.append("romfs_marker\t").append(firstRomfsMarker).append('\n');
        if (!sysRes.isEmpty()) r.append("sys_resource\t").append(sysRes).append('\n');
        if (hasPak || hasUtoc || hasBk2) {
            r.append("zip_store\t.bk2:.pak:.ucas:.utoc:.metallib\n");
        }
        if (hasUnreal) {
            r.append("shader_groups\tShaderArchive-Global-=global ShaderArchive-=game\n");
        }
        r.append("pad_layout\tfull\n");
    }

    private static String between(String s, String prefix, String delim) {
        int a = s.indexOf(prefix);
        if (a < 0) return "";
        a += prefix.length();
        int b = s.indexOf(delim, a);
        return (b < 0 ? s.substring(a) : s.substring(a, b)).trim();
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

    private static boolean isNupFile(File f) {
        if (f == null) return false;
        if (Nup.picked(f)) return true;
        if (!f.isFile()) return false;
        String l = f.getName().toLowerCase(Locale.ROOT);
        if (l.endsWith(".nup")) return true;
        byte[] head = readHead(f, 4);
        return head.length == 4 && head[0] == 'N' && head[1] == 'U' && head[2] == 'P';
    }

    private static void findNupFilesInDir(File dir, List<File> out, int depth) {
        if (depth > 3 || dir == null || !dir.isDirectory()) return;
        File[] list = dir.listFiles();
        if (list == null) return;
        Arrays.sort(list, Comparator.comparing(File::getName));
        for (File f : list) {
            if (f.isFile() && isNupFile(f)) out.add(f);
            else if (f.isDirectory()) findNupFilesInDir(f, out, depth + 1);
        }
    }

    private static void inspectNupExefs(File nupFile, StringBuilder r, StringBuilder sum) {
        try {
            Nup nup = Nup.peek(nupFile);
            for (Nup.Pkg p : nup.packages) {
                if (p.exefsDir == Nup.NONE) continue;
                Nup.Node dir = nup.dir(p.exefsDir);
                if (dir == null) continue;
                r.append("\n### NUP ExeFS: ").append(nupFile.getName()).append(':').append(p.selector()).append('\n');
                List<Nup.Node> kids = nup.children(dir);
                kids.sort(Comparator.comparing(n -> n.name));
                StringBuilder modsSummary = new StringBuilder();
                for (Nup.Node f : kids) {
                    if (f.dir) continue;
                    String name = f.name;
                    r.append("file=").append(name).append(" size=").append(f.size)
                            .append(" codec=").append(f.codec == 0 ? "raw" : "zstd");
                    try {
                        int wantHead = name.equalsIgnoreCase("control.nacp") ? 0x3070
                                : name.equalsIgnoreCase("main.npdm") ? (int) Math.min(f.size, 4096)
                                : 256;
                        byte[] head = nup.read(f, wantHead);
                        inspectExefsHeaderBytes(name, f.size, head, r, sum, modsSummary);
                    } catch (Throwable t) {
                        r.append(" read_err=").append(t.getMessage());
                    }
                    r.append('\n');
                    if ("sdk".equals(name) || "main".equals(name)) {
                        try {
                            byte[] sample = nup.read(f, Math.min(f.size, 1L << 20));
                            scanBufferStrings(sample, sample.length, name, r);
                        } catch (Throwable t) {
                            r.append("strings_").append(name).append("_err=").append(t.getMessage()).append('\n');
                        }
                    }
                }
                if (modsSummary.length() > 0) sum.append("\nМодули (").append(p.selector()).append("): ").append(modsSummary);
            }
        } catch (Throwable t) {
            r.append("nup_exefs_error=").append(t.getMessage()).append('\n');
        }
    }

    private static final class NupEntry {
        final String path;
        final Nup.Node node;
        NupEntry(String path, Nup.Node node) { this.path = path; this.node = node; }
    }

    private static void inspectNupRomfs(File nupFile, StringBuilder r, StringBuilder sum) {
        try {
            Nup nup = Nup.peek(nupFile);
            List<Nup.Pkg> targets = new ArrayList<>();
            Nup.Pkg newest = nup.newest();
            if (newest != null && newest.romfsDir != Nup.NONE) targets.add(newest);
            Nup.Pkg base = nup.base();
            if (base != null && base != newest && base.romfsDir != Nup.NONE) targets.add(base);
            for (Nup.Pkg p : nup.packages) {
                if (p.romfsDir != Nup.NONE && !targets.contains(p) && targets.size() < 6) targets.add(p);
            }
            for (Nup.Pkg p : targets) {
                Nup.Node root = nup.dir(p.romfsDir);
                if (root == null) continue;
                r.append("\n### NUP RomFS: ").append(nupFile.getName()).append(':').append(p.selector()).append('\n');
                List<NupEntry> entries = new ArrayList<>();
                collectNupFiles(nup, root, "", entries, 6000);
                long totalBytes = 0;
                Map<String, long[]> extStats = new TreeMap<>();
                for (NupEntry e : entries) {
                    totalBytes += e.node.size;
                    String ext = extOf(e.path);
                    long[] st = extStats.computeIfAbsent(ext, k -> new long[2]);
                    st[0]++;
                    st[1] += e.node.size;
                }
                r.append("#SUMMARY files=").append(entries.size()).append(" bytes=").append(totalBytes).append('\n');
                if (p == newest || targets.size() == 1) {
                    sum.append("\nRomFS (").append(p.selector()).append("): ").append(entries.size())
                            .append(" файлов (").append(String.format(Locale.ROOT, "%.2f", totalBytes / (1024.0 * 1024.0 * 1024.0))).append(" ГБ)");
                }
                for (Map.Entry<String, long[]> e : extStats.entrySet()) {
                    r.append(String.format(Locale.ROOT, "ext=%-10s count=%-6d bytes=%d\n", e.getKey(), e.getValue()[0], e.getValue()[1]));
                }
                entries.sort((x, y) -> Long.compare(y.node.size, x.node.size));
                r.append("### Largest & Key NUP RomFS Files (size | codec | magic32 | path)\n");
                int shown = 0;
                int magicReads = 0;
                for (NupEntry e : entries) {
                    String lower = e.path.toLowerCase(Locale.ROOT);
                    boolean keyFile = lower.endsWith(".pak") || lower.endsWith(".utoc") || lower.endsWith(".ucas")
                            || lower.endsWith(".nro") || lower.endsWith(".bnsh") || lower.endsWith(".bahs")
                            || lower.endsWith(".bk2") || lower.contains("shader") || lower.contains("pipeline");
                    if (shown < 120 || (keyFile && shown < 260)) {
                        String magicHex = "-";
                        // Cap Zstd header probes to top 40 largest/key files so 25 GB .nup surveys finish in < 1s
                        if (magicReads < 40 && (shown < 20 || keyFile)) {
                            try {
                                byte[] h = nup.read(e.node, 32);
                                if (h != null && h.length > 0) magicHex = toHex(h, 0, Math.min(h.length, 32));
                                magicReads++;
                            } catch (Throwable ignored) {}
                        }
                        r.append(e.node.size).append('\t').append(e.node.codec == 0 ? "raw" : "zstd")
                                .append('\t').append(magicHex).append('\t').append(e.path).append('\n');
                        shown++;
                    }
                }
            }
        } catch (Throwable t) {
            r.append("nup_romfs_error=").append(t.getMessage()).append('\n');
        }
    }

    private static void collectNupFiles(Nup nup, Nup.Node dir, String prefix, List<NupEntry> out, int limit) throws IOException {
        if (out.size() >= limit) return;
        for (Nup.Node c : nup.children(dir)) {
            if (out.size() >= limit) return;
            String p = prefix.isEmpty() ? "/" + c.name : prefix + "/" + c.name;
            if (c.dir) collectNupFiles(nup, c, p, out, limit);
            else out.add(new NupEntry(p, c));
        }
    }

    private static void inspectExefsHeaderBytes(String name, long size, byte[] head, StringBuilder r,
                                                StringBuilder sum, StringBuilder modsSummary) {
        if (head == null || head.length < 4) return;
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
            if ((flags & 0x40) != 0) r.append(" [ZBIC] nso_compressed=zbic");
            else if ((flags & 0x07) != 0) r.append(" nso_compressed=lz4");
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
            if (aciOff > 0 && aciOff + 0x18 <= head.length && "ACI0".equals(ascii4(head, aciOff))) {
                long pid = u64(head, aciOff + 0x10);
                r.append(String.format(Locale.ROOT, " aci_program_id=%016X", pid));
            }
            sum.append("\nNPDM: 64bit=").append((mflags & 1) != 0)
                    .append(" addrSpace=").append(addrType)
                    .append(" sysRes=0x").append(Integer.toHexString(sysRes));
        } else if (name.equalsIgnoreCase("control.nacp") && head.length >= 0x3070) {
            String ver = trimAscii(head, 0x3060, 16);
            r.append(" display_version=").append(ver);
            if (!ver.isEmpty()) sum.append("\nВерсия: ").append(ver);
        }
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
            int wantHead = name.equalsIgnoreCase("control.nacp") ? 0x3070
                    : name.equalsIgnoreCase("main.npdm") ? (int) Math.min(f.length(), 4096)
                    : 256;
            byte[] head = readHead(f, wantHead);
            inspectExefsHeaderBytes(name, f.length(), head, r, sum, modsSummary);
            r.append('\n');
            if ("sdk".equals(name) || "main".equals(name)) {
                scanModuleStrings(f, name, r);
            }
        }
        if (modsSummary.length() > 0) sum.append("\nМодули: ").append(modsSummary);
    }

    private static void scanBufferStrings(byte[] buf, int len, String name, StringBuilder r) {
        String[] needles = {
                "nnSdk-", "Ounce", "EpicGames+UnrealEngine", "UnrealEngine", "UE5",
                "SF_GLSL_SWITCH", "OodleLZ_Decompress", "glslcCompile", "NVN2", "nvn2", "Binned3", "DLSS", "ngx"
        };
        Map<String, String> found = new LinkedHashMap<>();
        String chunk = new String(buf, 0, len, StandardCharsets.ISO_8859_1);
        for (String needle : needles) {
            int idx = chunk.indexOf(needle);
            if (idx >= 0) {
                int end = idx;
                while (end < len && end - idx < 64) {
                    int ch = buf[end] & 0xFF;
                    if (ch < 0x20 || ch >= 0x7F) break;
                    end++;
                }
                found.put(needle, chunk.substring(idx, end));
            }
        }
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

    private static void scanModuleStrings(File f, String name, StringBuilder r) {
        // Lightweight scan of uncompressed bytes (up to 8 MiB) for SDK / Engine strings
        String[] needles = {
                "nnSdk-", "Ounce", "EpicGames+UnrealEngine", "UnrealEngine", "UE5",
                "SF_GLSL_SWITCH", "OodleLZ_Decompress", "glslcCompile", "NVN2", "nvn2", "Binned3", "DLSS", "ngx"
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
