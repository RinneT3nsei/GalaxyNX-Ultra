"""GalaxyNX Ultra (Samsung S24 Ultra) Console Hero UI, In-Game Command Deck, Obsidian HUD & CI Signing tests."""
import pathlib
import re
import unittest

REPO = pathlib.Path(__file__).resolve().parents[2]
APP = REPO / 'android/app/src'
NX_UI = APP / 'main/java/dev/galaxynx/ui'
LAUNCHER = APP / 'main/java/dev/nxnative/android'
PEANUTS_RES = APP / 'peanuts/res'


def parse_hex_color(src: str, name: str) -> int:
    m = re.search(rf'public\s+static\s+final\s+int\s+{name}\s*=\s*0x([0-9A-Fa-f]{{8}})\s*;', src)
    assert m, f'missing color constant {name}'
    return int(m.group(1), 16)


def rel_luminance(argb: int) -> float:
    def ch(v: int) -> float:
        s = v / 255.0
        return s / 12.92 if s <= 0.03928 else ((s + 0.055) / 1.055) ** 2.4
    r, g, b = (argb >> 16) & 0xFF, (argb >> 8) & 0xFF, argb & 0xFF
    return 0.2126 * ch(r) + 0.7152 * ch(g) + 0.0722 * ch(b)


def contrast_ratio(c1: int, c2: int) -> float:
    l1, l2 = rel_luminance(c1), rel_luminance(c2)
    hi, lo = max(l1, l2), min(l1, l2)
    return (hi + 0.05) / (lo + 0.05)


