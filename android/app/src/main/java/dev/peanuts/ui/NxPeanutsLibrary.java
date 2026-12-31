package dev.peanuts.ui;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import dev.peanuts.PeanutsPrefs;
import dev.peanuts.build.BuildListener;
import dev.peanuts.build.BuildPipeline;
import dev.peanuts.build.BuildQueue;
import dev.peanuts.build.BuildRequest;
import dev.peanuts.build.GameEnv;
import dev.peanuts.folders.FolderKind;
import dev.peanuts.folders.FolderKinds;
import dev.peanuts.folders.FolderList;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Public facade inside {@code dev.peanuts.ui} bridging GalaxyNX Ultra's UI ({@code dev.galaxynx.ui} /
 * {@code dev.nxnative.android.NxMainBridge}) directly to Peanuts' package-private {@link LibraryScanner},
 * {@link LibraryFolders}, {@link LibrarySettings}, {@link SetupPage}, {@link GameSheet}, and {@link BuildPipeline}.
 */
public final class NxPeanutsLibrary {
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final Object SCAN_LOCK = new Object();
    private static final Map<String, LibraryScanner.Title> CACHE = new ConcurrentHashMap<>();
    private static final Set<String> LISTED_PATHS = ConcurrentHashMap.newKeySet();
    private static volatile String lastScanFingerprint;
    private static volatile List<ScannedTitle> lastScanResult;
    private static volatile Runnable hostChanged;

    private NxPeanutsLibrary() {}

    /** Public DTO representing a game discovered in the user's Games / Updates / DLC folders. */
    public static final class ScannedTitle {
        public final String titleId;
        public final String name;
        public final String basePath;
        public final String launchPath;
        public final String packPath;
        public final String versionText;
        public final int updateCount;
        public final int dlcCount;
        public final String filesSummary;
        public final boolean ready;
        public final boolean supported;
        public final boolean needsImport;
        public final boolean untestedVersion;
        public final String supportedVersionsText;

        ScannedTitle(String titleId, String name, String basePath, String launchPath, String packPath,
                     String versionText, int updateCount, int dlcCount, String filesSummary,
                     boolean ready, boolean supported, boolean needsImport,
                     boolean untestedVersion, String supportedVersionsText) {
            this.titleId = titleId;
            this.name = name;
            this.basePath = basePath;
            this.launchPath = launchPath;
            this.packPath = packPath;
            this.versionText = versionText;
            this.updateCount = updateCount;
            this.dlcCount = dlcCount;
            this.filesSummary = filesSummary;
            this.ready = ready;
            this.supported = supported;
            this.needsImport = needsImport;
            this.untestedVersion = untestedVersion;
            this.supportedVersionsText = supportedVersionsText;
        }
    }

    /** Registers the active host UI callback fired whenever keys, firmware, folders, or scans update. */
    public static void setChangeListener(Runnable r) {
        hostChanged = r;
    }

    static void notifyHost() {
        invalidateScanCache();
        Runnable r = hostChanged;
        if (r != null) UI.post(r);
    }

    /** Clears the directory-fingerprint library scan cache so the next load rescans disk immediately. */
    public static void invalidateScanCache() {
        lastScanFingerprint = null;
        lastScanResult = null;
    }

    // ---- First-Run Setup State & Actions ----

    public static boolean setupNeeded(Activity a) {
        return SetupPage.needed(a);
    }

    public static void finishSetup(Activity a) {
        PeanutsPrefs.setupDone(a, true);
        PeanutsPrefs.setupClear(a);
        notifyHost();
    }

    public static boolean keysRejected() {
        return SetupPage.keysRejected;
    }

    public static String firmwareStateText() {
        String raw = LibrarySettings.firmwareState();
        if (raw == null || raw.isEmpty()) return "";
        if (raw.startsWith("Reading the firmware")) return "Чтение прошивки и извлечение шрифтов…";
        if (raw.startsWith("Copying the firmware zip")) return "Копирование архива прошивки…";
        if (raw.startsWith("Waiting for file access")) return "Ожидание доступа ко всем файлам…";
        if (raw.startsWith("Firmware not added: add your prod.keys")) return "Сначала выберите prod.keys, затем прошивка считается автоматически.";
        if (raw.startsWith("Firmware not added:")) return "Ошибка чтения прошивки: " + raw.substring("Firmware not added:".length()).trim();
        return raw;
    }

