package dev.galaxynx.ui;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * Clean Zero-Overlap Samsung Galaxy S24 Ultra (Adreno 750) GPU Driver Hub.
 */
public final class NxDriversScreen extends FrameLayout {
    private final NxHostActions host;
    private final ScrollView scroll;
    private final LinearLayout body;

    public NxDriversScreen(Context c, NxHostActions host) {
        super(c);
        this.host = host;
        setBackgroundColor(NxTheme.BG_VOID);

        scroll = new ScrollView(c);
        scroll.setVerticalScrollBarEnabled(false);
        body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addView(scroll, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    public void applyInsets(int l, int t, int r, int b) {
        int h = NxTheme.dp(getContext(), 16);
        body.setPadding(l + h, t + NxTheme.dp(getContext(), 12), r + h, b + NxTheme.dp(getContext(), 20));
    }

    public void refresh() {
        Context c = getContext();
        int savedY = scroll.getScrollY();
        List<NxModels.DriverItem> drivers = host.loadDrivers();
        body.removeAllViews();

        // Consistent One UI 7 Page Heading
        body.addView(NxTheme.label(c, "Драйверы", 24f, NxTheme.TEXT_PRIMARY, 800));
        TextView pageSub = NxTheme.mono(c, "Adreno 750 · Snapdragon 8 Gen 3 · Vulkan 1.3", 11.5f, NxTheme.TEXT_MUTED, 600);
        LinearLayout.LayoutParams pslp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pslp.topMargin = NxTheme.dp(c, 3);
        pslp.bottomMargin = NxTheme.dp(c, 14);
        body.addView(pageSub, pslp);

        // Hardware Banner Card
        LinearLayout banner = new LinearLayout(c);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setBackground(NxGlass.card(c, NxTheme.BG_ELEVATED, 0, 24));
        banner.setPadding(NxTheme.dp(c, 16), NxTheme.dp(c, 16), NxTheme.dp(c, 16), NxTheme.dp(c, 16));

        LinearLayout head = new LinearLayout(c);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout chipIcon = new FrameLayout(c);
        chipIcon.setBackground(NxGlass.heroButton(c, NxTheme.ACCENT, 13));
        chipIcon.addView(NxIcons.view(c, NxIcons.Glyph.CHIP, NxTheme.TEXT_ON_ACCENT, 22),
                new LayoutParams(NxTheme.dp(c, 22), NxTheme.dp(c, 22), Gravity.CENTER));
        LinearLayout.LayoutParams cilp = new LinearLayout.LayoutParams(NxTheme.dp(c, 42), NxTheme.dp(c, 42));
        cilp.rightMargin = NxTheme.dp(c, 12);
        head.addView(chipIcon, cilp);

        LinearLayout hCol = new LinearLayout(c);
        hCol.setOrientation(LinearLayout.VERTICAL);
        TextView hTitle = NxTheme.label(c, "GPU Драйверы Adreno 750", 17f, NxTheme.TEXT_PRIMARY, 800);
        hTitle.setSingleLine(true);
        hTitle.setEllipsize(TextUtils.TruncateAt.END);
        TextView hSub = NxTheme.label(c, "Mesa Turnip или Qualcomm Adreno (.zip)", 12.5f, NxTheme.TEXT_SECONDARY, 500);
        hSub.setSingleLine(true);
        hSub.setEllipsize(TextUtils.TruncateAt.END);
        hCol.addView(hTitle);
        hCol.addView(hSub);
        head.addView(hCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        banner.addView(head);

        // Balanced 50/50 CTA pair — NEVER overflows!
        LinearLayout installBtn = NxComponents.heroPlayButton(c, NxIcons.Glyph.ADD, "Из .zip", NxTheme.ACCENT, v -> host.installDriverZip());
        LinearLayout fetchBtn = NxComponents.glassButton(c, NxIcons.Glyph.REFRESH, "Скачать", NxTheme.TEXT_PRIMARY, v -> host.downloadDriverOnline());
        LinearLayout ctaRow = NxComponents.rowPair(c, installBtn, fetchBtn);
        LinearLayout.LayoutParams crlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        crlp.topMargin = NxTheme.dp(c, 14);
        banner.addView(ctaRow, crlp);
        body.addView(banner);

        // Installed Drivers List
        body.addView(NxComponents.sectionHeader(c, "Установленные драйверы"));
        for (int i = 0; i < drivers.size(); i++) {
            NxModels.DriverItem d = drivers.get(i);
            View card = buildDriverCard(c, d);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) dlp.topMargin = NxTheme.dp(c, 10);
            body.addView(card, dlp);
        }

        // Diagnostics & Verification
        body.addView(NxComponents.sectionHeader(c, "Диагностика Vulkan и сравнение"));
        LinearLayout diag = NxComponents.glassGroup(c);
        diag.addView(NxComponents.actionRow(c, NxIcons.Glyph.BOLT, "Сравнение драйверов по логам",
                "Реальные FPS, просадки и фризы на ваших драйверах", "Сравнить",
                v -> host.openDriverComparison(null)));
        diag.addView(NxComponents.divider(c));
        diag.addView(NxComponents.actionRow(c, NxIcons.Glyph.CHIP, "Паспорт драйвера Vulkan",
                "Возможности Adreno 750 для Switch 1 и Switch 2", "Открыть",
                v -> host.openDriverPassport()));
        diag.addView(NxComponents.divider(c));
        diag.addView(NxComponents.actionRow(c, NxIcons.Glyph.SHIELD, "Проверка готовности (Readiness)",
                "Расширения Vulkan, память и совместимость драйвера", "Запуск",
                v -> host.openReadinessCheck()));
        diag.addView(NxComponents.divider(c));
        diag.addView(NxComponents.actionRow(c, NxIcons.Glyph.BOLT, "Графический тест (Self-Test)",
                "Проверка рендера на Adreno 750 без запуска игры", "Тест",
                v -> host.openGraphicsSelftest()));
        body.addView(diag);
        if (savedY > 0) scroll.post(() -> scroll.scrollTo(0, savedY));
    }

    private View buildDriverCard(Context c, NxModels.DriverItem d) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(NxGlass.card(c,
                d.selected ? 0xFF1B2332 : NxTheme.BG_ELEVATED,
                d.selected ? NxTheme.withAlpha(NxTheme.ACCENT, 95) : 0,
                22));
        card.setPadding(NxTheme.dp(c, 14), NxTheme.dp(c, 14), NxTheme.dp(c, 12), NxTheme.dp(c, 14));

        // Active radio check (clean flat M3 circle, zero stroke clutter)
        FrameLayout badge = new FrameLayout(c);
        badge.setBackground(NxGlass.round(c,
                d.selected ? NxTheme.ACCENT : NxTheme.BG_SURFACE,
                0, 999));
        if (d.selected) {
            badge.addView(NxIcons.view(c, NxIcons.Glyph.CHECK, NxTheme.TEXT_ON_ACCENT, 15),
                    new LayoutParams(NxTheme.dp(c, 15), NxTheme.dp(c, 15), Gravity.CENTER));
        }
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(NxTheme.dp(c, 26), NxTheme.dp(c, 26));
        blp.rightMargin = NxTheme.dp(c, 12);
        card.addView(badge, blp);

        LinearLayout info = new LinearLayout(c);
        info.setOrientation(LinearLayout.VERTICAL);

        // Full-width Driver Name (never crowded by side badge!)
        TextView name = NxTheme.label(c, d.name, 15f, NxTheme.TEXT_PRIMARY, 700);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(name);

        // Metadata line + Active badge cleanly below name
        LinearLayout metaRow = new LinearLayout(c);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        if (d.selected) {
            TextView act = NxComponents.statusPill(c, "АКТИВЕН", NxTheme.STATUS_OK);
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            alp.rightMargin = NxTheme.dp(c, 6);
            metaRow.addView(act, alp);
        }
        if (d.gpuCompat != null && !d.gpuCompat.isEmpty()) {
            TextView gpuPill = NxComponents.statusPill(c, d.gpuCompat, NxTheme.ACCENT);
            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            glp.rightMargin = NxTheme.dp(c, 6);
            metaRow.addView(gpuPill, glp);
        }
        String sub = d.system
                ? "Системный Qualcomm (сток)"
                : (d.version.isEmpty() ? "Vulkan драйвер" : "v" + d.version) + (d.vendor.isEmpty() ? "" : " · " + d.vendor);
        TextView subTv = NxTheme.label(c, sub, 12f, NxTheme.TEXT_SECONDARY, 500);
        subTv.setSingleLine(true);
        subTv.setEllipsize(TextUtils.TruncateAt.END);
        metaRow.addView(subTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ml.topMargin = NxTheme.dp(c, 5);
        info.addView(metaRow, ml);

        if (d.description != null && !d.description.isEmpty()) {
            TextView desc = NxTheme.label(c, d.description, 11.5f, NxTheme.TEXT_MUTED, 400);
            desc.setMaxLines(2);
            desc.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams dslp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dslp.topMargin = NxTheme.dp(c, 4);
            info.addView(desc, dslp);
        }

        if (d.warning != null && !d.warning.isEmpty()) {
            TextView warn = NxTheme.label(c, "⚠ " + d.warning, 12f, NxTheme.STATUS_WARN, 600);
            warn.setMaxLines(2);
            warn.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            wlp.topMargin = NxTheme.dp(c, 5);
            info.addView(warn, wlp);
        }
        card.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (!d.system) {
            FrameLayout del = NxComponents.iconCircle(c, NxIcons.Glyph.TRASH, NxTheme.STATUS_DANGER, "Удалить драйвер",
                    v -> host.removeDriver(d, this::refresh));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(NxTheme.dp(c, 38), NxTheme.dp(c, 38));
            dlp.leftMargin = NxTheme.dp(c, 8);
            card.addView(del, dlp);
        }

        NxGlass.interactive(card, NxTheme.ACCENT);
        card.setOnClickListener(v -> host.selectGlobalDriver(d, this::refresh));
        return card;
    }
}