class GalaxyNxUiTest(unittest.TestCase):
    def test_design_system_wcag_contrast(self):
        src = (NX_UI / 'NxTheme.java').read_text(encoding='utf-8')
        bg = parse_hex_color(src, 'BG_VOID')
        elev = parse_hex_color(src, 'BG_ELEVATED')
        text_primary = parse_hex_color(src, 'TEXT_PRIMARY')
        text_secondary = parse_hex_color(src, 'TEXT_SECONDARY')
        accent = parse_hex_color(src, 'ACCENT')
        on_accent = parse_hex_color(src, 'TEXT_ON_ACCENT')
        ok = parse_hex_color(src, 'STATUS_OK')
        warn = parse_hex_color(src, 'STATUS_WARN')
        danger = parse_hex_color(src, 'STATUS_DANGER')

        self.assertGreaterEqual(contrast_ratio(text_primary, bg), 14.0)
        self.assertGreaterEqual(contrast_ratio(text_secondary, bg), 7.0)
        self.assertGreaterEqual(contrast_ratio(text_secondary, elev), 6.0)
        self.assertGreaterEqual(contrast_ratio(on_accent, accent), 7.0)
        for col in (accent, ok, warn, danger):
            self.assertGreaterEqual(contrast_ratio(col, bg), 4.5)

    def test_console_hero_screens_present(self):
        required = [
            'NxTheme.java', 'NxGlass.java', 'NxIcons.java', 'NxComponents.java',
            'NxModels.java', 'NxHostActions.java', 'NxShell.java', 'NxSetupOverlay.java',
            'NxLibraryScreen.java', 'NxGameHub.java', 'NxBuildsScreen.java',
            'NxDriversScreen.java', 'NxSystemScreen.java', 'NxInGameMenu.java',
        ]
        for fname in required:
            p = NX_UI / fname
            self.assertTrue(p.is_file(), f'missing {p}')
        self.assertTrue((LAUNCHER / 'NxMainBridge.java').is_file())
        self.assertTrue((APP / 'main/java/dev/peanuts/ui/NxPeanutsLibrary.java').is_file())

    def test_first_run_setup_and_peanuts_scanner_wired(self):
        shell = (NX_UI / 'NxShell.java').read_text(encoding='utf-8')
        self.assertIn('NxSetupOverlay', shell)
        self.assertIn('host.isSetupNeeded()', shell)

        bridge = (LAUNCHER / 'NxMainBridge.java').read_text(encoding='utf-8')
        self.assertIn('NxPeanutsLibrary.scanSync', bridge)
        self.assertIn('NxPeanutsLibrary.pickGamesFolder', bridge)
        self.assertIn('NxPeanutsLibrary.startBuild', bridge)

        facade = (APP / 'main/java/dev/peanuts/ui/NxPeanutsLibrary.java').read_text(encoding='utf-8')
        self.assertIn('new LibraryScanner', facade)
        self.assertIn('FolderKinds.GAMES', facade)
        self.assertIn('BuildPipeline.start', facade)

    def test_zero_overlap_docked_shell_and_oneui_layout(self):
        shell = (NX_UI / 'NxShell.java').read_text(encoding='utf-8')
        self.assertIn('mainLayout.setOrientation(LinearLayout.VERTICAL)', shell)
        self.assertIn('mainLayout.setOrientation(LinearLayout.HORIZONTAL)', shell)

        comp = (NX_UI / 'NxComponents.java').read_text(encoding='utf-8')
        self.assertIn('public static LinearLayout rowPair(', comp)
        self.assertIn('val.setMaxWidth(', comp)

        lib = (NX_UI / 'NxLibraryScreen.java').read_text(encoding='utf-8')
        self.assertIn('buildGameCard(', lib)
        self.assertIn('FILTER_READY', lib)
        self.assertIn('FILTER_BUILD', lib)

        drv = (NX_UI / 'NxDriversScreen.java').read_text(encoding='utf-8')
        self.assertIn('NxComponents.rowPair(', drv)

        bld = (NX_UI / 'NxBuildsScreen.java').read_text(encoding='utf-8')
        self.assertIn('NxComponents.rowPair(', bld)

        gm = (APP / 'main/java/dev/peanuts/ingame/GameMenu.java').read_text(encoding='utf-8')
        self.assertIn('HorizontalScrollView', gm)

        glass = (NX_UI / 'NxGlass.java').read_text(encoding='utf-8')
        self.assertNotIn('SpecularGlass', glass)
        self.assertIn('NxSwitch', comp)
        self.assertIn('navIconPills', shell)

    def test_universal_screen_fit_modes(self):
        fit_h = (REPO / 'dm/gfx/vk_android/vka_present_fit.h').read_text(encoding='utf-8')
        self.assertIn('vka_fit_crop(', fit_h)
        present_c = (REPO / 'dm/gfx/vk_android/vka_present.c').read_text(encoding='utf-8')
        self.assertIn('vka_fit_crop(ew, eh, st_mode', present_c)
        prefs = (LAUNCHER / 'Prefs.java').read_text(encoding='utf-8')
        self.assertIn('DISPLAY_AUTO', prefs)
        self.assertIn('DISPLAY_FIT', prefs)
        self.assertIn('DISPLAY_STRETCH', prefs)
        ga = (LAUNCHER / 'GameActivity.java').read_text(encoding='utf-8')
        self.assertIn('pictureMode(', ga)
        self.assertIn('if (canNativeFill) aspect = ScreenShape.CHOICE;', ga)
        self.assertNotIn('else env.add("DM_VK_STRETCH=3")', ga)

    def test_prebuild_pack_import_available(self):
        pack_ui = (LAUNCHER / 'PackUi.java').read_text(encoding='utf-8')
        self.assertIn('static void importAnyPick(', pack_ui)
        self.assertIn('PackZip.stage(source, packs, want)', pack_ui)
        lib_scr = (NX_UI / 'NxLibraryScreen.java').read_text(encoding='utf-8')
        self.assertIn('host.importPackZip(g.titleId, g.name, this::refresh)', lib_scr)
        sys_scr = (NX_UI / 'NxSystemScreen.java').read_text(encoding='utf-8')
        self.assertIn('host.importPackZip(null, null, this::refresh)', sys_scr)
        scanner = (APP / 'main/java/dev/peanuts/ui/LibraryScanner.java').read_text(encoding='utf-8')
        self.assertIn('AppStorage.pack(ctx, t.titleId)', scanner)

    def test_driver_adreno_compat_labels(self):
        bridge = (LAUNCHER / 'NxMainBridge.java').read_text(encoding='utf-8')
        self.assertIn('DriverActivity.openDownload(a)', bridge)
        self.assertIn('DriverMatch.words(', bridge)
        da = (APP / 'main/java/dev/peanuts/ui/DriverActivity.java').read_text(encoding='utf-8')
        self.assertIn('public static void openDownload(', da)
        self.assertIn('for " + gpus', da)
        self.assertIn('NxGlass.card(', da)

    def test_scroll_and_functional_ui_hardening(self):
        # Left rails scroll cleanly (in-game Rail and landscape NxShell)
        rail = (APP / 'main/java/dev/peanuts/ingame/Rail.java').read_text(encoding='utf-8')
        self.assertIn('ScrollView railScroll = new ScrollView(c);', rail)
        self.assertIn('requestRectangleOnScreen(', rail)

        shell = (NX_UI / 'NxShell.java').read_text(encoding='utf-8')
        self.assertIn('ScrollView navScroll = new ScrollView(c);', shell)
        self.assertIn('buildsScreen.setTabVisible(', shell)

        # Scroll position preserved across refreshes on all launcher screens + hub
        for fname in ('NxLibraryScreen.java', 'NxBuildsScreen.java', 'NxDriversScreen.java', 'NxSystemScreen.java', 'NxGameHub.java'):
            src = (NX_UI / fname).read_text(encoding='utf-8')
            self.assertIn('getScrollY()', src, f'missing scrollY preservation in {fname}')
            self.assertIn('scrollTo(0, savedY)', src, f'missing scrollTo restore in {fname}')

        # MainActivity restores active tab, avoids redundant focus refresh, polishes HUD dialog
        main = (LAUNCHER / 'MainActivity.java').read_text(encoding='utf-8')
        self.assertIn('saved.getInt("nx_tab"', main)
        self.assertIn('PanelPolish.apply(box);', main)

        # No nested ScrollView in Mods dialog; searchable Supported Games list
        bridge = (LAUNCHER / 'NxMainBridge.java').read_text(encoding='utf-8')
        mods_fn = bridge[bridge.index('openGameMods('):bridge.index('openGameCheats(')]
        self.assertNotIn('new ScrollView(', mods_fn)
        self.assertIn('Поиск по названию или Title ID', bridge)

        # Accent color for Import action + switch accessibility description
        comp = (NX_UI / 'NxComponents.java').read_text(encoding='utf-8')
        self.assertIn('"Импорт".equals(value)', comp)
        self.assertIn('включено', comp)

    def test_main_activity_uses_nxshell_and_no_legacy_bananas(self):
        main = (LAUNCHER / 'MainActivity.java').read_text(encoding='utf-8')
        self.assertIn('dev.galaxynx.ui.NxShell', main)
        self.assertIn('new NxMainBridge(this)', main)
        self.assertIn('Ondevice.attachHeadless(this)', main)
        for forbidden in ('BananaBackgroundView', 'Peanuts cracked', 'buildHome(', 'buildSettings(', 'emptyCard('):
            self.assertNotIn(forbidden, main, f'legacy UI symbol still present in MainActivity: {forbidden}')

    def test_zero_banana_or_peanut_drawing_on_surfaces(self):
        bg = (LAUNCHER / 'BananaBackgroundView.java').read_text(encoding='utf-8')
        self.assertNotIn('ic_banana', bg)
        self.assertNotIn('BananaGrid', bg)
        prep = (APP / 'main/java/dev/peanuts/ui/PrepareCover.java').read_text(encoding='utf-8')
        self.assertNotIn('PeanutArt', prep)
        start = (APP / 'main/java/dev/peanuts/ui/StartCover.java').read_text(encoding='utf-8')
        self.assertNotIn('PeanutArt', start)

    def test_ingame_command_deck_and_obsidian_hud(self):
        gm = (APP / 'main/java/dev/peanuts/ingame/GameMenu.java').read_text(encoding='utf-8')
        self.assertIn('Gravity.CENTER', gm)
        self.assertIn('NxInGameMenu.populateTelemetry', gm)
        self.assertIn('Выйти из игры?', gm)

        hud = (APP / 'main/java/dev/peanuts/overlay/Hud.java').read_text(encoding='utf-8')
        self.assertIn('p.getString(STYLE, "pill")', hud)

    def test_unified_oneui7_dark_everywhere(self):
        # Launcher, dialogs, secondary activities, in-game side panel, HUD pill, and launch covers share One UI 7 Dark
        for xml in (
            APP / 'main/res/values/colors.xml',
            APP / 'main/res/values-night/colors.xml',
            PEANUTS_RES / 'values/peanuts_classic_colors.xml',
            PEANUTS_RES / 'values-night/peanuts_classic_colors.xml',
            PEANUTS_RES / 'values/galaxynx_theme.xml',
            PEANUTS_RES / 'values/peanuts_ingame.xml',
        ):
            txt = xml.read_text(encoding='utf-8')
            self.assertNotIn('#FFFFD43B', txt, f'legacy banana yellow in {xml.name}')
            self.assertNotIn('#FFD54F', txt, f'legacy banana yellow in {xml.name}')
            self.assertIn('54A8FF', txt, f'missing One UI 7 Dark Blue accent in {xml.name}')

        galaxynx_theme = (PEANUTS_RES / 'values/galaxynx_theme.xml').read_text(encoding='utf-8')
        self.assertIn('android:alertDialogTheme', galaxynx_theme)

        look = (APP / 'main/java/dev/peanuts/ingame/Look.java').read_text(encoding='utf-8')
        self.assertIn('0xFF54A8FF', look)
        self.assertNotIn('0xFF38BDF8', look)

        side = (LAUNCHER / 'SidePanel.java').read_text(encoding='utf-8')
        self.assertIn('FOCUS = 0xFF54A8FF', side)
        self.assertNotIn('FFD54F', side)

        polish = (APP / 'main/java/dev/peanuts/ui/PanelPolish.java').read_text(encoding='utf-8')
        self.assertIn('ACCENT = 0xFF54A8FF', polish)
        self.assertNotIn('FFD54F', polish)
        self.assertNotIn('0xFF4A3920', polish)

        pill_bg = (APP / 'main/java/dev/peanuts/overlay/PillBg.java').read_text(encoding='utf-8')
        self.assertIn('EDGE = dev.peanuts.ingame.Look.HAIRLINE', pill_bg)

        for ripple_src in (LAUNCHER / 'Ui.java', APP / 'main/java/dev/peanuts/ui/PUi.java', APP / 'main/java/dev/peanuts/ui/ThemeParts.java'):
            self.assertNotIn('0x336B4423', ripple_src.read_text(encoding='utf-8'), f'brown ripple left in {ripple_src.name}')

        hub = (NX_UI / 'NxGameHub.java').read_text(encoding='utf-8')
        self.assertNotIn('38BDF8', hub)

    def test_adaptive_icon_and_theme_manifest(self):
        manifest = (APP / 'main/AndroidManifest.xml').read_text(encoding='utf-8')
        self.assertIn('android:theme="@style/Theme.GalaxyNX"', manifest)
        for icon_xml in (
            PEANUTS_RES / 'mipmap-anydpi-v26/ic_launcher.xml',
            PEANUTS_RES / 'mipmap-anydpi-v26/ic_launcher_round.xml',
            PEANUTS_RES / 'drawable/ic_launcher_background.xml',
            PEANUTS_RES / 'drawable/ic_launcher_foreground.xml',
            PEANUTS_RES / 'drawable/ic_launcher_monochrome.xml',
            PEANUTS_RES / 'values/galaxynx_theme.xml',
        ):
            self.assertTrue(icon_xml.is_file(), f'missing {icon_xml}')
            content = icon_xml.read_text(encoding='utf-8')
            self.assertNotIn('ic_banana', content)

    def test_persistent_ci_debug_keystore(self):
        wf = (REPO / '.github/workflows/build-s24u-apk.yml').read_text(encoding='utf-8')
        self.assertIn('~/.android/debug.keystore', wf)
        self.assertIn('galaxynx-s24u-debug-keystore-v1', wf)
        self.assertIn('keytool -genkeypair', wf)
        self.assertIn('NX_DEBUG_STORE', wf)
        self.assertIn('apksigner', wf)
        self.assertIn('CN=GalaxyNX Ultra S24U', wf)
        gradle = (REPO / 'android/app/build.gradle').read_text(encoding='utf-8')
        self.assertIn("System.getenv('NX_DEBUG_STORE')", gradle)

    def test_s24u_performance_optimizations(self):
        host_cm = (REPO / 'android/host/CMakeLists.txt').read_text(encoding='utf-8')
        self.assertIn('-O2 -fno-strict-aliasing -fno-omit-frame-pointer ${S24U_FLAGS} -flto=thin', host_cm)
        self.assertIn('"-O3;-ffp-contract=fast"', host_cm)
        self.assertIn('-flto=thin -Wl,--lto-O3', host_cm)
        self.assertNotIn(':-O1 ', host_cm)

        imp_cm = (REPO / 'dm/peanuts/import/CMakeLists.txt').read_text(encoding='utf-8')
        self.assertIn('-O3 -march=armv8.6-a+lse+dotprod+i8mm+fp16+crypto+crc -mtune=cortex-x4 -mno-outline-atomics -flto=thin', imp_cm)

        dev_c = (REPO / 'dm/gfx/vk_android/vka_dev.c').read_text(encoding='utf-8')
        self.assertIn('DM_VK_GPU_FLOOR_THERMAL', dev_c)
        self.assertIn('vka_thermal_status_cached()', dev_c)

        perf_c = (REPO / 'dm/gfx/vk_android/vka_perf.c').read_text(encoding='utf-8')
        self.assertIn('int vka_thermal_status_cached(void)', perf_c)

        launch_c = (REPO / 'android/app/src/main/cpp/nxlaunch.c').read_text(encoding='utf-8')
        self.assertIn('is_bg_thread(', launch_c)
        self.assertIn('vk-present', launch_c)

        pso_c = (REPO / 'dm/gfx/vk_android/vka_pso.c').read_text(encoding='utf-8')
        self.assertIn('DM_VK_PSO_FOLD_MIN_KB', pso_c)
        self.assertIn('g_pcd_keep', pso_c)

        bridge = (LAUNCHER / 'NxMainBridge.java').read_text(encoding='utf-8')
        self.assertIn('COVER_CACHE', bridge)
        self.assertIn('MAINTAINED_PACKS', bridge)
        self.assertIn('pendingMetaFlush', bridge)

        facade = (APP / 'main/java/dev/peanuts/ui/NxPeanutsLibrary.java').read_text(encoding='utf-8')
        self.assertIn('scanFingerprint(', facade)
        self.assertIn('invalidateScanCache()', facade)

    def test_deep_engine_builder_and_leak_hardening(self):
        # Phase 1: Native Vulkan, dirty-scan, memory, LSFG, audio & OS optimizations
        dirty_c = (REPO / 'dm/gfx/nvn/nvn_dirty.c').read_text(encoding='utf-8')
        self.assertIn('bgen', dirty_c)
        self.assertIn('g_min_lo', dirty_c)
        tex_c = (REPO / 'dm/gfx/vk_android/vka_tex.c').read_text(encoding='utf-8')
        self.assertIn('gw_overlaps(', tex_c)
        self.assertIn('__builtin_arm_crc32cd', tex_c)
        mem_c = (REPO / 'dm/gfx/vk_android/vka_mem.c').read_text(encoding='utf-8')
        self.assertIn('lc_thread_get(', mem_c)
        self.assertIn('__NR_mremap', mem_c)
        lsfg_c = (REPO / 'dm/gfx/vk_android/lsfg/lsfg_chain.c').read_text(encoding='utf-8')
        self.assertIn('lsfg_pc_init(', lsfg_c)
        self.assertIn('#include <stdio.h>', lsfg_c)
        os_c = (REPO / 'dm/host/hle_os.c').read_text(encoding='utf-8')
        self.assertIn('Backward-shift deletion', os_c)

        # Phase 2: On-device builder speedups
        pw_c = (REPO / 'dm/peanuts/pack_worker/pack_worker.c').read_text(encoding='utf-8')
        self.assertIn('cpu_set_t set = g ? little : fast;', pw_c)
        aes_c = (REPO / 'dm/peanuts/pack_worker/nxaes.c').read_text(encoding='utf-8')
        self.assertIn('vaesdq_u8', aes_c)
        ps_j = (APP / 'ondevice/java/dev/nxnative/android/PackService.java').read_text(encoding='utf-8')
        self.assertIn('DMSH_VK_BATCH', ps_j)
        self.assertNotIn('ic_banana_mono', ps_j)
        pe_j = (APP / 'ondevice/java/dev/nxnative/android/PackEngine.java').read_text(encoding='utf-8')
        self.assertIn('BufferedInputStream', pe_j)
        csproj = (REPO / 'dm/gfx/tools/dmsh_xlate_android/dmsh_xlate_android.csproj').read_text(encoding='utf-8')
        self.assertNotIn('<OptimizationPreference>Speed</OptimizationPreference>', csproj)

        # Phase 3: Android leak fixes, async builds polling, KB-bounded cover cache, updater & branding
        main_j = (LAUNCHER / 'MainActivity.java').read_text(encoding='utf-8')
        self.assertIn('Ondevice.detach(this)', main_j)
        self.assertIn('bridge.destroy()', main_j)
        builds_j = (NX_UI / 'NxBuildsScreen.java').read_text(encoding='utf-8')
        self.assertIn('BG.execute(', builds_j)
        bridge_j = (LAUNCHER / 'NxMainBridge.java').read_text(encoding='utf-8')
        self.assertIn('sizeOf(String key, CoverEntry value)', bridge_j)
        self.assertIn('inSampleSize', bridge_j)
        updater_j = (LAUNCHER / 'Updater.java').read_text(encoding='utf-8')
        self.assertIn('RinneT3nsei/GalaxyNX-Ultra', updater_j)
        self.assertIn('dev.nxnative.android.galaxynx', updater_j)

        # Phase 4: CI hardening
        wf = (REPO / '.github/workflows/build-s24u-apk.yml').read_text(encoding='utf-8')
        self.assertIn('NX_DEBUG_KEYSTORE_B64', wf)
        self.assertIn('EXPECTED_CERT_SHA256', wf)
        self.assertIn('-PnxDebuggable=false', wf)
        self.assertIn('dm/gfx/tools/dmsh_xlate/**', wf)
        self.assertIn('GalaxyNX-Ultra-S24U-', wf)

        # Log-driven S24U hitch & prewarm optimizations
        pso_c = (REPO / 'dm/gfx/vk_android/vka_pso.c').read_text(encoding='utf-8')
        self.assertIn('nxhost_prewarm_startup_active', pso_c)
        self.assertIn('PC_BIG_MB = 12', pso_c)
        launch_c = (REPO / 'android/app/src/main/cpp/nxlaunch.c').read_text(encoding='utf-8')
        self.assertIn('nxhost_prewarm_startup_active', launch_c)
        self.assertIn('DM_VK_PRUNE_MS", 3', tex_c)
        self.assertIn('vkWaitForFences', lsfg_c)

        # On-device Dump Survey extractor (Switch 1 / Switch 2 metadata, .nup & RomFS tree)
        survey_j = (LAUNCHER / 'DumpSurvey.java').read_text(encoding='utf-8')
        self.assertIn('summarizeKeyNames(', survey_j)
        self.assertIn('Native.listRomfs(', survey_j)
        self.assertIn('LogProvider.SURVEY', survey_j)
        self.assertIn('verifyNupIntegrity(', survey_j)
        self.assertIn('## 5. Draft game.tsv', survey_j)
        jni_c = (REPO / 'dm/peanuts/import/nximport_jni.c').read_text(encoding='utf-8')
        self.assertIn('Java_dev_peanuts_importer_Native_listRomfs', jni_c)
        sys_scr = (NX_UI / 'NxSystemScreen.java').read_text(encoding='utf-8')
        self.assertIn('host.openDumpSurvey()', sys_scr)
        self.assertIn('host.openLogDoctor(', sys_scr)

        # LogDoctor, multi-driver comparison, Vulkan passport & nx2-flow / Unreal mod layouts
        doctor_j = (LAUNCHER / 'LogDoctor.java').read_text(encoding='utf-8')
        self.assertIn('analyzeLatest(', doctor_j)
        self.assertIn('compareDrivers(', doctor_j)
        self.assertIn('showDriverPassport(', doctor_j)
        self.assertIn('STATS_CACHE', doctor_j)
        self.assertIn('pickAnotherLog(', doctor_j)
        self.assertNotIn('try { return parseLog(logs[0]); }', doctor_j)
        log_prov = (LAUNCHER / 'LogProvider.java').read_text(encoding='utf-8')
        self.assertIn('pruneReports(', log_prov)
        drv_scr = (NX_UI / 'NxDriversScreen.java').read_text(encoding='utf-8')
        self.assertIn('host.openDriverComparison(', drv_scr)
        self.assertIn('host.openDriverPassport()', drv_scr)
        hub_scr = (NX_UI / 'NxGameHub.java').read_text(encoding='utf-8')
        self.assertIn('host.openLogDoctor(game.titleId)', hub_scr)
        mod_imp = (APP / 'main/java/dev/peanuts/mods/ModImporter.java').read_text(encoding='utf-8')
        self.assertIn('detectNx2Flow(', mod_imp)
        self.assertIn('isUnrealRomfsRoot(', mod_imp)
        self.assertIn('discoverCandidates(', mod_imp)
        self.assertIn('findConflictingMods(', mod_imp)
        self.assertIn('importLooseUnreal(', mod_imp)
        smart_wiz = (LAUNCHER / 'SmartModWizard.java').read_text(encoding='utf-8')
        self.assertIn('detectTitleIds(', smart_wiz)
        self.assertIn('detectUnrealProjects(', smart_wiz)
        self.assertIn('host.openSmartModWizard()', sys_scr)
        self.assertIn('resolveLocalFile(', main_j)

        # Hogwarts Legacy Switch 2 (04009570209F8000) bring-up profile & on-device self_split support
        hl_s2 = (REPO / 'dm/games/04009570209F8000/game.tsv').read_text(encoding='utf-8')
        self.assertIn('cc7a50d7be519b885f078bc748fbc5a2', hl_s2)
        self.assertIn('dlss_standin\t1', hl_s2)
        game_py = (REPO / 'dm/games/game.py').read_text(encoding='utf-8')
        self.assertIn('DM_SELF_SPLIT_DIR', game_py)
        pack_srv = (APP / 'ondevice/java/dev/nxnative/android/PackService.java').read_text(encoding='utf-8')
        self.assertIn('isSelfSplitProfile(', pack_srv)
        self.assertIn('DM_SELF_SPLIT_DIR', pack_srv)
        pack_j = (LAUNCHER / 'Pack.java').read_text(encoding='utf-8')
        self.assertIn('prof.shaderTotal == 0', pack_j)
        ondevice_j = (APP / 'ondevice/java/dev/nxnative/android/Ondevice.java').read_text(encoding='utf-8')
        self.assertIn('isActiveRunning(', ondevice_j)
        loader_c = (REPO / 'dm/host/loader.c').read_text(encoding='utf-8')
        self.assertIn('dm_sdk_module(', loader_c)
        self.assertIn('dm_is_sdk_module(', loader_c)
        hle_os_c = (REPO / 'dm/host/hle_os.c').read_text(encoding='utf-8')
        self.assertIn('dm_sdk_module()', hle_os_c)
        log_prov = (LAUNCHER / 'LogProvider.java').read_text(encoding='utf-8')
        self.assertIn('PREWARM = ".prewarm.zip"', log_prov)
        hub_j = (NX_UI / 'NxGameHub.java').read_text(encoding='utf-8')
        self.assertIn('host.shareGamePrewarm(game)', hub_j)
        hle_codec_c = (REPO / 'dm/host/hle_codec.c').read_text(encoding='utf-8')
        self.assertIn('GetHardwareOpusDecoderManagerUsingIoBufferCount', hle_codec_c)
        self.assertIn('opus_mgr_dec_rate(', hle_codec_c)
        hle_nvn_c = (REPO / 'dm/gfx/nvn/hle_nvn.c').read_text(encoding='utf-8')
        self.assertIn('nvnDlssParametersGetInputSubrectangleSize', hle_nvn_c)
        self.assertIn('app_pool\t0x180000000', hl_s2)
        self.assertIn('sys_resource\t0x1000000', hl_s2)
        self.assertNotIn('baseline\t3', hl_s2)
        self.assertNotIn('present_interval\tdisplay', hl_s2)
        self.assertIn('fps_limit_present\t1', hl_s2)
        self.assertIn('fps_owned_default\t1', hl_s2)
        self.assertNotIn('fps_limit\t30', hl_s2)
        self.assertIn('build\tv0\t1.0.8\t', hl_s2)
        self.assertNotIn('DM_VK_TEX_TRACK_TILED_OFF', hl_s2)
        self.assertNotIn('DM_VK_NO_OCCLUSION', hl_s2)
        self.assertNotIn('DM_VK_TEX_SOFT', hl_s2)
        vka_tex_c = (REPO / 'dm/gfx/vk_android/vka_tex.c').read_text(encoding='utf-8')
        self.assertIn('(Switch 2 12GB cap)', vka_tex_c)
        self.assertIn('DM_VK_TEX_TRACK_TILED_OFF', vka_tex_c)
        self.assertIn('DM_VK_GW_TBUF_GPU', vka_tex_c)
        self.assertIn('by_max_end', vka_tex_c)
        self.assertIn('PRUNE_TOPK', vka_tex_c)
        self.assertIn('img_evict_batch_locked(', vka_tex_c)
        self.assertIn('redirty_evicting_locked(', vka_tex_c)
        self.assertIn('DM_VK_REUP_SAME_RETIRE', vka_tex_c)
        self.assertIn('sb_has_nonzero(', vka_tex_c)
        self.assertIn('gw_refresh_locked(', vka_tex_c)
        self.assertIn('if (fcand) { fl |= VK_IMAGE_CREATE_ALIAS_BIT;', vka_tex_c)
        self.assertIn('enum { NVL = 256 };', vka_tex_c)
        self.assertIn('trk_add(', vka_tex_c)
        vka_exec_c = (REPO / 'dm/gfx/vk_android/vka_exec.c').read_text(encoding='utf-8')
        self.assertIn('VK_FORMAT_X8_D24_UNORM_PACK32', vka_exec_c)
        self.assertIn('mrt >= 3 && cp < 1200', vka_exec_c)
        self.assertIn('buf_copy(s_, d, n); vka_barrier_stages(', vka_exec_c)
        self.assertIn('vka_mesh_on() && nvn_mesh_recorded()', vka_exec_c)
        self.assertIn('tbuf_copy\toff', hl_s2)
        pw_s2 = REPO / 'dm/games/04009570209F8000/vk_prewarm.bin'
        self.assertTrue(pw_s2.is_file())
        self.assertTrue(pw_s2.read_bytes().startswith(b'NXVKPW2\x00'))
        self.assertGreaterEqual(pw_s2.stat().st_size, 200000)
        vka_pres_c = (REPO / 'dm/gfx/vk_android/vka_present.c').read_text(encoding='utf-8')
        self.assertIn('DM_VK_PRESENT_SGSR_DEDUP', vka_pres_c)
        vka_perf_c = (REPO / 'dm/gfx/vk_android/vka_perf.c').read_text(encoding='utf-8')
        self.assertIn('vka_floor_kgsl_suppressed', vka_perf_c)
        nup_j = (LAUNCHER / 'Nup.java').read_text(encoding='utf-8')
        self.assertIn('parseNacpInto(', nup_j)
        self.assertIn('Splash.bmp', nup_j)
        self.assertIn('pickGameCover(', hub_j)
        self.assertIn('bindHeaderCover()', hub_j)
        self.assertNotIn('DM_VK_TBUF_COPY=0', hub_j)
        touch_j = (LAUNCHER / 'TouchControls.java').read_text(encoding='utf-8')
        self.assertIn('tr = 10 * u; tx = w / 2f; ty = m + tr;', touch_j)
        hud_j = (REPO / 'android/app/src/main/java/dev/peanuts/overlay/Hud.java').read_text(encoding='utf-8')
        self.assertIn('public static boolean isTopCenter(', hud_j)
        self.assertIn('public static int gravity(', hud_j)
        gsr2_conv = (REPO / 'dm/gfx/vk_android/gsr2/gsr2_convert.comp').read_text(encoding='utf-8')
        gsr2_act = (REPO / 'dm/gfx/vk_android/gsr2/gsr2_activate.comp').read_text(encoding='utf-8')
        gsr2_up = (REPO / 'dm/gfx/vk_android/gsr2/gsr2_upscale.comp').read_text(encoding='utf-8')
        self.assertIn('mvFullRes', gsr2_conv)
        self.assertIn('mvRect', gsr2_conv)
        self.assertIn('isnan(', gsr2_conv)
        self.assertIn('sanf(pmRaw.x)', gsr2_act)
        self.assertIn('histBad || params.reset != 0.0', gsr2_up)
        dlss_c = (REPO / 'dm/gfx/vk_android/vka_dlss.c').read_text(encoding='utf-8')
        self.assertIn('GSR_RSLOTS = 3', dlss_c)
        self.assertIn('VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT', dlss_c)
        tbuf_c = (REPO / 'dm/gfx/vk_android/vka_tbuf.c').read_text(encoding='utf-8')
        self.assertIn('vka_tbuf_class_twin(', tbuf_c)
        self.assertIn('VK_IMAGE_COMPRESSION_DISABLED_EXT', tbuf_c)
        cmake_host = (REPO / 'android/host/CMakeLists.txt').read_text(encoding='utf-8')
        self.assertIn('gen_dlss_spv.py', cmake_host)

        # Per-game startup shader prewarm mode (DM_VK_PSO_PREP_LIB: 25k VS / 100% VS+PS from dmsh_vk.lib)
        self.assertIn('DM_VK_PSO_PREP_LIB', pso_c)
        self.assertIn('vka_shader_lib_simple_fs(', pso_c)
        self.assertIn('pn == 0 && vka_nvn2()', pso_c)
        self.assertIn('self_split.pairs', pack_srv)
        gen_prof_j = (REPO / 'android/app/src/main/java/dev/peanuts/build/GenericProfile.java').read_text(encoding='utf-8')
        self.assertIn('self_split.pairs', gen_prof_j)
        ooz_py = (REPO / 'dm/gfx/tools/ooz_split.py').read_text(encoding='utf-8')
        self.assertIn('DM_SELF_SPLIT_DIR', ooz_py)
        prefs_j = (LAUNCHER / 'Prefs.java').read_text(encoding='utf-8')
        self.assertIn('PSO_PREP_FULL_ALL', prefs_j)
        self.assertIn('psoPrepDefault(', prefs_j)
        self.assertNotIn('p.shaderTotal == 0 ? PSO_PREP_FAST_VS : PSO_PREP_AUTO', prefs_j)
        self.assertIn('vk_pso_prep_mode', prefs_j)
        self.assertIn('p.display(', bridge_j)
        self.assertIn('tok.startsWith("@")', bridge_j)
        ga_j = (LAUNCHER / 'GameActivity.java').read_text(encoding='utf-8')
        self.assertIn('DM_VK_PSO_PREP_LIB=2', ga_j)
        self.assertIn('pickGamePsoPrep(', hub_j)
        self.assertIn('pickGamePsoPrep(', bridge_j)

        # Fast startup driver shader prep: keep vk-psoprep* on big cores, dedup cover FS, scale threads
        self.assertIn('g_pp_busy, memory_order_relaxed', pso_c)
        self.assertIn('g_prep_cover_fs', pso_c)
        self.assertIn('int def_nt =', pso_c)
        self.assertIn('strncmp(name, "vk-psoprep", 10)', launch_c)
        self.assertIn('startup_prep ? &prep', launch_c)


if __name__ == '__main__':
    unittest.main()
