package it.gbon.evremote;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int REQ_LOGIN = 1;
    // Modernes Dark-Theme-Farbschema
    private static final int BG = Color.parseColor("#0F172A");
    private static final int CARD = Color.parseColor("#1E293B");
    private static final int CARD_ALT = Color.parseColor("#273549");
    private static final int ACCENT = Color.parseColor("#2DD4BF");
    private static final int ACCENT_GREEN = Color.parseColor("#10B981");
    private static final int TEXT = Color.parseColor("#F8FAFC");
    private static final int MUTED = Color.parseColor("#94A3B8");
    private static final int BORDER = Color.parseColor("#334155");

    private interface Task {
        void run() throws Exception;
    }

    private Car car;
    private Store s;
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean busy;

    private TextView subtitle, heroSoc, heroRange, heroState, logView, limitValue, guardDesc, position, abrpStatus;
    private ProgressBar socBar;
    private Button tripBtn, loginBtn, activateBtn, refreshBtn;
    private EditText abrpToken;
    private Switch abrpSwitch, limitSwitch, preventImmediateSwitch;
    private SeekBar limitBar;
    private ImageView car_image;
    private LinearLayout setupBox;
    private final List<Button> commandButtons = new ArrayList<>();
    private final Map<String, TextView> values = new LinkedHashMap<>();

    private final Car.Listener carListener = () -> ui.post(this::renderStatus);
    private final AppLog.Listener logListener = () -> ui.post(this::renderLog);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        car = Car.get(this);
        s = car.s;
        buildUi();
        render();
        renderLog();
        showPicture();
        car.addListener(carListener);
        car.log.addListener(logListener);
        if (s.loggedIn()) run(this::refreshAndEnforce);
    }

    @Override
    protected void onResume() {
        super.onResume();
        connectLive();
        ChargeGuard.ensureScheduled(this, false);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        car.removeListener(carListener);
        car.log.removeListener(logListener);
        bg.shutdownNow();
    }

    private void connectLive() {
        if (!s.loggedIn() || !s.remoteReady()) return;
        new Thread(() -> {
            try {
                car.remote.ensureConnected();
            } catch (Exception e) {
                car.log.info("Live-Events nicht verfügbar: " + friendly(e));
            }
        }).start();
    }

    private void refreshAndEnforce() throws Exception {
        car.refreshStatus(true);
        car.sendAbrp();
        if (s.remoteReady()) {
            String r = car.enforceLimit();
            car.log.debug("Ladewächter: " + r);
        }
    }

    // ---------------- UI-Helfer ----------------

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int color, int radiusDp, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) g.setStroke(dp(1), strokeColor);
        return g;
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        return rounded(color, radiusDp, 0);
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(rounded(CARD, 18, BORDER));
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        parent.addView(c, lp);
        return c;
    }

    private TextView text(String t, int sp, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(sp);
        v.setTextColor(color);
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        return v;
    }

    private Button button(String label, int bg, int fg, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(fg);
        b.setBackground(rounded(bg, 12));
        b.setOnClickListener(l);
        b.setMinHeight(dp(48));
        return b;
    }

    private LinearLayout row(LinearLayout parent, int topMargin) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topMargin;
        parent.addView(r, lp);
        return r;
    }

    private void addWeighted(LinearLayout r, View v, boolean gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        if (gap) lp.leftMargin = dp(8);
        r.addView(v, lp);
    }

    private TextView addValue(LinearLayout r, String key, String label, boolean gap) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setBackground(rounded(CARD_ALT, 12));
        cell.setPadding(dp(12), dp(10), dp(12), dp(10));
        cell.addView(text(label, 12, MUTED, false));
        TextView v = text("–", 16, TEXT, true);
        v.setPadding(0, dp(2), 0, 0);
        cell.addView(v);
        values.put(key, v);
        addWeighted(r, cell, gap);
        return v;
    }

    private void command(LinearLayout r, String label, int bg, int fg, boolean gap, View.OnClickListener l) {
        Button b = button(label, bg, fg, l);
        commandButtons.add(b);
        addWeighted(r, b, gap);
    }

    private TextView section(LinearLayout parent, String title, int topPadding) {
        TextView t = text(title, 15, ACCENT, true);
        t.setPadding(0, topPadding, 0, dp(4));
        parent.addView(t);
        return t;
    }

    // ---------------- UI Aufbau ----------------

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFitsSystemWindows(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(28));
        scroll.addView(root);

        // Kopfzeile
        root.addView(text("EV Remote", 26, TEXT, true));
        subtitle = text("", 13, MUTED, false);
        subtitle.setPadding(0, dp(2), 0, dp(10));
        root.addView(subtitle);

        // Einrichtung (falls noch nicht eingeloggt / SMS fehlt)
        setupBox = card(root);
        section(setupBox, "Einrichtung", 0);
        loginBtn = button("Mit " + BuildConfig.BRAND + " anmelden", ACCENT, Color.parseColor("#0F172A"),
                v -> startActivityForResult(new Intent(this, LoginActivity.class), REQ_LOGIN));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(8);
        setupBox.addView(loginBtn, blp);
        activateBtn = button("Fernsteuerung aktivieren (SMS)", ACCENT, Color.parseColor("#0F172A"), v -> activate());
        setupBox.addView(activateBtn, new LinearLayout.LayoutParams(blp));

        // Hero-Karte: Bild + Großer SoC + Fortschrittsbalken + Reichweite
        LinearLayout hero = card(root);
        car_image = new ImageView(this);
        car_image.setAdjustViewBounds(true);
        car_image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams carLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150));
        carLp.bottomMargin = dp(8);
        hero.addView(car_image, carLp);

        LinearLayout heroRow = row(hero, 0);
        heroSoc = text("– %", 38, TEXT, true);
        heroRow.addView(heroSoc);
        LinearLayout heroRight = new LinearLayout(this);
        heroRight.setOrientation(LinearLayout.VERTICAL);
        heroRight.setGravity(Gravity.END);
        heroRange = text("– km", 20, ACCENT, true);
        heroState = text("Kein Status geladen", 13, MUTED, false);
        heroRight.addView(heroRange);
        heroRight.addView(heroState);
        addWeighted(heroRow, heroRight, true);

        socBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        socBar.setMax(100);
        socBar.setProgress(0);
        socBar.getProgressDrawable().setColorFilter(ACCENT, android.graphics.PorterDuff.Mode.SRC_IN);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(12));
        barLp.topMargin = dp(10);
        hero.addView(socBar, barLp);

        // Status-Kacheln
        LinearLayout st = card(root);
        LinearLayout r1 = row(st, 0);
        addValue(r1, "plugged", "Ladekabel", false);
        addValue(r1, "clima", "Klima", true);
        LinearLayout r2 = row(st, dp(8));
        addValue(r2, "doors", "Türen", false);
        addValue(r2, "temp", "Außentemperatur", true);
        LinearLayout r3 = row(st, dp(8));
        addValue(r3, "mileage", "Kilometerstand", false);
        position = addValue(r3, "position", "Standort", true);
        position.setOnClickListener(v -> openMap());
        LinearLayout r4 = row(st, dp(8));
        addValue(r4, "updated", "Letztes Update", false);
        addValue(r4, "charging", "Ladestatus", true);

        // Steuerung: Laden & Klima
        LinearLayout cmd = card(root);
        section(cmd, "Schnellsteuerung", 0);
        LinearLayout c1 = row(cmd, dp(6));
        command(c1, "Laden starten", ACCENT_GREEN, Color.WHITE, false, v -> run(() -> car.charge(true, true)));
        command(c1, "Laden stoppen", CARD_ALT, TEXT, true, v -> run(() -> car.charge(false, true)));
        LinearLayout c2 = row(cmd, dp(8));
        command(c2, "Klima an", ACCENT, Color.parseColor("#0F172A"), false, v -> run(car::climaOn));
        command(c2, "Klima aus", CARD_ALT, TEXT, true, v -> run(car::climaOff));
        LinearLayout c3 = row(cmd, dp(8));
        command(c3, "Auto aufwecken", CARD_ALT, TEXT, false, v -> run(car::wake));
        refreshBtn = button("Aktualisieren", CARD_ALT, TEXT, v -> run(this::refreshAndEnforce));
        addWeighted(c3, refreshBtn, true);

        // Ladewächter-Karte (Ladelimit + Sofortladen verhindern)
        LinearLayout limitCard = card(root);
        section(limitCard, "Ladelimit & Einstecken", 0);
        buildLimit(limitCard);

        // ABRP
        buildAbrp(root);

        // Weitere Fahrzeugdaten
        LinearLayout more = card(root);
        section(more, "Weitere Fahrzeugdaten", 0);
        LinearLayout m1 = row(more, dp(6));
        addValue(m1, "moving", "In Bewegung", false);
        addValue(m1, "speed", "Geschwindigkeit", true);
        LinearLayout m2 = row(more, dp(8));
        addValue(m2, "engine", "Zündung", false);
        addValue(m2, "battery12", "12V-Batterie", true);
        LinearLayout m3 = row(more, dp(8));
        addValue(m3, "soh_capacity", "SoH Kapazität", false);
        addValue(m3, "soh_resistance", "SoH Widerstand", true);

        // Aktivitätsprotokoll
        LinearLayout lg = card(root);
        LinearLayout lh = row(lg, 0);
        addWeighted(lh, text("Aktivität", 15, ACCENT, true), false);
        TextView export = text("Log teilen", 14, TEXT, true);
        export.setPadding(dp(8), dp(4), 0, dp(4));
        export.setOnClickListener(v -> exportLogs());
        lh.addView(export);
        logView = text("", 11, MUTED, false);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setPadding(0, dp(8), 0, 0);
        lg.addView(logView);

        TextView logout = text("Vom Konto abmelden", 14, MUTED, false);
        logout.setGravity(Gravity.CENTER);
        logout.setPadding(0, dp(10), 0, dp(8));
        logout.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage("Wirklich abmelden? Login und SMS-Aktivierung müssen danach neu durchgeführt werden.")
                .setPositiveButton("Abmelden", (d, w) -> logout())
                .setNegativeButton("Abbrechen", null).show());
        root.addView(logout);

        TextView about = text("Info & Lizenzen", 13, MUTED, false);
        about.setGravity(Gravity.CENTER);
        about.setPadding(0, 0, 0, dp(8));
        about.setOnClickListener(v -> showAbout());
        root.addView(about);

        setContentView(scroll);
    }

    private void buildLimit(LinearLayout card) {
        // Klartext-Statuszeile
        guardDesc = text(car.chargeGuardDescription(), 13, TEXT, false);
        guardDesc.setBackground(rounded(CARD_ALT, 10));
        guardDesc.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(4);
        dlp.bottomMargin = dp(10);
        card.addView(guardDesc, dlp);

        // Ziel-Ladestand + Schieberegler
        LinearLayout r = row(card, 0);
        addWeighted(r, text("Laden stoppen bei:", 14, MUTED, false), false);
        limitValue = text(car.limit() + " %", 20, ACCENT, true);
        r.addView(limitValue);

        limitBar = new SeekBar(this);
        limitBar.setMax(Car.LIMIT_MAX - Car.LIMIT_MIN);
        limitBar.setProgress(Math.max(0, Math.min(Car.LIMIT_MAX - Car.LIMIT_MIN, car.limit() - Car.LIMIT_MIN)));
        limitBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int p, boolean fromUser) {
                limitValue.setText((p + Car.LIMIT_MIN) + " %");
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {}

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                setLimit(bar.getProgress() + Car.LIMIT_MIN);
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        card.addView(limitBar, lp);

        // Preset-Chips (70 / 80 / 90 / 100 %)
        LinearLayout presets = row(card, dp(6));
        int[] vals = {70, 80, 90, 100};
        for (int i = 0; i < vals.length; i++) {
            final int v = vals[i];
            Button pb = button(v + " %", CARD_ALT, TEXT, view -> setLimit(v));
            pb.setMinHeight(dp(38));
            pb.setTextSize(13);
            addWeighted(presets, pb, i > 0);
        }

        // Schalter 1: Ladelimit aktivieren
        limitSwitch = new Switch(this);
        limitSwitch.setText("Ladelimit automatisch überwachen");
        limitSwitch.setTextColor(TEXT);
        limitSwitch.setTextSize(15);
        limitSwitch.setChecked(car.limitOn());
        limitSwitch.setPadding(0, dp(14), 0, dp(4));
        limitSwitch.setOnCheckedChangeListener((b, on) -> {
            s.putBool("charge_limit_on", on);
            car.log.info(on ? "Ladelimit aktiviert (" + car.limit() + " %)" : "Ladelimit deaktiviert");
            updateGuardScheduling();
        });
        card.addView(limitSwitch);

        // Schalter 2: Sofortladen nach dem Einstecken verhindern
        preventImmediateSwitch = new Switch(this);
        preventImmediateSwitch.setText("Sofortladen nach Einstecken verhindern");
        preventImmediateSwitch.setTextColor(TEXT);
        preventImmediateSwitch.setTextSize(15);
        preventImmediateSwitch.setChecked(car.preventImmediateOn());
        preventImmediateSwitch.setPadding(0, dp(10), 0, dp(4));
        preventImmediateSwitch.setOnCheckedChangeListener((b, on) -> {
            s.putBool("prevent_immediate_charge", on);
            if (!on) s.putBool("auto_paused_on_plug", false);
            car.log.info(on ? "Sofortladen-Sperre aktiviert" : "Sofortladen-Sperre deaktiviert");
            updateGuardScheduling();
        });
        card.addView(preventImmediateSwitch);

        card.addView(text("Hinweis: Startet die Ladung nach dem Einstecken von selbst, pausiert die App sie beim nächsten Check – bis du oben auf „Laden starten“ tippst.", 12, MUTED, false));
    }

    private void setLimit(int v) {
        s.putLong("charge_limit", v);
        s.putBool("limit_stop_sent", false);
        limitBar.setProgress(Math.max(0, Math.min(Car.LIMIT_MAX - Car.LIMIT_MIN, v - Car.LIMIT_MIN)));
        limitValue.setText(v + " %");
        car.log.info("Ladelimit auf " + v + " % gesetzt");
        renderStatus();
    }

    private void updateGuardScheduling() {
        if (car.guardActive()) {
            askBackgroundPermissions();
            ChargeGuard.ensureScheduled(this, true);
        } else {
            ChargeGuard.cancel(this);
        }
        renderStatus();
    }

    private void buildAbrp(LinearLayout root) {
        LinearLayout ab = card(root);
        section(ab, "ABRP – A Better Routeplanner", 0);
        abrpToken = new EditText(this);
        abrpToken.setHint("ABRP-Token (Generic)");
        abrpToken.setHintTextColor(MUTED);
        abrpToken.setTextColor(TEXT);
        abrpToken.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        abrpToken.setSingleLine(true);
        if (s.get("abrp_token") != null) abrpToken.setText(s.get("abrp_token"));
        ab.addView(abrpToken);

        abrpSwitch = new Switch(this);
        abrpSwitch.setText("Daten bei jedem Update an ABRP senden");
        abrpSwitch.setTextColor(TEXT);
        abrpSwitch.setTextSize(14);
        abrpSwitch.setChecked(s.getBool("abrp_on", false));
        abrpSwitch.setOnCheckedChangeListener((b, on) -> {
            saveAbrpToken();
            if (on && (s.get("abrp_token") == null || s.get("abrp_token").isEmpty())) {
                car.log.info("Bitte zuerst ABRP-Token eingeben");
                b.setChecked(false);
                return;
            }
            s.putBool("abrp_on", on);
            car.log.info(on ? "ABRP-Versand aktiviert" : "ABRP-Versand deaktiviert");
            if (on) run(() -> {
                car.refreshStatus(false);
                car.log.info(car.sendAbrp() ? "Erster ABRP-Versand erfolgreich" : "Erster ABRP-Versand fehlgeschlagen");
            });
            else if (TripService.running) TripService.stop(this);
        });
        ab.addView(abrpSwitch);

        tripBtn = button("Reisemodus starten", CARD_ALT, TEXT, v -> {
            if (TripService.running) {
                TripService.stop(this);
                return;
            }
            saveAbrpToken();
            if (!car.abrpOn()) {
                car.log.info("Für den Reisemodus Token eingeben und ABRP aktivieren");
                return;
            }
            askBackgroundPermissions();
            TripService.start(this);
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(8);
        ab.addView(tripBtn, blp);

        abrpStatus = text("", 12, MUTED, false);
        abrpStatus.setPadding(0, dp(6), 0, 0);
        ab.addView(abrpStatus);
        if (!Car.abrpAvailable()) {
            abrpToken.setEnabled(false);
            abrpSwitch.setEnabled(false);
            tripBtn.setEnabled(false);
            tripBtn.setAlpha(0.4f);
            ab.addView(text("ABRP in diesem Build nicht verfügbar (API-Key fehlt).", 12, MUTED, true));
        }
    }

    private void saveAbrpToken() {
        s.put("abrp_token", abrpToken.getText().toString().trim());
    }

    private void askBackgroundPermissions() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
        }
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (!pm.isIgnoringBatteryOptimizations(getPackageName())) {
            new AlertDialog.Builder(this)
                    .setTitle("Hintergrundbetrieb erlauben")
                    .setMessage("Damit der Ladewächter auch bei gesperrtem Bildschirm zuverlässig stoppt, schließe die App bitte von der Akku-Optimierung aus.")
                    .setPositiveButton("Weiter", (d, w) -> {
                        try {
                            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
                        } catch (Exception e) {
                            car.log.info("Einstellungen → Apps → EV Remote → Akku → „Uneingeschränkt“");
                        }
                    })
                    .setNegativeButton("Später", null)
                    .show();
        }
    }

    private void render() {
        boolean logged = s.loggedIn();
        boolean remoteOk = logged && s.remoteReady();
        subtitle.setText(logged ? (s.get("brand") != null ? s.get("brand") + " · " : "") + "FIN " + s.get("vin") : "Nicht verbunden");
        setupBox.setVisibility(remoteOk ? View.GONE : View.VISIBLE);
        loginBtn.setVisibility(logged ? View.GONE : View.VISIBLE);
        activateBtn.setVisibility(logged && !remoteOk ? View.VISIBLE : View.GONE);
        for (Button b : commandButtons) {
            b.setEnabled(remoteOk && !busy);
            b.setAlpha(remoteOk && !busy ? 1f : 0.4f);
        }
        refreshBtn.setEnabled(logged && !busy);
        refreshBtn.setAlpha(logged && !busy ? 1f : 0.4f);
        renderStatus();
    }

    private void renderLog() {
        logView.setText(String.join("\n", car.log.recent()));
    }

    private void renderStatus() {
        guardDesc.setText(car.chargeGuardDescription());
        tripBtn.setText(TripService.running ? "Reisemodus stoppen" : "Reisemodus starten");
        tripBtn.setBackground(rounded(TripService.running ? ACCENT : CARD_ALT, 12));
        tripBtn.setTextColor(TripService.running ? Color.parseColor("#0F172A") : TEXT);

        long last = s.getLong("abrp_last");
        long data = s.getLong("abrp_last_data");
        abrpStatus.setText(last > 0 ? "Zuletzt gesendet: " + Status.clock(last) + " · " + s.get("abrp_last_result")
                + (data > 0 ? " · Fahrzeugdaten von " + Status.clock(data) : "") : "Noch kein Versand");

        JSONObject st = car.status;
        if (st == null) return;
        JSONObject el = Status.electric(st), chg = Status.charging(st), ac = Status.aircon(st);
        if (el != null) {
            if (el.has("level")) {
                int pct = (int) Math.round(el.optDouble("level"));
                heroSoc.setText(pct + " %");
                socBar.setProgress(pct);
            }
            if (el.has("autonomy")) heroRange.setText(Math.round(el.optDouble("autonomy")) + " km");
        }
        if (chg != null) {
            String stt = chg.optString("status", "");
            String lbl = label(stt, "InProgress", "Lädt", "Stopped", "Gestoppt", "Finished", "Fertig",
                    "Disconnected", "Nicht verbunden", "Failure", "Fehler");
            int[] rem = Status.parsePt(chg.optString("remainingTime", null));
            if ("InProgress".equals(stt) && rem != null) lbl += " (" + rem[0] + "h " + rem[1] + "m)";
            if ("Partial".equals(chg.optString("type"))) lbl += " · 80%-Limit";
            set("charging", lbl);
            heroState.setText(lbl);
            if (chg.has("plugged")) set("plugged", chg.optBoolean("plugged") ? "Eingesteckt" : "Nicht eingesteckt");
        }
        long restAt = ac == null ? 0 : Status.parseTime(ac.optString("createdAt", st.optString("updatedAt", null)));
        if (car.liveClima >= 0 && car.liveClimaAt > restAt) {
            set("clima", Car.climaLabel(car.liveClima) + " · " + Status.clock(car.liveClimaAt));
        } else if (ac != null) {
            String l = label(ac.optString("status", ""), "Enabled", "Aktiv", "Disabled", "Aus", "Finished", "Beendet");
            set("clima", restAt > 0 ? l + " · " + Status.clock(restAt) : l);
        }
        Boolean locked = car.locked();
        List<String> open = Status.openDoors(st);
        String doors = locked == null ? "–" : locked ? "Verriegelt" : "Entriegelt";
        if (!open.isEmpty()) doors += " · offen: " + String.join(", ", open);
        set("doors", doors);
        double[] pos = Status.position(st);
        set("position", pos == null ? "–" : "Karte öffnen");
        position.setTextColor(pos == null ? TEXT : ACCENT);
        JSONObject air = st.optJSONObject("environment") == null ? null : st.optJSONObject("environment").optJSONObject("air");
        if (air != null && air.has("temp")) set("temp", Math.round(air.optDouble("temp")) + " °C");
        JSONObject odo = st.optJSONObject("odometer");
        if (odo != null && odo.has("mileage")) set("mileage", String.format(Locale.GERMANY, "%,d km", Math.round(odo.optDouble("mileage"))));
        JSONObject kin = st.optJSONObject("kinetic");
        if (kin != null) {
            long at = Status.parseTime(kin.optString("createdAt", null));
            if (kin.has("moving")) set("moving", (kin.optBoolean("moving") ? "Ja" : "Nein") + (at > 0 ? " · " + Status.clock(at) : ""));
            if (kin.has("speed")) set("speed", Math.round(kin.optDouble("speed")) + " km/h");
        }
        JSONObject ign = st.optJSONObject("ignition");
        if (ign != null && ign.has("type")) {
            set("engine", label(ign.optString("type"), "StartUp", "An", "Stop", "Aus", "Start", "Startet"));
        }
        JSONObject b12 = st.optJSONObject("battery");
        if (b12 != null && b12.has("voltage")) set("battery12", Math.round(b12.optDouble("voltage")) + " %");
        JSONObject ext = el == null ? null : el.optJSONObject("extension");
        JSONObject elx = ext == null ? null : ext.optJSONObject("electric");
        JSONObject bat = elx == null ? null : elx.optJSONObject("battery");
        JSONObject health = bat == null ? null : bat.optJSONObject("health");
        if (health != null) {
            if (health.has("capacity")) set("soh_capacity", Math.round(health.optDouble("capacity")) + " %");
            if (health.has("resistance")) set("soh_resistance", Math.round(health.optDouble("resistance")) + " %");
        }
        long upd = Status.parseTime(el != null && el.has("updatedAt") ? el.optString("updatedAt") : st.optString("updatedAt", null));
        if (upd > 0) set("updated", Status.clock(upd));
    }

    private void set(String key, String v) {
        TextView t = values.get(key);
        if (t != null) t.setText(v);
    }

    private static String label(String value, String... pairs) {
        for (int i = 0; i + 1 < pairs.length; i += 2) if (pairs[i].equals(value)) return pairs[i + 1];
        return value.isEmpty() ? "–" : value;
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            car.log.info("Keine App zum Öffnen von " + url);
        }
    }

    private void showAbout() {
        new AlertDialog.Builder(this)
                .setTitle("EV Remote " + BuildConfig.VERSION_NAME)
                .setMessage("Unabhängige Open-Source-App (GPL-3.0) für Stellantis-Elektrofahrzeuge.\n\n"
                        + "Basiert auf psa_car_controller (Florian Bezannier) und homeassistant-stellantis-vehicles (Andrea De Giovine).")
                .setPositiveButton("Schließen", null)
                .setNeutralButton("Quellcode", (d, w) -> openUrl(BuildConfig.SOURCE_URL))
                .show();
    }

    private void openMap() {
        double[] pos = Status.position(car.status);
        if (pos == null) return;
        String geo = String.format(Locale.ROOT, "geo:%f,%f?q=%f,%f(EV Remote)", pos[0], pos[1], pos[0], pos[1]);
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(geo)));
        } catch (Exception e) {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(String.format(Locale.ROOT,
                    "https://www.google.com/maps/search/?api=1&query=%f,%f", pos[0], pos[1]))));
        }
    }

    private void exportLogs() {
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "EV Remote Log " + BuildConfig.VERSION_NAME)
                .putExtra(Intent.EXTRA_TEXT, car.log.export(s));
        startActivity(Intent.createChooser(send, "Log teilen"));
    }

    private void run(Task t) {
        if (busy) return;
        busy = true;
        render();
        bg.execute(() -> {
            try {
                t.run();
            } catch (Api.NeedsSetup e) {
                car.log.info(e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                car.log.info("Fehler: " + friendly(e));
            } finally {
                ui.post(() -> {
                    busy = false;
                    render();
                });
            }
        });
    }

    private static String friendly(Exception e) {
        String m = String.valueOf(e.getMessage());
        if (m.contains("MAXNBTOOLS")) return "Zu viele Geräte im Konto registriert (MAXNBTOOLS)";
        if (m.contains("NOK_BLOCKED")) return "Aktivierung von Stellantis temporär gesperrt";
        if (e instanceof java.net.UnknownHostException) return "Keine Internetverbindung";
        return e.getClass().getSimpleName() + ": " + m;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_LOGIN || resultCode != RESULT_OK || data == null) return;
        String code = data.getStringExtra("code");
        run(() -> {
            car.log.info("Anmeldung läuft…");
            car.api.exchangeCode(code);
            car.api.loadAccount();
            car.log.info("Anmeldung erfolgreich");
            downloadPicture();
            car.refreshStatus(true);
        });
    }

    private void activate() {
        new AlertDialog.Builder(this)
                .setTitle("Fernsteuerung aktivieren")
                .setMessage("Stellantis sendet einen SMS-Code an die im " + BuildConfig.BRAND + "-Konto hinterlegte Nummer.")
                .setPositiveButton("SMS senden", (d, w) -> run(() -> {
                    car.api.requestSms();
                    car.log.info("SMS angefordert");
                    ui.post(this::askSmsAndPin);
                }))
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    private void askSmsAndPin() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        EditText sms = new EditText(this);
        sms.setHint("SMS-Code");
        sms.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText pin = new EditText(this);
        pin.setHint(BuildConfig.BRAND + "-PIN");
        pin.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        box.addView(sms);
        box.addView(pin);
        new AlertDialog.Builder(this)
                .setTitle("SMS-Code & PIN")
                .setView(box)
                .setCancelable(false)
                .setPositiveButton("Aktivieren", (d, w) -> {
                    String smsCode = sms.getText().toString().trim();
                    String pinCode = pin.getText().toString().trim();
                    run(() -> {
                        car.log.info("Aktivierung läuft…");
                        Otp o = Otp.create();
                        o.activate(smsCode, pinCode);
                        s.saveOtp(o);
                        car.api.mqttTokenWithOtp();
                        car.log.info("Fernsteuerung aktiv");
                        connectLive();
                        ui.post(() -> ChargeGuard.ensureScheduled(this, true));
                    });
                })
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    private void logout() {
        ChargeGuard.cancel(this);
        new Thread(car.remote::disconnect).start();
        s.clear();
        new File(getFilesDir(), "car.png").delete();
        car.status = null;
        for (TextView v : values.values()) v.setText("–");
        heroSoc.setText("– %");
        heroRange.setText("– km");
        socBar.setProgress(0);
        car_image.setImageDrawable(null);
        car.log.clear();
        render();
    }

    private void showPicture() {
        File f = new File(getFilesDir(), "car.png");
        if (f.exists()) car_image.setImageBitmap(BitmapFactory.decodeFile(f.getAbsolutePath()));
        else if (s.get("picture_url") != null) new Thread(() -> {
            try {
                downloadPicture();
            } catch (Exception ignored) {
            }
        }).start();
    }

    private void downloadPicture() throws Exception {
        String url = s.get("picture_url");
        if (url == null) return;
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        Bitmap bmp;
        try (InputStream in = c.getInputStream()) {
            bmp = BitmapFactory.decodeStream(in);
        } finally {
            c.disconnect();
        }
        if (bmp == null) return;
        try (FileOutputStream out = new FileOutputStream(new File(getFilesDir(), "car.png"))) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        ui.post(() -> car_image.setImageBitmap(bmp));
    }
}
