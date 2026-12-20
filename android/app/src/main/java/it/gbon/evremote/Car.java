package it.gbon.evremote;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** Status und Fahrzeugbefehle, geteilt zwischen UI und ChargeGuard im Hintergrund. */
final class Car {
    interface Listener {
        void onChange();
    }

    static final int DEFAULT_LIMIT = 80;
    static final int LIMIT_MIN = 50, LIMIT_MAX = 100;

    private static final Map<String, String> CODES = new HashMap<>();
    static {
        CODES.put("0", "Abgeschlossen");
        CODES.put("1", "Abgeschlossen");
        CODES.put("300", "Fahrzeug hat nicht rechtzeitig geantwortet");
        CODES.put("422", "Datenschutzmodus im Fahrzeug aktiv");
        CODES.put("500", "Fahrzeug- oder Serverfehler");
        CODES.put("502", "Doppelter Befehl");
        CODES.put("506", "Mobilfunkanbieter nicht unterstützt");
        CODES.put("507", "Kein GPS-Empfang");
        CODES.put("timeout", "Zeitüberschreitung (keine Antwort)");
        CODES.put("failed", "Fehlgeschlagen");
        CODES.put("not_compatible", "Befehl mit diesem Fahrzeug nicht kompatibel");
    }

    private static Car instance;

    final Store s;
    final Api api;
    final Remote remote;
    final AppLog log;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    volatile JSONObject status;
    volatile int liveClima = -1;
    volatile long liveClimaAt;
    volatile Boolean liveLocked;
    volatile long liveLockedAt;
    volatile Boolean liveOn;
    volatile long liveOnAt;

    static synchronized Car get(Context c) {
        if (instance == null) instance = new Car(c.getApplicationContext());
        return instance;
    }

    private Car(Context c) {
        s = new Store(c);
        log = AppLog.get(c);
        Api.debug = log::debug;
        api = new Api(s);
        remote = new Remote(api, s);
        remote.debug = log::debug;
        remote.addListener(this::onEvent);
        try {
            String last = s.get("last_status");
            if (last != null) status = new JSONObject(last);
        } catch (Exception ignored) {
        }
    }

    void addListener(Listener l) {
        listeners.add(l);
    }

    void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void changed() {
        for (Listener l : listeners) l.onChange();
    }

    void notifyChanged() {
        changed();
    }

    // ---------------- Status ----------------

    JSONObject refreshStatus(boolean verbose) throws Exception {
        long t0 = System.currentTimeMillis();
        JSONObject st = api.status(s.get("vehicle_id"));
        status = st;
        s.put("last_status", st.toString());
        String msg = String.format(Locale.GERMANY, "Status aktualisiert (%.1f s)", (System.currentTimeMillis() - t0) / 1000.0);
        if (verbose) log.info(msg);
        else log.debug(msg);
        changed();
        return st;
    }

    /** Liest den Zeitstempel des letzten Akku-/Status-Updates vom Server. */
    private long statusTimestamp(JSONObject st) {
        if (st == null) return 0;
        JSONObject el = Status.electric(st);
        String ts = (el != null && el.has("updatedAt"))
                ? el.optString("updatedAt", null)
                : st.optString("updatedAt", null);
        return Status.parseTime(ts);
    }

