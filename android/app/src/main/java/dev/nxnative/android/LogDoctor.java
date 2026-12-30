package dev.nxnative.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * On-device game log analyzer ("LogDoctor"), multi-driver FPS comparison, and Vulkan Switch 1/2 Driver Passport
 * for Samsung Galaxy S24 Ultra (Snapdragon 8 Gen 3 / Adreno 750).
 * Streams logs line-by-line with minimal heap usage so 30+ MB session logs analyze in ~1 second.
 */
final class LogDoctor {
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final Map<String, Stats> STATS_CACHE = new LinkedHashMap<String, Stats>(32, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Stats> eldest) { return size() > 32; }
    };

    private static final Pattern P_GAME_HEADER = Pattern.compile("host libnxhost\\.so;\\s*(.+?)\\s+([0-9A-Fa-f]{16})\\s+version\\s+(\\d+)");
    private static final Pattern P_FPS_LINE = Pattern.compile("\\[vk\\]\\s+fps:\\s+([0-9.]+)\\s+game frames");
    private static final Pattern P_PACE_LINE = Pattern.compile(
            "pace up to frame\\s+(\\d+)\\s+\\(([0-9.]+)\\s*s\\):.*?;\\s*([0-9.]+)\\s*fps;\\s*GPU busy p50/p90\\s+([0-9.]+)/([0-9.]+)\\s*ms");
    private static final Pattern P_THERMAL = Pattern.compile("thermal\\s+(?:status\\s+)?(\\d+)");
    private static final Pattern P_HEADROOM = Pattern.compile("headroom\\s+([0-9.]+)");
    private static final Pattern P_LONGFRAME = Pattern.compile(
            "\\[longframe\\]\\s+frame\\s+(\\d+)\\s+\\(([0-9.]+)\\s*s\\)\\s+whole frame\\s+([0-9.]+)\\s*ms");
    private static final Pattern P_GPU_MS = Pattern.compile("GPU\\s+([0-9.]+)\\s*ms");
    private static final Pattern P_CACHE_SAVE = Pattern.compile("cache save\\s+([0-9.]+)");
    private static final Pattern P_PREWARM_WAIT = Pattern.compile("waited for prewarm\\s+([0-9.]+)");
    private static final Pattern P_NEW_PIPE = Pattern.compile("new pipelines\\s+(\\d+).*?,\\s+([0-9.]+)\\s*ms in all");
    private static final Pattern P_WRITE_FAULTS = Pattern.compile("write faults\\s+(\\d+)");
    private static final Pattern P_GUEST_WAITS = Pattern.compile("guest waits\\s+([0-9.]+)");
    private static final Pattern P_FILE_READ = Pattern.compile("files:\\s+read\\s+[0-9.]+\\s+MB\\s+([0-9.]+)\\s*ms");
    private static final Pattern P_PIPE_TOOK = Pattern.compile("pipeline\\s+[0-9a-fA-F]+\\s+took\\s+(\\d+)\\s*ms");
    private static final Pattern P_PREWARM_COUNT = Pattern.compile("startup prewarm:\\s+preparing\\s+(\\d+)\\s+pipeline");

    private LogDoctor() {}

    static final class Stall {
        final double ms;
        final String label;
        final String cause;

        Stall(double ms, String label, String cause) {
            this.ms = ms;
            this.label = label;
            this.cause = cause;
        }
    }

    static final class Stats {
        File file;
        String titleId = "";
        String gameName = "";
        String version = "";
        String driver = "Adreno Stock";
        String vulkanApi = "";
        String settingsLine = "";
        String lsfg = "off";
        String fpsCap = "Авто";
        String tbufCopy = "";
        String thermalCap = "";
        String deviceLine = "";
        String meshLine = "";
        String memuLine = "";
        String clockFloorLine = "";
        boolean hasReadinessPass;
        int prewarmKeys;
        int maxFrame;
        double durationSec;
        final List<Double> fpsSamples = new ArrayList<>();
        final List<Double> gpuP50Samples = new ArrayList<>();
        final List<Double> gpuP90Samples = new ArrayList<>();
        int maxThermal = -1;
        double minHeadroom = 2.0;
        int thermalThrottleHits;
        int longFramesOver33;
        int longFramesOver100;
        int cacheSaveStalls;
        int psoStalls;
        int writeFaultSpikes;
        int redErrors;
        int deviceLost;
        int skippedDraws;
        final Set<String> redSamples = new LinkedHashSet<>();
        final List<Stall> topStalls = new ArrayList<>();

        double avgFps() {
            if (fpsSamples.isEmpty()) return 0;
            double s = 0;
            for (double v : fpsSamples) s += v;
            return s / fpsSamples.size();
        }

        double lowFps() {
            if (fpsSamples.isEmpty()) return 0;
            List<Double> copy = new ArrayList<>(fpsSamples);
            Collections.sort(copy);
            int idx = Math.max(0, (int) Math.floor(copy.size() * 0.05));
            return copy.get(idx);
        }

        double avgGpuP50() {
            if (gpuP50Samples.isEmpty()) return 0;
            double s = 0;
            for (double v : gpuP50Samples) s += v;
            return s / gpuP50Samples.size();
        }

        double maxStallMs() {
            return topStalls.isEmpty() ? 0 : topStalls.get(0).ms;
        }
    }

    static void analyzeLatest(Activity a, String titleIdOrNull) {
        if (a == null) return;
        File log = LogProvider.newest(a, titleIdOrNull);
        if (log == null || !log.isFile()) {
            new dev.peanuts.ui.Sheet(a)
                    .setTitle("Диагностика лога (LogDoctor)")
                    .setMessage(titleIdOrNull == null
                            ? "Пока нет сохранённых логов запусков игр.\nЗапустите любую игру, поиграйте немного и выйдите — после этого LogDoctor сможет разобрать FPS, фризы и ошибки."
                            : "Для этой игры пока нет лога запуска.\nЗапустите игру хотя бы один раз, затем откройте диагностику снова.")
                    .setPositiveButton("Понятно", null)
                    .show();
            return;
        }
        analyzeFile(a, log, titleIdOrNull);
    }

    private static void analyzeFile(Activity a, File log, String titleIdOrNull) {
        AlertDialog progress = new dev.peanuts.ui.Sheet(a)
                .setTitle("LogDoctor")
                .setMessage("Анализ " + log.getName() + "…")
                .setCancelable(false)
                .show();

        new Thread(() -> {
            Stats st = null;
            String err = null;
            File digestFile = null;
            String report = "";
            try {
                st = parseLogCached(log);
                String exitNote = st.maxFrame == 0 ? readLastExitSummary(a) : "";
                report = formatSingleReport(st, exitNote);
                String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
                String idTag = st.titleId.isEmpty() ? "session" : st.titleId;
                digestFile = new File(LogProvider.dir(a), "doctor-" + idTag + "-" + ts + LogProvider.DIGEST);
                Files.write(digestFile.toPath(), report.getBytes(StandardCharsets.UTF_8));
                LogProvider.pruneReports(a, 25);
            } catch (Throwable t) {
                err = t.getMessage() == null ? t.toString() : t.getMessage();
            }
            final String finalErr = err;
            final String finalReport = report;
            final File saved = digestFile;
            UI.post(() -> {
                try { progress.dismiss(); } catch (Throwable ignored) {}
                if (a.isFinishing() || a.isDestroyed()) return;
                if (finalErr != null) {
                    new dev.peanuts.ui.Sheet(a)
                            .setTitle("Ошибка анализа лога")
                            .setMessage(finalErr)
                            .setPositiveButton("Закрыть", null)
                            .show();
                    return;
                }
                dev.peanuts.ui.Sheet dlg = new dev.peanuts.ui.Sheet(a)
                        .setTitle("Диагностика запуска (LogDoctor)")
                        .setMessage(finalReport)
                        .setNegativeButton("Другой лог…", (d, w) -> pickAnotherLog(a, titleIdOrNull))
                        .setNeutralButton("Скопировать", (d, w) -> copyText(a, "GalaxyNX LogDoctor", finalReport));
                if (saved != null && saved.isFile()) {
                    dlg.setPositiveButton("Поделиться сводкой", (d, w) -> shareDigest(a, saved));
                }
                dlg.show();
            });
        }, "galaxynx-log-doctor").start();
    }

    private static void pickAnotherLog(Activity a, String titleIdOrNull) {
        File[] raw = LogProvider.dir(a).listFiles((d, n) -> n.endsWith(".log")
                && (titleIdOrNull == null || n.startsWith(titleIdOrNull + "-")));
        if (raw == null || raw.length == 0) {
            Toast.makeText(a, "Других логов нет", Toast.LENGTH_SHORT).show();
            return;
        }
        Arrays.sort(raw, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
        int n = Math.min(raw.length, 10);
        File[] list = Arrays.copyOf(raw, n);
        String[] labels = new String[n];
        SimpleDateFormat fmt = new SimpleDateFormat("dd.MM HH:mm", Locale.ROOT);
        for (int i = 0; i < n; i++) {
            File f = list[i];
            String mb = String.format(Locale.ROOT, "%.1f МБ", Math.max(0.1, f.length() / 1e6));
            labels[i] = fmt.format(new Date(f.lastModified())) + " · " + f.getName() + " (" + mb + ")";
        }
        new dev.peanuts.ui.Sheet(a)
                .setTitle("Выберите лог запуска")
                .setItems(labels, (d, which) -> analyzeFile(a, list[which], titleIdOrNull))
                .setNegativeButton("Закрыть", null)
                .show();
    }

    private static String readLastExitSummary(Context c) {
        try {
            File rec = ExitWatch.record(c);
            if (rec == null || !rec.isFile()) return "";
            String raw = new String(Files.readAllBytes(rec.toPath()), StandardCharsets.UTF_8).trim();
            if (raw.isEmpty()) return "";
            return raw.replace('\n', ' ');
        } catch (Throwable ignored) {
            return "";
        }
    }

    static void compareDrivers(Activity a, String titleIdOrNull) {
        if (a == null) return;
        File[] raw = LogProvider.dir(a).listFiles((d, n) -> n.endsWith(".log")
                && (titleIdOrNull == null || n.startsWith(titleIdOrNull + "-")));
        if (raw == null || raw.length == 0) {
            new dev.peanuts.ui.Sheet(a)
                    .setTitle("Сравнение драйверов")
                    .setMessage("Пока нет логов запусков для сравнения.\nПоиграйте на 2–3 разных драйверах (например, Turnip и 886.6), и здесь появится таблица FPS, 1% low и фризов.")
                    .setPositiveButton("Понятно", null)
                    .show();
            return;
        }
        Arrays.sort(raw, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
        int limit = Math.min(raw.length, 20);
        File[] files = Arrays.copyOf(raw, limit);

        AlertDialog progress = new dev.peanuts.ui.Sheet(a)
                .setTitle("Сравнение драйверов")
                .setMessage("Сбор статистики из " + limit + " последних логов…")
                .setCancelable(false)
                .show();

        new Thread(() -> {
            Map<String, DriverAgg> aggMap = new LinkedHashMap<>();
            int analyzed = 0;
            for (File f : files) {
                try {
                    Stats s = parseLogCached(f);
                    if (s.fpsSamples.isEmpty() && s.maxFrame == 0) continue;
                    analyzed++;
                    String gName = s.gameName.isEmpty() ? (s.titleId.isEmpty() ? f.getName() : s.titleId) : s.gameName;
                    String key = titleIdOrNull != null ? s.driver : (gName + " · " + s.driver);
                    DriverAgg ag = aggMap.computeIfAbsent(key, k -> new DriverAgg(gName, s.driver));
                    ag.add(s);
                } catch (Throwable ignored) {}
            }
            List<DriverAgg> ranked = new ArrayList<>(aggMap.values());
            ranked.sort((x, y) -> {
                int c = Double.compare(y.avgFps(), x.avgFps());
                return c != 0 ? c : Integer.compare(x.totalRed, y.totalRed);
            });
            StringBuilder out = new StringBuilder();
            if (ranked.isEmpty()) {
                out.append("В последних ").append(limit).append(" логах ещё нет данных о кадрах (возможно, игры закрывались до входа в меню).");
            } else {
                out.append("Проанализировано запусков: ").append(analyzed).append('\n');
                if (titleIdOrNull != null) out.append("Игра: ").append(ranked.get(0).game).append('\n');
                out.append('\n');
                int rank = 1;
                for (DriverAgg ag : ranked) {
                    out.append(rank == 1 ? "★ " : (rank + ". "))
                            .append(ag.driver);
                    if (titleIdOrNull == null) out.append(" [").append(ag.game).append(']');
                    out.append('\n');
                    out.append(String.format(Locale.ROOT,
                            "   FPS: %.1f ср. / %.1f просадки (5%%) · GPU: %.1f мс\n",
                            ag.avgFps(), ag.avgLowFps(), ag.avgGpu()));
                    out.append(String.format(Locale.ROOT,
                            "   Запусков: %d · Макс. фриз: %.0f мс · Ошибок [RED]: %d\n\n",
                            ag.runs, ag.worstStallMs, ag.totalRed));
                    rank++;
                }
                if (ranked.size() >= 2) {
                    DriverAgg best = ranked.get(0);
                    out.append("Рекомендация: лучший результат показал «").append(best.driver)
                            .append("» (").append(String.format(Locale.ROOT, "%.1f FPS", best.avgFps())).append(").");
                }
            }
            final String text = out.toString().trim();
            File saved = null;
            if (!ranked.isEmpty()) {
                try {
                    String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
                    saved = new File(LogProvider.dir(a), "driver-compare-" + ts + LogProvider.DIGEST);
                    Files.write(saved.toPath(), text.getBytes(StandardCharsets.UTF_8));
                    LogProvider.pruneReports(a, 25);
                } catch (Throwable ignored) {}
            }
            final File savedFile = saved;
            UI.post(() -> {
                try { progress.dismiss(); } catch (Throwable ignored) {}
                if (a.isFinishing() || a.isDestroyed()) return;
                dev.peanuts.ui.Sheet dlg = new dev.peanuts.ui.Sheet(a)
                        .setTitle("Сравнение драйверов по логам")
                        .setMessage(text)
                        .setNegativeButton("Закрыть", null)
                        .setNeutralButton("Скопировать", (d, w) -> copyText(a, "GalaxyNX Drivers", text));
                if (savedFile != null && savedFile.isFile()) {
                    dlg.setPositiveButton("Поделиться", (d, w) -> shareDigest(a, savedFile));
                }
                dlg.show();
            });
        }, "galaxynx-driver-cmp").start();
    }

    static void showDriverPassport(Activity a, Runnable openReadiness) {
        if (a == null) return;
        GpuDriver.Info active = GpuDriver.selected(a);
        String activeName = active == null ? "Системный Qualcomm Adreno (Stock)" : active.name;
        String activeId = active == null ? "System" : active.dir.getName();

        new Thread(() -> {
            Stats matching = findNewestLogForDriver(a, active == null ? null : active.dir.getName());
            StringBuilder sb = new StringBuilder();
            sb.append("Активный драйвер: ").append(activeName).append('\n');
            if (active != null) {
                if (active.version != null && !active.version.isEmpty())
                    sb.append("Версия: ").append(active.version).append('\n');
                if (active.vendor != null && !active.vendor.isEmpty())
                    sb.append("Автор: ").append(active.vendor).append('\n');
                if (active.description != null && !active.description.isEmpty())
                    sb.append("Описание: ").append(active.description).append('\n');
            } else {
                sb.append("Тип: встроенный драйвер Samsung / Qualcomm Adreno 750\n");
            }
            sb.append('\n');

            if (matching != null) {
                sb.append("Паспорт Vulkan (из последнего лога ").append(matching.file.getName()).append("):\n");
                if (!matching.vulkanApi.isEmpty()) sb.append("• Vulkan API: ").append(matching.vulkanApi).append('\n');
                if (!matching.deviceLine.isEmpty()) {
                    sb.append("• Placed Memory Maps: ").append(matching.deviceLine.contains("placed maps yes") ? "ДА ✓" : "НЕТ ✗").append('\n');
                    sb.append("• Buffer Device Address: ").append(matching.deviceLine.contains("buffer device address yes") ? "ДА ✓" : "НЕТ ✗").append('\n');
                    sb.append("• Update-After-Bind: ").append(matching.deviceLine.contains("update-after-bind yes") ? "ДА ✓" : "НЕТ ✗").append('\n');
                }
                boolean hasHwMesh = !matching.meshLine.isEmpty() && !matching.meshLine.contains("not on this device");
                boolean hasMemu = !matching.memuLine.isEmpty() && matching.memuLine.contains("vka_memu");
                sb.append("• Switch 1 (NVN / Maxwell): ").append(matching.hasReadinessPass ? "Готов ✓" : "Проверьте Readiness").append('\n');
                sb.append("• Switch 2 Mesh Shaders: ");
                if (hasHwMesh) sb.append("Аппаратные VK_EXT_mesh_shader ✓\n");
                else if (hasMemu) sb.append("Эмуляция через Compute (vka_memu) ✓\n");
                else sb.append("Не проверено (запустите Readiness)\n");
                if (!matching.clockFloorLine.isEmpty()) {
                    boolean qcomFloor = !matching.clockFloorLine.contains("not on this device");
                    sb.append("• Qualcomm GPU Clock Floor: ").append(qcomFloor ? "Активен ✓" : "Нет (нормально для Turnip)").append('\n');
                }
                if (!matching.fpsSamples.isEmpty()) {
                    sb.append(String.format(Locale.ROOT, "\nПоследняя сессия: %.1f FPS ср. · GPU %.1f мс · Ошибок [RED]: %d",
                            matching.avgFps(), matching.avgGpuP50(), matching.redErrors));
                }
            } else {
                sb.append("Для драйвера «").append(activeId).append("» ещё нет свежего лога запуска.\n")
                        .append("Нажмите «Живая проверка (Readiness)» ниже, чтобы прямо сейчас опросить все расширения Vulkan 1.3/1.4 этого драйвера на Adreno 750.");
            }
            final String text = sb.toString();
            UI.post(() -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                dev.peanuts.ui.Sheet dlg = new dev.peanuts.ui.Sheet(a)
                        .setTitle("Паспорт драйвера Vulkan")
                        .setMessage(text)
                        .setNegativeButton("Закрыть", null)
                        .setNeutralButton("Скопировать", (d, w) -> copyText(a, "Vulkan Passport", text));
                if (openReadiness != null) {
                    dlg.setPositiveButton("Живая проверка (Readiness)", (d, w) -> openReadiness.run());
                }
                dlg.show();
            });
        }, "galaxynx-driver-passport").start();
    }

    private static Stats findNewestLogForDriver(Context c, String driverFolderOrNull) {
        File[] logs = LogProvider.dir(c).listFiles((d, n) -> n.endsWith(".log"));
        if (logs == null || logs.length == 0) return null;
        Arrays.sort(logs, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
        int checked = 0;
        for (File f : logs) {
            if (++checked > 15) break;
            try {
                Stats s = parseLogCached(f);
                String dl = s.driver.toLowerCase(Locale.ROOT);
                String sl = s.settingsLine.toLowerCase(Locale.ROOT);
                if (driverFolderOrNull == null) {
                    if (dl.contains("stock") || dl.contains("qualcomm") || dl.contains("system")
                            || sl.contains("gpu driver system")) {
                        return s;
                    }
                } else {
                    String want = driverFolderOrNull.toLowerCase(Locale.ROOT);
                    if (dl.contains(want) || sl.contains(want)) {
                        return s;
                    }
                }
            } catch (Throwable ignored) {}
        }
        return null;   // Never misreport another driver's Vulkan passport as the active driver's
    }

    static Stats parseLogCached(File log) throws IOException {
        String key = log.getAbsolutePath() + "|" + log.length() + "|" + log.lastModified();
        synchronized (STATS_CACHE) {
            Stats cached = STATS_CACHE.get(key);
            if (cached != null) return cached;
        }
        Stats fresh = parseLog(log);
        synchronized (STATS_CACHE) {
            STATS_CACHE.put(key, fresh);
        }
        return fresh;
    }

    static Stats parseLog(File log) throws IOException {
        Stats s = new Stats();
        s.file = log;
        // Extract title ID fallback from file name (<16 hex>-YYYYMMDD-HHMMSS.log)
        String fn = log.getName();
        if (fn.length() >= 17 && fn.charAt(16) == '-') {
            String maybeId = fn.substring(0, 16);
            if (maybeId.matches("[0-9A-Fa-f]{16}")) s.titleId = maybeId.toUpperCase(Locale.ROOT);
        }

        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(log), StandardCharsets.UTF_8), 65536)) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.length() < 10) continue;
                // Fast pre-filter skips >80% of noisy guest log lines without invoking regex engines
                boolean isNx = line.startsWith("[nxlaunch]");
                boolean isDm = !isNx && line.startsWith("[dm]");
                if (!isNx && !isDm && !line.contains("[RED]") && !line.contains("VK_ERROR_DEVICE_LOST")) continue;
                if (isNx && line.contains("host libnxhost.so;")) {
                    Matcher m = P_GAME_HEADER.matcher(line);
                    if (m.find()) {
                        s.gameName = m.group(1).trim();
                        s.titleId = m.group(2).toUpperCase(Locale.ROOT);
                        s.version = m.group(3);
                    }
                } else if (line.contains("[nxlaunch] GPU driver:")) {
                    int idx = line.indexOf("GPU driver:");
                    String rest = line.substring(idx + "GPU driver:".length()).trim();
                    int par = rest.indexOf(" (/");
                    if (par > 0) rest = rest.substring(0, par).trim();
                    s.driver = rest;
                    int vkIdx = rest.indexOf("Vulkan ");
                    if (vkIdx >= 0) {
                        int end = rest.indexOf(')', vkIdx);
                        s.vulkanApi = end > vkIdx ? rest.substring(vkIdx, end) : rest.substring(vkIdx);
                    }
                } else if (line.contains("[nxlaunch] settings:")) {
                    s.settingsLine = line.substring(line.indexOf("settings:") + 9).trim();
                } else if (line.contains("env DM_LSFG=")) {
                    s.lsfg = line.endsWith("=1") ? "on" : "off";
                } else if (line.contains("env DM_FPS_LIMIT=")) {
                    s.fpsCap = line.substring(line.indexOf("DM_FPS_LIMIT=") + 13).trim();
                } else if (line.contains("env DM_VK_TBUF_COPY=")) {
                    s.tbufCopy = line.substring(line.indexOf("DM_VK_TBUF_COPY=") + 16).trim();
                } else if (line.contains("env DM_THERMAL_CAP=")) {
                    s.thermalCap = line.substring(line.indexOf("DM_THERMAL_CAP=") + 15).trim();
                } else if (line.contains("[readiness]") && line.contains("PASS")) {
                    s.hasReadinessPass = true;
                } else if (line.contains("[vk] device ") && line.contains("placed maps")) {
                    s.deviceLine = line;
                    int vkIdx = line.indexOf("Vulkan ");
                    if (vkIdx >= 0 && s.vulkanApi.isEmpty()) {
                        int comma = line.indexOf(',', vkIdx);
                        s.vulkanApi = comma > vkIdx ? line.substring(vkIdx, comma) : line.substring(vkIdx);
                    }
                } else if (line.contains("[vk] mesh shading")) {
                    s.meshLine = line;
                } else if (line.contains("[vk] mesh draws through compute")) {
                    s.memuLine = line;
                } else if (line.contains("[vk] GPU clock floor")) {
                    s.clockFloorLine = line;
                } else if (line.contains("startup prewarm:")) {
                    Matcher m = P_PREWARM_COUNT.matcher(line);
                    if (m.find()) s.prewarmKeys = parseIntSafe(m.group(1));
                } else if (line.contains("[vk] fps:")) {
                    Matcher m = P_FPS_LINE.matcher(line);
                    if (m.find()) {
                        double fps = parseDoubleSafe(m.group(1));
                        if (fps > 0.5 && fps < 300) s.fpsSamples.add(fps);
                    }
                } else if (line.contains("[vk] pace up to frame")) {
                    Matcher m = P_PACE_LINE.matcher(line);
                    if (m.find()) {
                        int f = parseIntSafe(m.group(1));
                        if (f > s.maxFrame) s.maxFrame = f;
                        double fps = parseDoubleSafe(m.group(3));
                        double p50 = parseDoubleSafe(m.group(4));
                        double p90 = parseDoubleSafe(m.group(5));
                        if (fps > 0.5 && fps < 300) s.fpsSamples.add(fps);
                        if (p50 > 0) s.gpuP50Samples.add(p50);
                        if (p90 > 0) s.gpuP90Samples.add(p90);
                    }
                    parseThermal(line, s);
                } else if (line.contains("[overlay] throttle")) {
                    parseThermal(line, s);
                } else if (line.contains("[longframe]")) {
                    parseLongframe(line, s);
                } else if (line.contains("pipeline ") && line.contains(" took ") && !line.contains("(prewarm)")) {
                    Matcher m = P_PIPE_TOOK.matcher(line);
                    if (m.find()) {
                        double ms = parseDoubleSafe(m.group(1));
                        if (ms >= 35.0) {
                            s.psoStalls++;
                            recordStall(s, new Stall(ms, "Компиляция шейдера", "PSO compile"));
                        }
                    }
                }

                if (line.contains("[RED]")) {
                    s.redErrors++;
                    if (s.redSamples.size() < 3) {
                        int idx = line.indexOf("[RED]");
                        String msg = line.substring(idx).trim();
                        if (msg.length() > 140) msg = msg.substring(0, 140) + "…";
                        s.redSamples.add(msg);
                    }
                }
                if (line.contains("VK_ERROR_DEVICE_LOST")) s.deviceLost++;
                if (line.contains("skipped draws") && !line.contains("skipped draws 0")) s.skippedDraws++;
            }
        }
        return s;
    }

    private static void parseThermal(String line, Stats s) {
        Matcher tm = P_THERMAL.matcher(line);
        if (tm.find()) {
            int t = parseIntSafe(tm.group(1));
            if (t > s.maxThermal) s.maxThermal = t;
            if (t >= 3) s.thermalThrottleHits++;
        }
        Matcher hm = P_HEADROOM.matcher(line);
        if (hm.find()) {
            double hr = parseDoubleSafe(hm.group(1));
            if (hr > 0 && hr < s.minHeadroom) s.minHeadroom = hr;
        }
    }

    private static void parseLongframe(String line, Stats s) {
        Matcher m = P_LONGFRAME.matcher(line);
        if (!m.find()) return;
        int frame = parseIntSafe(m.group(1));
        double sec = parseDoubleSafe(m.group(2));
        double wholeMs = parseDoubleSafe(m.group(3));
        if (frame > s.maxFrame) s.maxFrame = frame;
        if (sec > s.durationSec) s.durationSec = sec;
        if (wholeMs >= 33.5) s.longFramesOver33++;
        if (wholeMs >= 100.0) s.longFramesOver100++;

        double gpuMs = extractDouble(P_GPU_MS, line);
        double cacheMs = extractDouble(P_CACHE_SAVE, line);
        double prewarmMs = extractDouble(P_PREWARM_WAIT, line);
        double guestMs = extractDouble(P_GUEST_WAITS, line);
        double fileMs = extractDouble(P_FILE_READ, line);
        int writeFaults = extractInt(P_WRITE_FAULTS, line);
        int newPipes = 0;
        double pipeMs = 0;
        Matcher pm = P_NEW_PIPE.matcher(line);
        if (pm.find()) {
            newPipes = parseIntSafe(pm.group(1));
            pipeMs = parseDoubleSafe(pm.group(2));
        }

        if (cacheMs >= 5.0) s.cacheSaveStalls++;
        if (pipeMs >= 10.0 || prewarmMs >= 10.0) s.psoStalls++;
        if (writeFaults >= 200) s.writeFaultSpikes++;

        if (wholeMs >= 45.0) {
            String cause;
            if (cacheMs >= 10.0) cause = String.format(Locale.ROOT, "сохранение кэша шейдеров (%.1f мс)", cacheMs);
            else if (pipeMs >= 10.0 || newPipes > 0) cause = String.format(Locale.ROOT, "компиляция %d шейдеров (%.1f мс)", newPipes, pipeMs);
            else if (prewarmMs >= 10.0) cause = String.format(Locale.ROOT, "ожидание prewarm (%.1f мс)", prewarmMs);
            else if (fileMs >= 10.0) cause = String.format(Locale.ROOT, "чтение RomFS (%.1f мс)", fileMs);
            else if (writeFaults >= 200) cause = "write-fault памяти (" + writeFaults + " раз)";
            else if (gpuMs >= wholeMs * 0.65) cause = String.format(Locale.ROOT, "упор в GPU Adreno 750 (%.1f мс)", gpuMs);
            else if (guestMs >= wholeMs * 0.55) cause = String.format(Locale.ROOT, "ожидание CPU/потока игры (%.1f мс)", guestMs);
            else cause = String.format(Locale.ROOT, "GPU %.1f мс", gpuMs);
            recordStall(s, new Stall(wholeMs, "Кадр #" + frame + " (" + formatSec(sec) + ")", cause));
        }
    }

    private static void recordStall(Stats s, Stall st) {
        s.topStalls.add(st);
        s.topStalls.sort((a, b) -> Double.compare(b.ms, a.ms));
        if (s.topStalls.size() > 5) s.topStalls.remove(s.topStalls.size() - 1);
    }

    private static String formatSingleReport(Stats s, String exitNote) {
        StringBuilder r = new StringBuilder();
        String title = s.gameName.isEmpty() ? (s.titleId.isEmpty() ? s.file.getName() : s.titleId) : s.gameName;
        r.append("Игра: ").append(title);
        if (!s.titleId.isEmpty()) r.append(" (").append(s.titleId).append(')');
        r.append('\n');
        r.append("Драйвер: ").append(s.driver).append('\n');
        r.append("Длительность: ").append(formatSec(s.durationSec))
                .append(" · Кадров: ").append(s.maxFrame)
                .append(" · LSFG: ").append(s.lsfg).append('\n');
        if (s.maxFrame == 0 && exitNote != null && !exitNote.isEmpty()) {
            r.append("Завершение до 1-го кадра: ").append(exitNote).append('\n');
        }

        if (!s.fpsSamples.isEmpty()) {
            r.append(String.format(Locale.ROOT, "\nПроизводительность:\n• Средний FPS: %.1f (просадки 5%%: %.1f)\n",
                    s.avgFps(), s.lowFps()));
            if (!s.gpuP50Samples.isEmpty()) {
                double p90 = 0;
                for (double v : s.gpuP90Samples) p90 += v;
                p90 /= s.gpuP90Samples.size();
                r.append(String.format(Locale.ROOT, "• Нагрузка GPU: %.1f мс (p50) / %.1f мс (p90)\n",
                        s.avgGpuP50(), p90));
            }
            r.append("• Долгие кадры: >33мс — ").append(s.longFramesOver33)
                    .append(", >100мс — ").append(s.longFramesOver100).append('\n');
        }
        if (s.maxThermal >= 0) {
            r.append("• Нагрев Samsung: макс. thermal ").append(s.maxThermal);
            if (s.minHeadroom <= 1.0) {
                r.append(String.format(Locale.ROOT, " (мин. запас %.0f%%)", s.minHeadroom * 100.0));
            }
            r.append('\n');
        }
        r.append("• Ошибки [RED]: ").append(s.redErrors);
        if (s.deviceLost > 0) r.append(" (GPU Device Lost: ").append(s.deviceLost).append(')');
        r.append('\n');

        if (!s.topStalls.isEmpty()) {
            r.append("\nТоп фризов (stalls):\n");
            for (Stall st : s.topStalls) {
                r.append(String.format(Locale.ROOT, "• %.0f мс — %s: %s\n", st.ms, st.label, st.cause));
            }
        }

        if (!s.redSamples.isEmpty()) {
            r.append("\nПримеры ошибок:\n");
            for (String rs : s.redSamples) r.append("• ").append(rs).append('\n');
        }

        // Actionable S24 Ultra recommendations
        List<String> tips = new ArrayList<>();
        if (s.deviceLost > 0) {
            tips.add("Произошёл сброс GPU (VK_ERROR_DEVICE_LOST): попробуйте другой драйвер (Turnip или 886.6) или снизьте масштаб рендеринга.");
        }
        if (s.thermalThrottleHits > 0) {
            tips.add("Телефон достигал Samsung thermal ≥ 3 (возможен троттлинг). Используйте внешний кулер или проверьте пресет «Без троттл-капа» (DM_THERMAL_CAP=0) в Эксперте.");
        }
        if (s.writeFaultSpikes > 0) {
            tips.add("Замечены всплески write-fault памяти: убедитесь, что отключён «No Tbuf Copy» и активна адаптивная защита DM_VK_REUP_SAME_RETIRE=1 (по умолчанию).");
        }
        if (s.cacheSaveStalls > 0) {
            tips.add("Были задержки сохранения кэша шейдеров (cache save) — на новой сборке порог уже снижен до 12 МБ.");
        }
        if (s.avgGpuP50() > 26.0 && s.avgFps() < 28.0) {
            tips.add("GPU Adreno 750 загружен выше 26 мс/кадр: попробуйте режим Handheld или масштаб 0.75x + SGSR/FSR.");
        }
        if (tips.isEmpty() && s.redErrors == 0) {
            tips.add("Критичных проблем не найдено — сессия прошла чисто!");
        }
        r.append("\nСоветы для S24 Ultra:\n");
        for (String tip : tips) r.append("• ").append(tip).append('\n');
        return r.toString().trim();
    }

    private static final class DriverAgg {
        final String game;
        final String driver;
        int runs;
        double sumAvgFps, sumLowFps, sumGpu, worstStallMs;
        int gpuRuns;
        int totalRed;

        DriverAgg(String game, String driver) {
            this.game = game;
            this.driver = driver;
        }

        void add(Stats s) {
            runs++;
            sumAvgFps += s.avgFps();
            sumLowFps += s.lowFps();
            double g = s.avgGpuP50();
            if (g > 0) { sumGpu += g; gpuRuns++; }
            if (s.maxStallMs() > worstStallMs) worstStallMs = s.maxStallMs();
            totalRed += s.redErrors;
        }

        double avgFps() { return runs == 0 ? 0 : sumAvgFps / runs; }
        double avgLowFps() { return runs == 0 ? 0 : sumLowFps / runs; }
        double avgGpu() { return gpuRuns == 0 ? 0 : sumGpu / gpuRuns; }
    }

    private static void shareDigest(Activity a, File digestFile) {
        try {
            Uri uri = LogProvider.uri(digestFile);
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_SUBJECT, "GalaxyNX Ultra LogDoctor: " + digestFile.getName())
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            send.setClipData(ClipData.newRawUri(digestFile.getName(), uri));
            a.startActivity(Intent.createChooser(send, "Отправить диагностику"));
        } catch (Throwable t) {
            Toast.makeText(a, "Не удалось отправить: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private static void copyText(Activity a, String label, String text) {
        ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            Toast.makeText(a, "Скопировано в буфер", Toast.LENGTH_SHORT).show();
        }
    }

    private static String formatSec(double sec) {
        int total = (int) Math.max(0, Math.round(sec));
        int m = total / 60;
        int s = total % 60;
        return m > 0 ? String.format(Locale.ROOT, "%dм %02dс", m, s) : (s + "с");
    }

    private static double extractDouble(Pattern p, String s) {
        Matcher m = p.matcher(s);
        return m.find() ? parseDoubleSafe(m.group(1)) : 0;
    }

    private static int extractInt(Pattern p, String s) {
        Matcher m = p.matcher(s);
        return m.find() ? parseIntSafe(m.group(1)) : 0;
    }

    private static int parseIntSafe(String s) {
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return 0; }
    }

    private static double parseDoubleSafe(String s) {
        try { return Double.parseDouble(s); } catch (NumberFormatException e) { return 0; }
    }
}
