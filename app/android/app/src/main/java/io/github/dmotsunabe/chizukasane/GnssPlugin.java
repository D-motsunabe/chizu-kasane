package io.github.dmotsunabe.chizukasane;

import android.Manifest;
import android.content.Context;
import android.location.GnssStatus;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

/**
 * 見えている衛星の数・位置に使っている衛星の数・衛星の種類・電波の強さを、ページへ流す。
 * ブラウザでは取れない情報なので、アプリのときだけ使う。
 */
@CapacitorPlugin(
    name = "Gnss",
    permissions = {
        @Permission(alias = "location", strings = { Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION }),
        @Permission(alias = "notifications", strings = { "android.permission.POST_NOTIFICATIONS" })
    }
)
public class GnssPlugin extends Plugin {
    private LocationManager lm;
    private GnssStatus.Callback cb;

    @PluginMethod
    public void start(PluginCall call) {
        if (getPermissionState("location") != PermissionState.GRANTED) {
            requestPermissionForAlias("location", call, "afterLocation");
            return;
        }
        begin(call);
    }

    @PermissionCallback
    private void afterLocation(PluginCall call) {
        if (getPermissionState("location") == PermissionState.GRANTED) begin(call);
        else call.reject("位置情報が許されていない");
    }

    private void begin(PluginCall call) {
        if (cb != null) { call.resolve(); return; }
        lm = (LocationManager) getContext().getSystemService(Context.LOCATION_SERVICE);
        cb = new GnssStatus.Callback() {
            @Override
            public void onSatelliteStatusChanged(GnssStatus s) {
                int total = s.getSatelliteCount(), used = 0, cnt = 0;
                float sum = 0;
                JSObject all = new JSObject(), inFix = new JSObject();
                for (int i = 0; i < total; i++) {
                    String c = name(s.getConstellationType(i));
                    all.put(c, all.optInt(c, 0) + 1);
                    if (s.usedInFix(i)) {
                        used++;
                        inFix.put(c, inFix.optInt(c, 0) + 1);
                        sum += s.getCn0DbHz(i);
                        cnt++;
                    }
                }
                JSObject r = new JSObject();
                r.put("total", total);
                r.put("used", used);
                r.put("byConstellation", all);
                r.put("usedByConstellation", inFix);
                r.put("avgCn0", cnt > 0 ? Math.round(sum / cnt * 10) / 10.0 : 0);
                r.put("time", System.currentTimeMillis());
                notifyListeners("status", r);
            }
        };
        try {
            lm.registerGnssStatusCallback(cb, new Handler(Looper.getMainLooper()));
        } catch (SecurityException e) {
            cb = null;
            call.reject("衛星の情報を取れない：" + e.getMessage());
            return;
        }
        call.resolve();
    }

    @PluginMethod
    public void stop(PluginCall call) {
        if (lm != null && cb != null) lm.unregisterGnssStatusCallback(cb);
        cb = null;
        call.resolve();
    }

    /** Android 13 から、記録中の通知を出すのに許可が要る */
    @PluginMethod
    public void requestNotifications(PluginCall call) {
        if (Build.VERSION.SDK_INT < 33 || getPermissionState("notifications") == PermissionState.GRANTED) { call.resolve(); return; }
        requestPermissionForAlias("notifications", call, "afterNotifications");
    }

    @PermissionCallback
    private void afterNotifications(PluginCall call) { call.resolve(); }

    private static String name(int t) {
        switch (t) {
            case GnssStatus.CONSTELLATION_GPS: return "GPS";
            case GnssStatus.CONSTELLATION_QZSS: return "みちびき";
            case GnssStatus.CONSTELLATION_GLONASS: return "GLONASS";
            case GnssStatus.CONSTELLATION_GALILEO: return "Galileo";
            case GnssStatus.CONSTELLATION_BEIDOU: return "BeiDou";
            case GnssStatus.CONSTELLATION_SBAS: return "SBAS";
            case GnssStatus.CONSTELLATION_IRNSS: return "NavIC";
            default: return "その他";
        }
    }
}