    /**
     * Weckt das Auto auf und wartet, bis der Server einen neueren Zeitstempel
     * (Wachmeldung vom Auto) liefert oder das Timeout abläuft.
     */
    boolean wakeAndWaitForFreshStatus(long timeoutMs) throws Exception {
        long oldTs = statusTimestamp(status);
        log.info("Wecke Auto vor Ladeprüfung auf…");
        wake();

        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(5000);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
            try {
                JSONObject st = refreshStatus(false);
                long newTs = statusTimestamp(st);
                if (newTs > oldTs) {
                    log.info("Wachmeldung vom Server erhalten (Stand: " + Status.clock(newTs) + ")");
                    return true;
                }
            } catch (Exception e) {
                log.debug("Warte weiter auf Wachmeldung… (" + e.getMessage() + ")");
            }
        }
        log.info("Keine neue Wachmeldung innerhalb von " + (timeoutMs / 1000) + " s – nutze letzten bekannten Stand");
        return false;
    }

    private void onEvent(JSONObject e) {
        JSONObject p = e.optJSONObject("precond_state");
        if (p != null && p.has("status")) {
            int code = p.optInt("status", -1);
            if (code != liveClima) log.info("Fahrzeug-Event: Klima " + climaLabel(code).toLowerCase(Locale.GERMANY));
            liveClima = code;
            liveClimaAt = System.currentTimeMillis();
        }
        if (e.has("sev_state")) {
            int sev = e.optInt("sev_state", -1);
            Boolean on = sev == 1 || sev == 2 ? Boolean.TRUE : sev == 0 ? Boolean.FALSE : null;
            if (on != null) {
                liveOn = on;
                liveOnAt = System.currentTimeMillis();
            }
        }
        JSONObject d = e.optJSONObject("doors_state");
        if (d != null && d.has("doors_locking_state")) {
            int code = d.optInt("doors_locking_state", -1);
            Boolean locked = code == 1 || code == 7 ? Boolean.TRUE : code == 0 || code == 3 ? Boolean.FALSE : null;
            if (locked != null) {
                if (!locked.equals(liveLocked)) log.info("Fahrzeug-Event: " + (locked ? "verriegelt" : "entriegelt"));
                liveLocked = locked;
                liveLockedAt = System.currentTimeMillis();
            }
        }
        changed();
    }

    static String climaLabel(int code) {
        switch (code) {
            case 0: return "Aus";
            case 1: return "Aktiv";
            case 2: return "Beendet";
            default: return "Code " + code;
        }
    }

    Boolean locked() {
        if (liveLocked != null && liveLockedAt > Status.lockedAt(status)) return liveLocked;
        return Status.locked(status);
    }

    Boolean isOn() {
        JSONObject ign = status == null ? null : status.optJSONObject("ignition");
        long restAt = ign == null ? 0 : Status.parseTime(ign.optString("createdAt", null));
        if (liveOn != null && liveOnAt > restAt) return liveOn;
        if (ign == null || !ign.has("type")) return null;
        return !"Stop".equals(ign.optString("type"));
    }

    long lockedSince() {
        return liveLocked != null && liveLockedAt > Status.lockedAt(status) ? liveLockedAt : Status.lockedAt(status);
    }

    // ---------------- Befehle ----------------

    private void progress(String code, long sec) {
        String what;
        switch (code) {
            case "connected": what = "mit Befehlsserver verbunden"; break;
            case "900": what = "vom Server akzeptiert"; break;
            case "901": what = "wecke Fahrzeug auf…"; break;
            case "902": what = "Statusprüfung"; break;
            case "903": what = "an Fahrzeug weitergeleitet"; break;
            default: what = "Antwort " + code; break;
        }
        log.info("  +" + sec + " s  " + what);
    }

    static String describe(String service, Remote.Result r, boolean activate) {
        if (r.ok()) return "Abgeschlossen";
        int e = r.error();
        boolean precond = "/ThermalPrecond".equals(service);
        if (precond && activate && ("4".equals(r.code) || e == 4)) return "Fahrzeug entriegelt: Bitte abschließen";
        if (e >= 0 && precond) {
            String[] m = {"Fahrzeug eingeschaltet: Zum Klimatisieren ausschalten", "läuft bereits", "Kommunikationsfehler",
                    "Stopp abgebrochen: Fahrzeug ist an", "Klima war nicht aktiv"};
            if (e < m.length) return m[e] + " (Fehler " + e + ")";
        }
        if (e >= 0 && service.startsWith("/VehCharge") && !service.equals("/VehCharge/state")) {
            String[] m = {"Ladesystem im Standby", "Ladevorgang läuft bereits", "Kommunikationsfehler beim Laden", "Fahrzeug ist eingeschaltet"};
            if (e < m.length) return m[e] + " (Fehler " + e + ")";
        }
        String c = CODES.get(r.code);
        return (c != null ? c + " (Code " + r.code : "Code " + r.code) + (e >= 0 ? ", Fehler " + e : "") + (c != null ? ")" : "");
    }

    private static boolean retriable(Remote.Result r) {
        int e = r.error();
        if (e >= 0) return e == 2;
        return "timeout".equals(r.code) || "300".equals(r.code) || "500".equals(r.code) || "failed".equals(r.code);
    }

    void wake() throws Exception {
        if (Boolean.TRUE.equals(isOn())) {
            log.info("Aufwecken nicht nötig: Fahrzeug ist an");
            return;
        }
        if (!s.allow("wakeup", 6, 20 * 60 * 1000L)) {
            log.info("Aufwecken übersprungen: Limit (6× pro 20 min)");
            return;
        }
        log.info("Wecke Fahrzeug auf…");
        Remote.Result r = remote.send("/VehCharge/state", new JSONObject().put("action", "state"), 90, this::progress);
        log.info((r.ok() ? "Fahrzeug wach" : "Aufwecken: " + describe("/VehCharge/state", r, false)) + " (" + r.seconds + " s)");
    }

    private JSONObject programs() throws Exception {
        JSONObject out = new JSONObject();
        for (int i = 1; i <= 4; i++) {
            out.put("program" + i, new JSONObject().put("day", new JSONArray("[0,0,0,0,0,0,0]")).put("hour", 34).put("minute", 7).put("on", 0));
        }
        JSONObject ac = Status.aircon(status);
        JSONArray progs = ac == null ? null : ac.optJSONArray("programs");
        if (progs == null) return out;
        String[] days = {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
        for (int i = 0; i < progs.length(); i++) {
            JSONObject p = progs.optJSONObject(i);
            if (p == null) continue;
            JSONObject occ = p.optJSONObject("occurence");
            JSONArray day = occ == null ? null : occ.optJSONArray("day");
            int[] hm = Status.parsePt(p.optString("start", null));
            if (day == null || day.length() == 0 || hm == null) continue;
            JSONArray flags = new JSONArray();
            String list = day.toString();
            for (String d : days) flags.put(list.contains("\"" + d + "\"") ? 1 : 0);
            out.put("program" + p.optInt("slot"), new JSONObject().put("day", flags).put("hour", hm[0]).put("minute", hm[1])
                    .put("on", p.optBoolean("enabled") ? 1 : 0));
        }
        return out;
    }

    void climaOn() throws Exception {
        Double level = Status.level(status);
        if (level != null && level < 20 && !"InProgress".equals(Status.chargingStatus(status))) {
            log.info("Hinweis: Akku unter 20 % und nicht am Laden – Fahrzeug lehnt Klima evtl. ab");
        }
        if (Boolean.TRUE.equals(isOn())) {
            log.info("Hinweis: Fahrzeug ist eingeschaltet. Vorklimatisierung geht nur im ausgeschalteten Zustand.");
        }
        if (Boolean.FALSE.equals(locked())) {
            log.info("Hinweis: Fahrzeug ist entriegelt (" + Status.clock(lockedSince()) + "). Zum Klimatisieren abschließen.");
        }
        JSONObject params = new JSONObject().put("asap", "activate").put("programs", programs());
        for (int attempt = 1; attempt <= 3; attempt++) {
            if (attempt == 1) wake();
            log.info("Starte Vorklimatisierung" + (attempt > 1 ? " (Versuch " + attempt + "/3)" : "") + "…");
            long sentAt = System.currentTimeMillis();
            Remote.Result r = remote.send("/ThermalPrecond", params, 150, this::progress);
            if (r.ok() || r.error() == 1) {
                log.info((r.ok() ? "Befehl akzeptiert (" + r.seconds + " s)" : "Klima läuft bereits") + ". Warte auf Bestätigung…");
                boolean confirmed = liveClima == 1 && liveClimaAt >= sentAt;
                if (!confirmed) {
                    confirmed = remote.awaitEvent(e -> {
                        JSONObject p = e.optJSONObject("precond_state");
                        return p != null && p.optInt("status", -1) == 1;
                    }, 90) != null;
                }
                log.info(confirmed ? "Bestätigt: Vorklimatisierung aktiv"
                        : "Keine Bestätigung innerhalb von 90 s – Status später prüfen");
                return;
            }
            log.info("Fehlgeschlagen: " + describe("/ThermalPrecond", r, true) + " (" + r.seconds + " s)");
            if (!retriable(r)) return;
            if (attempt < 3) {
                log.info("Nächster Versuch in 20 Sekunden");
                Thread.sleep(20000);
            }
        }
        log.info("Vorklimatisierung nach 3 Versuchen fehlgeschlagen");
    }

    void climaOff() throws Exception {
        JSONObject params = new JSONObject().put("asap", "deactivate").put("programs", programs());
        for (int attempt = 1; attempt <= 2; attempt++) {
            log.info("Stoppe Vorklimatisierung…");
            Remote.Result r = remote.send("/ThermalPrecond", params, 150, this::progress);
            if (r.ok() || r.error() == 4) {
                log.info((r.ok() ? "Vorklimatisierung gestoppt" : "Klima war bereits aus") + " (" + r.seconds + " s)");
                return;
            }
            log.info("Fehlgeschlagen: " + describe("/ThermalPrecond", r, false) + " (" + r.seconds + " s)");
            if (!retriable(r)) return;
            wake();
        }
    }

    /** /VehCharge: "immediate" startet die Ladung, "delayed" pausiert/stoppt sie. */
    Remote.Result charge(boolean start, boolean withWake) throws Exception {
        JSONObject chg = Status.charging(status);
        int[] hm = chg == null ? null : Status.parsePt(chg.optString("nextDelayedTime", null));
        if (hm == null) {
            log.info("Zeitplan-Info fehlt: Bitte zuerst Status aktualisieren");
            return null;
        }
        if (start) {
            s.putBool("charge_manual_allowed", true);
            s.putBool("auto_paused_on_plug", false);
            s.putBool("limit_stop_sent", false);
        } else if (withWake) {
            s.putBool("charge_manual_allowed", false);
        }
        JSONObject params = new JSONObject()
                .put("program", new JSONObject().put("hour", hm[0]).put("minute", hm[1]))
                .put("type", start ? "immediate" : "delayed");
        if (withWake) wake();
        log.info(start ? "Starte Ladevorgang…" : "Stoppe Ladevorgang…");
        Remote.Result r = remote.send("/VehCharge", params, 150, this::progress);
        log.info((r.ok() ? (start ? "Ladevorgang gestartet" : "Ladevorgang gestoppt") : "Fehlgeschlagen: " + describe("/VehCharge", r, false))
                + " (" + r.seconds + " s)");
        changed();
        return r;
    }

    // ---------------- ABRP ----------------

    static boolean abrpAvailable() {
        return !BuildConfig.ABRP_API_KEY.isEmpty();
    }

    boolean abrpOn() {
        String t = s.get("abrp_token");
        return abrpAvailable() && s.getBool("abrp_on", false) && t != null && !t.trim().isEmpty();
    }

    JSONObject abrpTelemetry() throws Exception {
        JSONObject st = status;
        JSONObject t = new JSONObject();
        if (st == null) return t;
        JSONObject el = Status.electric(st), chg = Status.charging(st);
        long at = Status.parseTime(el != null && el.has("updatedAt") ? el.optString("updatedAt") : st.optString("updatedAt", null));
        double[] pos = Status.position(st);
        if (at <= 0) at = System.currentTimeMillis();
        t.put("utc", at / 1000);
        if (el != null && el.has("level")) t.put("soc", el.optDouble("level"));
        if (el != null && el.has("autonomy")) t.put("est_battery_range", el.optDouble("autonomy"));
        boolean charging = chg != null && "InProgress".equals(chg.optString("status"));
        t.put("is_charging", charging);
        t.put("is_dcfc", charging && "Quick".equals(chg.optString("chargingMode")));
        JSONObject ign = st.optJSONObject("ignition");
        t.put("is_parked", ign != null && "Stop".equals(ign.optString("type")));
        long fresh = 30 * 60_000L;
        JSONObject kin = st.optJSONObject("kinetic");
        long kinAt = kin == null ? 0 : Status.parseTime(kin.optString("createdAt", null));
        if (kin != null && kin.has("speed") && at - kinAt < fresh) t.put("speed", kin.optDouble("speed"));
        if (pos != null && at - (long) pos[2] < fresh) {
            t.put("lat", pos[0]);
            t.put("lon", pos[1]);
            JSONObject lp = st.optJSONObject("lastPosition");
            JSONArray c = lp.getJSONObject("geometry").getJSONArray("coordinates");
            if (c.length() >= 3) t.put("elevation", c.optDouble(2));
            JSONObject props = lp.optJSONObject("properties");
            if (props != null && props.has("heading")) t.put("heading", props.optDouble("heading"));
        }
        JSONObject env = st.optJSONObject("environment");
        JSONObject air = env == null ? null : env.optJSONObject("air");
        if (air != null && air.has("temp")) t.put("ext_temp", air.optDouble("temp"));
        JSONObject odo = st.optJSONObject("odometer");
        if (odo != null && odo.has("mileage")) t.put("odometer", odo.optDouble("mileage"));
        JSONObject ext = el == null ? null : el.optJSONObject("extension");
        JSONObject elx = ext == null ? null : ext.optJSONObject("electric");
        JSONObject bat = elx == null ? null : elx.optJSONObject("battery");
        JSONObject health = bat == null ? null : bat.optJSONObject("health");
        if (health != null && health.has("capacity")) t.put("soh", health.optDouble("capacity"));
        else if (health != null && health.has("resistance")) t.put("soh", health.optDouble("resistance"));
        return t;
    }

    boolean sendAbrp() {
        if (!abrpOn() || status == null) return false;
        try {
            JSONObject tlm = abrpTelemetry();
            if (!tlm.has("soc")) return false;
            String url = "https://api.iternio.com/1/tlm/send?api_key=" + java.net.URLEncoder.encode(BuildConfig.ABRP_API_KEY, "UTF-8")
                    + "&token=" + java.net.URLEncoder.encode(s.get("abrp_token").trim(), "UTF-8")
                    + "&tlm=" + java.net.URLEncoder.encode(tlm.toString(), "UTF-8");
            String resp = Api.http("POST", url, new HashMap<>(), "");
            boolean ok = "ok".equals(new JSONObject(resp).optString("status"));
            log.debug("ABRP <- " + resp + " für " + tlm);
            if (!ok) log.info("ABRP hat Daten abgelehnt: " + resp);
            s.putLong("abrp_last", System.currentTimeMillis());
            s.putLong("abrp_last_data", tlm.optLong("utc") * 1000);
            s.put("abrp_last_result", ok ? "OK" : "Fehler");
            changed();
            return ok;
        } catch (Exception e) {
            String m = String.valueOf(e.getMessage());
            log.info("ABRP-Versand fehlgeschlagen: " + (m.contains("Unauthorized Token") ? "ABRP-Token ungültig" : m));
            s.putLong("abrp_last", System.currentTimeMillis());
            s.put("abrp_last_result", "Fehler");
            changed();
            return false;
        }
    }

    // ---------------- Ladelimit & Sofortladen verhindern ----------------

    int limit() {
        return (int) s.getLong("charge_limit", DEFAULT_LIMIT);
    }

    boolean limitOn() {
        return s.getBool("charge_limit_on", true);
    }

    boolean preventImmediateOn() {
        return s.getBool("prevent_immediate_charge", false);
    }

    boolean guardActive() {
        return limitOn() || preventImmediateOn();
    }

    String chargeGuardDescription() {
        JSONObject chg = Status.charging(status);
        boolean plugged = chg != null && chg.optBoolean("plugged", false);
        String stt = chg == null ? "" : chg.optString("status", "");
        Double level = Status.level(status);

        if (!guardActive()) {
            return "Ausgeschaltet – Fahrzeug lädt ohne Begrenzung bis 100 %.";
        }
        if ("Partial".equals(chg != null ? chg.optString("type") : "")) {
            return "Fahrzeug-eigenes 80 %-Limit ist aktiv.";
        }
        if (s.getBool("auto_paused_on_plug", false) && plugged && !"InProgress".equals(stt)) {
            return "Ladung nach Einstecken pausiert. Tippe auf „Laden starten“, um sie freizugeben.";
        }
        if (s.getBool("limit_stop_sent", false) && plugged && !"InProgress".equals(stt)) {
            return "Limit von " + limit() + " % erreicht – Ladevorgang wurde gestoppt.";
        }
        if ("InProgress".equals(stt) && level != null && limitOn()) {
            return "Aktiv: Stoppt automatisch bei " + limit() + " % (aktuell " + Math.round(level) + " %).";
        }
        if (!plugged) {
            String p = limitOn() ? "Stopp bei " + limit() + " %" : "Kein festes Limit";
            String sText = preventImmediateOn() ? " + Sofortladen verhindern" : "";
            return "Bereit (" + p + sText + "). Kabel nicht eingesteckt.";
        }
        return "Wächter aktiv – überwacht den Ladevorgang im Hintergrund.";
    }

    synchronized String enforceLimit() throws Exception {
        if (guardActive()) {
            wakeAndWaitForFreshStatus(90_000L);
        }

        JSONObject st = status;
        JSONObject chg = Status.charging(st);
        if (chg == null) return "Ladestatus unbekannt";
        if ("Partial".equals(chg.optString("type"))) return "80%-Limit des Autos aktiv";

        boolean plugged = chg.optBoolean("plugged", false);
        boolean charging = "InProgress".equals(chg.optString("status"));

        if (!plugged) {
            s.putBool("limit_stop_sent", false);
            s.putBool("charge_manual_allowed", false);
            s.putBool("auto_paused_on_plug", false);
            return "nicht angeschlossen";
        }

        if (charging && preventImmediateOn() && !s.getBool("charge_manual_allowed", false)) {
            if (Status.parsePt(chg.optString("nextDelayedTime", null)) == null) {
                return "Sofortladen erkannt, aber Zeitplan-Info fehlt";
            }
            log.info("Sofortladen verhindern: Stoppe automatisch gestartete Ladung…");
            Remote.Result r = charge(false, false);
            if (r != null && r.ok()) {
                s.putBool("auto_paused_on_plug", true);
                return "Ladung nach Einstecken pausiert";
            }
            return "Pausieren nach Einstecken fehlgeschlagen";
        }

        if (!charging) {
            return s.getBool("auto_paused_on_plug", false) ? "pausiert (wartet auf Start)" : "lädt nicht";
        }

        if (s.getBool("limit_stop_sent", false)) return "Stopp bei Limit bereits gesendet";
        Double level = Status.level(st);
        if (!limitOn() || level == null) return "lädt";
        if ((int) Math.floor(level) < limit()) return "lädt, unter Limit (" + limit() + " %)";
        if (Status.parsePt(chg.optString("nextDelayedTime", null)) == null) return "Limit erreicht, Zeitplan-Info fehlt";

        log.info("Ladelimit " + limit() + " % erreicht (Akku " + Math.round(level) + " %)");
        Remote.Result r = charge(false, false);
        if (r != null && r.ok()) {
            s.putBool("limit_stop_sent", true);
            return "Ladung bei Limit gestoppt";
        }
        log.info("Neuer Versuch beim nächsten Intervall");
        return "Stopp bei Limit fehlgeschlagen";
    }
}
