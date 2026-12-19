package it.gbon.evremote;

import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Kurzer Hintergrund-Service: Status lesen, Ladelimit & Sofortladen-Sperre anwenden, nächsten Check planen. */
public class ChargeGuardService extends Service {
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ChargeGuard.createChannel(this);
        android.app.Notification n = ChargeGuard.notification(this, "EV Remote", "Prüfe Ladestatus…");
        if (Build.VERSION.SDK_INT >= 34) startForeground(ChargeGuard.NOTIF_RUNNING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(ChargeGuard.NOTIF_RUNNING, n);

        new Thread(() -> {
            Car car = Car.get(this);
            long delay = 15 * 60_000L;
            String summary;
            try {
                car.refreshStatus(false);
                car.sendAbrp();
                summary = car.enforceLimit();
                delay = ChargeGuard.nextDelayMs(car);
            } catch (Exception e) {
                summary = "Prüfung fehlgeschlagen";
                car.log.debug("Ladewächter fehlgeschlagen: " + e);
            }
            if (car.guardActive()) ChargeGuard.schedule(this, delay);
            car.log.debug("Ladewächter: " + summary + ", nächster Check in " + delay / 60_000 + " min");
            stopForeground(STOP_FOREGROUND_REMOVE);
            ChargeGuard.showSummary(this, car, summary, delay);
            stopSelf(startId);
        }).start();
        return START_NOT_STICKY;
    }
}