    public static boolean isFirmwareBusy() {
        String raw = LibrarySettings.firmwareState();
        return raw != null && (raw.startsWith("Reading the firmware") || raw.startsWith("Copying the firmware"));
    }

    public static List<String> gameDirs(Context c) {
        return PeanutsPrefs.gameDirs(c);
    }

    public static List<String> addonDirs(Context c) {
        return PeanutsPrefs.addonDirs(c);
    }

    public static List<String> buildDirs(Context c) {
        return PeanutsPrefs.buildDirs(c);
    }

    public static void pickGamesFolder(Activity a) {
        LibraryFolders.pick(a, FolderKinds.GAMES, false);
    }

    public static void pickAddonsFolder(Activity a) {
        LibraryFolders.pick(a, FolderKinds.ADDONS, false);
    }

    public static void pickBuildsFolder(Activity a) {
        LibraryFolders.pick(a, FolderKinds.BUILDS, false);
    }

    public static void pickKeys(Activity a) {
        LibrarySettings.pickKeys(a);
    }

    public static void pickFirmware(Activity a) {
        LibrarySettings.pickFirmwareSource(a);
    }

    public static void openAccessSettings(Activity a) {
        LibrarySettings.openAccessSettings(a);
    }

    /** Clean Russian folder manager sheet for Games, Updates/DLC, and Build folders. */
    public static void openFoldersSheet(Activity a) {
        List<String> gDirs = PeanutsPrefs.gameDirs(a);
        List<String> aDirs = PeanutsPrefs.addonDirs(a);
        List<String> bDirs = PeanutsPrefs.buildDirs(a);

        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        labels.add("＋ Добавить папку с играми (NSP / XCI / NSZ / NUP)");
        actions.add(() -> pickGamesFolder(a));

        labels.add("＋ Добавить папку обновлений и DLC");
        actions.add(() -> pickAddonsFolder(a));

        labels.add("＋ Добавить папку для сборок (паков)");
        actions.add(() -> pickBuildsFolder(a));

        for (String p : gDirs) {
            labels.add("🎮 Игры: " + p + "  (нажмите, чтобы убрать)");
            actions.add(() -> confirmRemoveFolder(a, FolderKinds.GAMES, "папку с играми", p));
        }
        for (String p : aDirs) {
            labels.add("🧩 Обновления/DLC: " + p + "  (нажмите, чтобы убрать)");
            actions.add(() -> confirmRemoveFolder(a, FolderKinds.ADDONS, "папку обновлений/DLC", p));
        }
        for (String p : bDirs) {
            labels.add("📦 Сборки: " + p + "  (нажмите, чтобы убрать)");
            actions.add(() -> confirmRemoveFolder(a, FolderKinds.BUILDS, "папку сборок", p));
        }

        new Sheet(a)
                .setTitle("Папки библиотеки")
                .setItems(labels.toArray(new String[0]), (d, w) -> {
                    d.dismiss();
                    if (w >= 0 && w < actions.size()) actions.get(w).run();
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    private static void confirmRemoveFolder(Activity a, FolderKind kind, String what, String path) {
        new Sheet(a)
                .setTitle("Убрать " + what + "?")
                .setMessage("Папка будет убрана из списка сканирования:\n" + path + "\n\nСами файлы на телефоне не удаляются.")
                .setPositiveButton("Убрать", (d, w) -> {
                    kind.save(a, FolderList.remove(kind.list(a), path));
                    notifyHost();
                    Toast.makeText(a, "Папка убрана из списка", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    // ---- Full Library Scan (Off Main Thread) ----

    /**
     * Scans all configured Games & Updates/DLC folders via {@link LibraryScanner}, registers any
     * already-built READY titles into upstream's Game list so Launch works, extracts missing icons
     * into {@code files/icons/<titleId>.png}, and returns all discovered titles. Uses a fast
     * directory-mtime + entry-count fingerprint to avoid redundant disk decryption on UI refreshes.
     */
    public static List<ScannedTitle> scanSync(Context c) {
        return scanSync(c, false);
    }

    public static List<ScannedTitle> scanSync(Context c, boolean force) {
        synchronized (SCAN_LOCK) {
            if (!force && lastScanResult != null && lastScanFingerprint != null) {
                String fp = scanFingerprint(c);
                if (fp.equals(lastScanFingerprint)) {
                    return new ArrayList<>(lastScanResult);
                }
            }
            List<ScannedTitle> res = scanLocked(c);
            lastScanFingerprint = scanFingerprint(c);
            lastScanResult = new ArrayList<>(res);
            return res;
        }
    }

    private static String scanFingerprint(Context c) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("k=").append(PeanutsPrefs.hasKeys(c)).append(';');
        sb.append("f=").append(PeanutsPrefs.hasFonts(c)).append(';');
        sb.append("u=").append(Upstream.games(c).size()).append(';');
        appendFilesFingerprint(sb, "r", PeanutsPrefs.roots(c));
        appendDirsFingerprint(sb, "b", PeanutsPrefs.buildDirs(c));
        return sb.toString();
    }

    private static void appendFilesFingerprint(StringBuilder sb, String tag, List<File> dirs) {
        sb.append(tag).append('=');
        if (dirs == null) return;
        for (File d : dirs) {
            if (d == null) continue;
            String[] names = d.isDirectory() ? d.list() : null;
            sb.append(d.getPath()).append(':').append(d.lastModified()).append(':').append(names == null ? -1 : names.length).append('|');
        }
    }

    private static void appendDirsFingerprint(StringBuilder sb, String tag, List<String> dirs) {
        sb.append(tag).append('=');
        if (dirs == null) return;
        for (String p : dirs) {
            File d = new File(p);
            String[] names = d.isDirectory() ? d.list() : null;
            sb.append(p).append(':').append(d.lastModified()).append(':').append(names == null ? -1 : names.length).append('|');
        }
    }

    private static List<ScannedTitle> scanLocked(Context c) {
        if (PeanutsPrefs.roots(c).isEmpty()) {
            CACHE.clear();
            return Collections.emptyList();
        }
        List<LibraryScanner.Title> titles;
        try {
            titles = new LibraryScanner(c).scan();
        } catch (Throwable t) {
            android.util.Log.w("galaxynx", "LibraryScanner.scan failed", t);
            return Collections.emptyList();
        }

        CACHE.clear();
        Map<String, String> roomNames = new LinkedHashMap<>();
        Map<String, String> roomPacks = new LinkedHashMap<>();
        for (LibraryScanner.Title t : titles) {
            String id = t.titleId.toUpperCase(Locale.ROOT);
            CACHE.put(id, t);
            roomNames.put(id, t.name.isEmpty() ? id : t.name);
            if (t.packDir != null) roomPacks.put(id, t.packDir.getPath());
        }
        dev.peanuts.local.ScannedGames.set(roomNames, roomPacks);

        // Register any already-built READY games found on disk into upstream's Game list
        List<Upstream.Entry> upstreamList = Upstream.games(c);
        File iconsDir = PeanutsPrefs.iconsDir(c);
        List<ScannedTitle> out = new ArrayList<>(titles.size());

        for (LibraryScanner.Title t : titles) {
            String id = t.titleId.toUpperCase(Locale.ROOT);
            if (t.status == LibraryScanner.Status.READY && t.launch != null && t.packDir != null) {
                if (!listedIn(upstreamList, t) && LISTED_PATHS.add(t.launch.getPath())) {
                    Upstream.addToList(c, t.launch, t.packDir, t.titleId, t.name);
                }
                GameEnv.ensureDefaults(c, t.titleId);
                GameEnv.ensureBuildId(c, t.titleId, t.launch);
            }

            // Extract icon if not yet cached on disk
            File iconFile = new File(iconsDir, t.titleId + ".png");
            if (!iconFile.isFile()) {
                try {
                    LibraryScanner.icon(c, t);
                } catch (Throwable ignored) {}
            } else {
                try {
                    LibraryScanner.keep(c, t);
                } catch (Throwable ignored) {}
            }

            String basePath = t.base != null && t.base.file != null ? t.base.file.getPath() : "";
            String launchPath = t.launch != null ? t.launch.getPath() : basePath;
            String packPath = t.packDir != null ? t.packDir.getPath() : "";
            String mappedVer = t.supportedBuilds.get(t.version());
            String ver = (mappedVer != null && !mappedVer.isEmpty()) ? mappedVer : t.versionText();
            boolean ready = t.status == LibraryScanner.Status.READY;
            boolean supported = t.status != LibraryScanner.Status.NO_PROFILE;
            boolean needsImport = t.base != null && t.base.needsImport();
            boolean untested = t.versionState == LibraryScanner.VersionState.UNSUPPORTED;

            StringBuilder summary = new StringBuilder();
            if (t.base != null && t.base.file != null) {
                summary.append(t.base.file.getName());
            }
            if (!t.updates.isEmpty()) {
                if (summary.length() > 0) summary.append(" / ");
                summary.append("Обновление ").append(ver.isEmpty() ? "(" + t.updates.size() + ")" : ver);
            }
            if (!t.dlcs.isEmpty()) {
                if (summary.length() > 0) summary.append(" / ");
                summary.append(t.dlcs.size()).append(" DLC");
            }

            out.add(new ScannedTitle(
                    id,
                    t.name == null || t.name.isEmpty() ? id : t.name,
                    basePath,
                    launchPath,
                    packPath,
                    ver,
                    t.updates.size(),
                    t.dlcs.size(),
                    summary.toString(),
                    ready,
                    supported,
                    needsImport,
                    untested,
                    supportedVersionsText(t)
            ));
        }
        return out;
    }

    private static boolean listedIn(List<Upstream.Entry> list, LibraryScanner.Title t) {
        if (t.launch == null) return false;
        String want = canon(t.launch.getPath());
        for (Upstream.Entry e : list) {
            if (e.titleId.equalsIgnoreCase(t.titleId) && canon(e.gameDir).equals(want)) return true;
        }
        return false;
    }

    private static String canon(String p) {
        try { return new File(p).getCanonicalPath(); } catch (Exception e) { return p; }
    }

    private static String supportedVersionsText(LibraryScanner.Title t) {
        if (t == null || t.supportedBuilds.isEmpty()) return "";
        List<String> parts = new ArrayList<>();
        for (Map.Entry<Long, String> e : t.supportedBuilds.entrySet()) {
            long v = e.getKey();
            String label = e.getValue() != null && !e.getValue().isEmpty()
                    ? e.getValue()
                    : ((v & 0xFFFF) == 0 ? "v" + (v >> 16) : "v" + v);
            if (v == t.recommendedVersion) label += " (рекомендуется)";
            parts.add(label);
        }
        return String.join(", ", parts);
    }

    public static boolean hasScannedTitle(String titleId) {
        return titleId != null && CACHE.containsKey(titleId.toUpperCase(Locale.ROOT));
    }

    // ---- Peanuts Build Pipeline Entry Point ----

    /**
     * Starts Peanuts' full {@link BuildPipeline} (decrypts .nsp/.xci/.nsz/.xcz with prod.keys,
     * merges updates + DLCs, builds game code + Adreno 750 shaders, writes ready pack).
     */
    public static void startBuild(Activity a, String titleId, boolean buildAnyway, Runnable onStarted) {
        if (titleId == null) return;
        LibraryScanner.Title t = CACHE.get(titleId.toUpperCase(Locale.ROOT));
        if (t == null) {
            Toast.makeText(a, "Сначала пересканируйте папки с играми", Toast.LENGTH_LONG).show();
            return;
        }
        if (t.status == LibraryScanner.Status.NO_PROFILE) {
            new Sheet(a)
                    .setTitle("Игра пока не поддерживается")
                    .setMessage("Для «" + t.name + "» (" + t.titleId + ") нет профиля в этой сборке.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        if (!Environment.isExternalStorageManager()) {
            new Sheet(a)
                    .setTitle("Нужен доступ ко всем файлам")
                    .setMessage("Чтобы прочитать файлы игры и собрать шейдеры, разрешите приложению доступ ко всем файлам.")
                    .setPositiveButton("Открыть настройки", (d, w) -> openAccessSettings(a))
                    .setNegativeButton("Отмена", null)
                    .show();
            return;
        }
        if (!PeanutsPrefs.hasKeys(a)) {
            new Sheet(a)
                    .setTitle("Нужны ключи (prod.keys)")
                    .setMessage("Для распаковки и сборки NSP / XCI / NSZ укажите ваш файл prod.keys.")
                    .setPositiveButton("Выбрать prod.keys", (d, w) -> pickKeys(a))
                    .setNegativeButton("Отмена", null)
                    .show();
            return;
        }
        if (!PeanutsPrefs.hasFonts(a)) {
            new Sheet(a)
                    .setTitle("Нужна прошивка (Firmware)")
                    .setMessage("Сначала укажите папку или .zip архив прошивки Switch, чтобы извлечь системные шрифты.")
                    .setPositiveButton("Выбрать прошивку", (d, w) -> pickFirmware(a))
                    .setNegativeButton("Отмена", null)
                    .show();
            return;
        }
        if (t.base == null || t.base.file == null) {
            Toast.makeText(a, "Базовый файл игры не найден", Toast.LENGTH_LONG).show();
            return;
        }
        if (t.versionState == LibraryScanner.VersionState.UNSUPPORTED && !buildAnyway) {
            String sup = supportedVersionsText(t);
            String msg = "Версия " + t.versionText() + " не тестировалась."
                    + (sup.isEmpty() ? "" : "\nПоддерживаемые версии: " + sup + ".")
                    + "\n\nСобрать всё равно? Первая сборка может занять больше времени.";
            new Sheet(a)
                    .setTitle("Собрать непроверенную версию?")
                    .setMessage(msg)
                    .setPositiveButton("Собрать всё равно", (d, w) -> startBuild(a, titleId, true, onStarted))
                    .setNegativeButton("Отмена", null)
                    .show();
            return;
        }

        GameSheet.State s = GameSheet.resumeState(a, t, null);
        s.buildAnyway = buildAnyway;

        BuildRequest r = new BuildRequest();
        r.titleId = s.titleId;
        r.name = s.name;
        r.base = s.base;
        r.update = s.update;
        r.plainNsp = s.plainNsp;
        r.dlcs = new ArrayList<>(s.dlcs);
        r.gameDir = PeanutsPrefs.homeFor(a, s.base);
        r.buildDestination = PeanutsPrefs.chosenBuildDir(a, s.titleId);
        r.companionPackage = null;
        r.take = s.take;
        r.replaceNup = s.replaceNup;
        r.deleteOldFirst = s.deleteOldFirst;

        if (r.gameDir == null) {
            Toast.makeText(a, "Сначала выберите папку с играми", Toast.LENGTH_LONG).show();
            return;
        }

        final int[] assignedId = {0};
        BuildListener listener = new BuildListener() {
            @Override public void progress(String step, int percent, String detail) {
                // NxBuildsScreen polls BuildPipeline.snapshot() every second while active
            }

            @Override public void done(boolean ok, String message, String code) {
                if (assignedId[0] == 0) {
                    UI.post(() -> {
                        if (!a.isFinishing() && !a.isDestroyed()) {
                            new Sheet(a)
                                    .setTitle("Сборка не запущена")
                                    .setMessage(message == null || message.isEmpty() ? "Не удалось запустить сборку." : message)
                                    .setPositiveButton("OK", null)
                                    .show();
                        }
                    });
                    return;
                }
                UI.post(() -> {
                    if (ok) {
                        Toast.makeText(a, s.name + " готова к запуску!", Toast.LENGTH_LONG).show();
                    }
                    notifyHost();
                });
            }
        };

        int id = BuildPipeline.start(a, r, buildAnyway, listener);
        assignedId[0] = id;
        if (id == 0) return;

        if (Build.VERSION.SDK_INT >= 33
                && a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            a.requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 71);
        }

        BuildQueue.Item qi = BuildPipeline.queued(s.titleId);
        if (BuildPipeline.running() != id && qi != null) {
            Toast.makeText(a, s.name + " добавлена в очередь сборки", Toast.LENGTH_LONG).show();
        }
        notifyHost();
        if (onStarted != null) onStarted.run();
    }

    /** Returns all detected files (base, updates, DLCs) for a scanned title so on-device Survey can inspect them. */
    public static List<File> filesForTitle(String titleId) {
        List<File> out = new ArrayList<>();
        if (titleId == null) return out;
        LibraryScanner.Title t = CACHE.get(titleId.toUpperCase(Locale.ROOT));
        if (t == null) return out;
        if (t.base != null && t.base.file != null) out.add(t.base.file);
        for (LibraryScanner.Source u : t.updates) if (u != null && u.file != null) out.add(u.file);
        for (LibraryScanner.Source d : t.dlcs) if (d != null && d.file != null) out.add(d.file);
        return out;
    }

    /** Shows detected Base / Update / DLC files for a scanned title and lets user import a pack, trigger Build, run Survey, or manage folders. */
    public static void openScannedDetails(Activity a, String titleId, Runnable onBuildStarted) {
        openScannedDetails(a, titleId, onBuildStarted, null, null);
    }

    public static void openScannedDetails(Activity a, String titleId, Runnable onBuildStarted, Runnable onImportPack) {
        openScannedDetails(a, titleId, onBuildStarted, onImportPack, null);
    }

    public static void openScannedDetails(Activity a, String titleId, Runnable onBuildStarted, Runnable onImportPack, Runnable onSurvey) {
        if (titleId == null) return;
        LibraryScanner.Title t = CACHE.get(titleId.toUpperCase(Locale.ROOT));
        if (t == null) return;

        StringBuilder sb = new StringBuilder();
        sb.append("Title ID: ").append(t.titleId);
        if (t.base != null && t.base.file != null) {
            sb.append("\n\nБазовая игра:\n").append(t.base.file.getName());
        }
        if (!t.updates.isEmpty()) {
            sb.append("\n\nОбновления (").append(t.updates.size()).append("):");
            for (LibraryScanner.Source u : t.updates) {
                sb.append("\n• ").append(u.file.getName());
            }
        }
        if (!t.dlcs.isEmpty()) {
            sb.append("\n\nDLC (").append(t.dlcs.size()).append("):");
            for (LibraryScanner.Source d : t.dlcs) {
                sb.append("\n• ").append(d.file.getName());
            }
        }
        String sup = supportedVersionsText(t);
        if (!sup.isEmpty()) {
            sb.append("\n\nПоддерживаемые версии: ").append(sup);
        }
        String dest = PeanutsPrefs.chosenBuildDir(a, t.titleId);
        sb.append("\n\nПапка сборки: ").append(dest != null ? dest : "По умолчанию");

        Sheet b = new Sheet(a);
        b.setTitle(t.name);
        b.setMessage(sb.toString());
        if (t.status == LibraryScanner.Status.BUILD) {
            b.setPositiveButton("Собрать игру", (d, w) -> startBuild(a, titleId, false, onBuildStarted));
        } else if (onSurvey != null && t.status == LibraryScanner.Status.NO_PROFILE) {
            b.setPositiveButton("Снять данные (Survey)", (d, w) -> onSurvey.run());
        } else {
            b.setPositiveButton("OK", null);
        }
        if (onImportPack != null && t.status != LibraryScanner.Status.NO_PROFILE) {
            b.setNeutralButton("Импорт пака (.zip)", (d, w) -> onImportPack.run());
        } else if (onSurvey != null && t.status != LibraryScanner.Status.NO_PROFILE) {
            b.setNeutralButton("Анализ (Survey)", (d, w) -> onSurvey.run());
        } else {
            b.setNeutralButton("Папки игр и DLC", (d, w) -> openFoldersSheet(a));
        }
        b.setNegativeButton("Закрыть", null);
        b.show();
    }
}
