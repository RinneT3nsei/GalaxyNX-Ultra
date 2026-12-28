package dev.nxnative.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dev.peanuts.mods.ModImportUi;
import dev.peanuts.mods.ModImporter;
import dev.peanuts.mods.ModRuntime;

/**
 * Global Smart Mod & Voiceover Installer ("Умная установка мода / озвучки"):
 * User picks ANY mod folder or .zip archive (including nx2-flow packs, multi-voiceover packs, Atmosphere/Ryujinx mods,
 * or bare Unreal .pak/.bk2 folders). Automatically detects which installed game the mod belongs to (by Title ID,
 * main.npdm, or Unreal project root like Phoenix/Content) and lets the user choose which mod variants to install.
 */
final class SmartModWizard {
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private SmartModWizard() {}

    static void open(MainActivity a, int reqDir, int reqZip) {
        if (a == null) return;
        if (!Environment.isExternalStorageManager()) {
            new dev.peanuts.ui.Sheet(a)
                    .setTitle("Нужен доступ ко всем файлам")
                    .setMessage("Чтобы автоматически определить игру и установить мод или озвучку, разрешите доступ ко всем файлам.")
                    .setPositiveButton("Открыть настройки", (d, w) -> a.openAccessSettings())
                    .setNegativeButton("Отмена", null)
                    .show();
            return;
        }
        String[] opts = {
                "Выбрать папку с модом или озвучкой",
                "Выбрать .zip архив с модом / озвучкой"
        };
        new dev.peanuts.ui.Sheet(a)
                .setTitle("Умная установка мода / озвучки")
                .setItems(opts, (d, w) -> {
                    d.dismiss();
                    if (w == 0) {
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                        i.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                                Uri.parse("content://com.android.externalstorage.documents/document/primary%3A"));
                        a.startActivityForResult(i, reqDir);
                    } else {
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                                .addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("application/zip")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        i.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                                Uri.parse("content://com.android.externalstorage.documents/document/primary%3A"));
                        a.startActivityForResult(i, reqZip);
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    static void onFolderPicked(MainActivity a, Uri tree) {
        String path = PathUtil.treeToPath(tree);
        if (path == null) {
            Toast.makeText(a, "Папка недоступна напрямую (/storage): переместите её во внутреннюю память.", Toast.LENGTH_LONG).show();
            return;
        }
        File dir = new File(path);
        inspectAndRoute(a, dir, false, dir.getName());
    }

    static void onZipPicked(MainActivity a, Uri doc) {
        String displayName = ModImporter.nameFromPickedDisplayName(docName(a, doc));
        AlertDialog progress = new dev.peanuts.ui.Sheet(a)
                .setTitle("Распаковка архива мода")
                .setMessage("Подготовка " + displayName + "…")
                .setCancelable(false)
                .show();
        new Thread(() -> {
            File staging = new File(a.getCacheDir(), "mod_stage_smart_" + System.nanoTime());
            staging.mkdirs();
            File tmpZip = null;
            try {
                String local = ModImportUi.localPath(a, doc);
                File zipFile;
                if (local != null && new File(local).isFile()) {
                    zipFile = new File(local);
                } else {
                    tmpZip = new File(a.getCacheDir(), "mod_import_smart_" + System.nanoTime() + ".zip");
                    try (InputStream in = a.getContentResolver().openInputStream(doc);
                         OutputStream out = new FileOutputStream(tmpZip)) {
                        if (in == null) throw new IOException("Не удалось открыть выбранный .zip");
                        byte[] buf = new byte[1 << 20];
                        int n;
                        long total = 0;
                        while ((n = in.read(buf)) > 0) {
                            out.write(buf, 0, n);
                            total += n;
                            if (total > (16L << 30)) throw new IOException("Архив слишком большой (> 16 ГБ)");
                        }
                    }
                    zipFile = tmpZip;
                }
                try (InputStream zin = new FileInputStream(zipFile)) {
                    ModImporter.extractZip(zin, staging, zipFile.length(), null);
                }
                if (tmpZip != null) tmpZip.delete();
                UI.post(() -> {
                    try { progress.dismiss(); } catch (Throwable ignored) {}
                    inspectAndRoute(a, staging, true, displayName);
                });
            } catch (Throwable t) {
                if (tmpZip != null) tmpZip.delete();
                deleteDir(staging);
                String err = t.getMessage() == null ? t.toString() : t.getMessage();
                UI.post(() -> {
                    try { progress.dismiss(); } catch (Throwable ignored) {}
                    if (!a.isFinishing() && !a.isDestroyed()) {
                        new dev.peanuts.ui.Sheet(a)
                                .setTitle("Ошибка архива")
                                .setMessage("Не удалось распаковать .zip: " + err)
                                .setPositiveButton("Закрыть", null)
                                .show();
                    }
                });
            }
        }, "galaxynx-smart-mod-zip").start();
    }

    private static void inspectAndRoute(MainActivity a, File staging, boolean deleteAfter, String displayName) {
        AlertDialog progress = new dev.peanuts.ui.Sheet(a)
                .setTitle("Умная установка мода")
                .setMessage("Поиск модов и определение подходящей игры…")
                .setCancelable(false)
                .show();

        new Thread(() -> {
            List<Game> installedGames = Game.load(a);
            Set<String> detectedIds = ModImporter.detectTitleIds(staging);
            Set<String> detectedProjs = ModImporter.detectUnrealProjects(staging);
            List<ModImporter.Candidate> allCandidates = ModImporter.discoverCandidates(staging, null);

            List<Game> matched = new ArrayList<>();
            Map<String, Game> byTid = new LinkedHashMap<>();
            for (Game g : installedGames) {
                if (g.titleId != null) byTid.put(g.titleId.toUpperCase(Locale.ROOT), g);
            }
            for (String tid : detectedIds) {
                Game g = byTid.get(tid.toUpperCase(Locale.ROOT));
                if (g != null && !matched.contains(g)) matched.add(g);
            }
            if (matched.isEmpty() && !detectedProjs.isEmpty()) {
                for (Game g : installedGames) {
                    if (matchesUnrealProject(g, detectedProjs) && !matched.contains(g)) matched.add(g);
                }
            }

            UI.post(() -> {
                try { progress.dismiss(); } catch (Throwable ignored) {}
                if (a.isFinishing() || a.isDestroyed()) {
                    if (deleteAfter) new Thread(() -> deleteDir(staging)).start();
                    return;
                }
                if (allCandidates.isEmpty()) {
                    if (deleteAfter) new Thread(() -> deleteDir(staging)).start();
                    new dev.peanuts.ui.Sheet(a)
                            .setTitle("Моды не найдены")
                            .setMessage("В выбранной папке/архиве не найдены файлы модов (romfs, exefs, nx2-flow, cheats или .pak/.bk2).")
                            .setPositiveButton("Закрыть", null)
                            .show();
                    return;
                }
                if (installedGames.isEmpty()) {
                    if (deleteAfter) new Thread(() -> deleteDir(staging)).start();
                    new dev.peanuts.ui.Sheet(a)
                            .setTitle("Нет добавленных игр")
                            .setMessage("Сначала добавьте игру в библиотеку, затем установите для неё мод.")
                            .setPositiveButton("Закрыть", null)
                            .show();
                    return;
                }

                if (matched.size() == 1) {
                    Game target = matched.get(0);
                    Toast.makeText(a, "Игра определена автоматически: " + target.name, Toast.LENGTH_SHORT).show();
                    launchInstallForGame(a, target, staging, deleteAfter, displayName);
                } else {
                    List<Game> choices = matched.size() > 1 ? matched : installedGames;
                    String[] labels = new String[choices.size()];
                    for (int i = 0; i < choices.size(); i++) {
                        Game g = choices.get(i);
                        labels[i] = g.name + " (" + g.titleId + ")";
                    }
                    String subtitle = matched.size() > 1
                            ? "Подходит для нескольких игр — выберите игру:"
                            : (detectedIds.isEmpty()
                            ? "Найдено вариантов модов: " + allCandidates.size() + ". Выберите игру:"
                            : "Мод для Title ID " + String.join(", ", detectedIds) + ". Выберите игру:");
                    boolean[] chosen = {false};
                    new dev.peanuts.ui.Sheet(a)
                            .setTitle(subtitle)
                            .setItems(labels, (d, which) -> {
                                chosen[0] = true;
                                launchInstallForGame(a, choices.get(which), staging, deleteAfter, displayName);
                            })
                            .setNegativeButton("Отмена", (d, w) -> {
                                chosen[0] = true;
                                if (deleteAfter) new Thread(() -> deleteDir(staging)).start();
                            })
                            .setOnCancelListener(d -> {
                                if (!chosen[0] && deleteAfter) new Thread(() -> deleteDir(staging)).start();
                            })
                            .show();
                }
            });
        }, "galaxynx-smart-mod-scan").start();
    }

    private static void launchInstallForGame(MainActivity a, Game g, File staging, boolean deleteAfter, String displayName) {
        File gameFile = g.gameDir != null && !g.gameDir.isEmpty() ? new File(g.gameDir) : null;
        File packDir = g.packDir != null && !g.packDir.isEmpty() ? new File(g.packDir) : null;
        File home = ModRuntime.home(a, g.titleId, gameFile, packDir != null ? packDir.getParentFile() : null);
        File modsRoot = ModRuntime.modsRoot(home);
        Map<String, String> builds = packDir != null ? dev.peanuts.build.ModdedBuild.buildIds(packDir) : null;

        AlertDialog[] progDlg = new AlertDialog[1];
        ModImportUi.ProgressUi progressUi = (doneBytes, totalBytes, label) -> {
            if (a.isFinishing() || a.isDestroyed()) return;
            String msg = label == null ? "Копирование…" : label;
            if (totalBytes > 0) {
                int pct = (int) Math.min(100, (doneBytes * 100L) / totalBytes);
                msg = msg + " (" + pct + "%)";
            }
            if (progDlg[0] == null) {
                progDlg[0] = new dev.peanuts.ui.Sheet(a)
                        .setTitle("Установка мода для " + g.name)
                        .setMessage(msg)
                        .setCancelable(false)
                        .show();
            } else {
                progDlg[0].setMessage(msg);
            }
        };

        ModImportUi.installPreparedStaging(a, staging, deleteAfter, modsRoot, g.titleId, displayName, builds, progressUi,
                (ok, message) -> {
                    if (progDlg[0] != null) {
                        try { progDlg[0].dismiss(); } catch (Throwable ignored) {}
                        progDlg[0] = null;
                    }
                    if (!a.isFinishing() && !a.isDestroyed()) {
                        new dev.peanuts.ui.Sheet(a)
                                .setTitle(ok ? "Мод установлен ✓" : "Установка не выполнена")
                                .setMessage(message)
                                .setPositiveButton("Готово", null)
                                .show();
                    }
                });
    }

    private static boolean matchesUnrealProject(Game g, Set<String> projs) {
        if (g == null) return false;
        for (String p : projs) {
            if ("Phoenix".equalsIgnoreCase(p)
                    && ((g.titleId != null && (g.titleId.equalsIgnoreCase("0100F7E00C70E000") || g.titleId.equalsIgnoreCase("04009570209F8000")))
                    || (g.name != null && g.name.toLowerCase(Locale.ROOT).contains("hogwarts")))) {
                return true;
            }
            if (g.name != null && g.name.toLowerCase(Locale.ROOT).contains(p.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static String docName(Activity a, Uri u) {
        try (android.database.Cursor c = a.getContentResolver().query(u, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
        } catch (Throwable ignored) {}
        String seg = u == null ? null : u.getLastPathSegment();
        return seg == null ? "Mod" : seg;
    }

    private static void deleteDir(File f) {
        if (f == null || !f.exists()) return;
        File[] list = f.listFiles();
        if (list != null) for (File c : list) deleteDir(c);
        f.delete();
    }
}
