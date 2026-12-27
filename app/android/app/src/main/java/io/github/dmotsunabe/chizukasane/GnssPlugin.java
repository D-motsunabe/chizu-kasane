package io.github.dmotsunabe.chizukasane;

import android.Manifest;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.hardware.GeomagneticField;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.GnssStatus;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.Surface;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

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
    private SensorManager sm;
    private SensorEventListener compass;
    private volatile float decl = 0f;
    private volatile int compassAcc = -1;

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

    /** 方位（端末の向き）。回転ベクトルのセンサーから、真北から時計回りの角度を 0.1 秒ごとに流す */
    @PluginMethod
    public void startCompass(PluginCall call) {
        place(call);
        if (compass != null) { call.resolve(); return; }
        sm = (SensorManager) getContext().getSystemService(Context.SENSOR_SERVICE);
        Sensor s = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        if (s == null && sm != null) s = sm.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR);
        if (s == null) { call.reject("方位のセンサーがない"); return; }
        final float[] rm = new float[9], rr = new float[9], o = new float[3];
        compass = new SensorEventListener() {
            long last = 0;
            @Override
            public void onSensorChanged(SensorEvent e) {
                long now = SystemClock.elapsedRealtime();
                if (now - last < 100) return;
                last = now;
                SensorManager.getRotationMatrixFromVector(rm, e.values);
                int rot = Surface.ROTATION_0;
                try { rot = getActivity().getWindowManager().getDefaultDisplay().getRotation(); } catch (Exception ex) { }
                int ax = SensorManager.AXIS_X, ay = SensorManager.AXIS_Y;
                if (rot == Surface.ROTATION_90) { ax = SensorManager.AXIS_Y; ay = SensorManager.AXIS_MINUS_X; }
                else if (rot == Surface.ROTATION_180) { ax = SensorManager.AXIS_MINUS_X; ay = SensorManager.AXIS_MINUS_Y; }
                else if (rot == Surface.ROTATION_270) { ax = SensorManager.AXIS_MINUS_Y; ay = SensorManager.AXIS_X; }
                SensorManager.remapCoordinateSystem(rm, ax, ay, rr);
                SensorManager.getOrientation(rr, o);
                /* 縦に立てて持っているときは、画面の上ではなく背面（カメラ）の向きを使う */
                if (Math.abs(o[1]) > 1.0 && rot == Surface.ROTATION_0) {
                    SensorManager.remapCoordinateSystem(rm, SensorManager.AXIS_X, SensorManager.AXIS_Z, rr);
                    SensorManager.getOrientation(rr, o);
                }
                double mag = (Math.toDegrees(o[0]) + 360) % 360;
                double h = (mag + decl + 360) % 360;
                /* カメラ（背面）の向き：端末の -Z を世界の座標（東・北・上）に直す。画面の回し方に左右されない */
                double ce = -rm[2], cn = -rm[5], cu = -rm[8];
                double camAz = (Math.toDegrees(Math.atan2(ce, cn)) + decl + 360) % 360;
                double camEl = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, cu))));
                JSObject j = new JSObject();
                j.put("heading", Math.round(h * 10) / 10.0);
                j.put("camAz", Math.round(camAz * 10) / 10.0);
                j.put("camEl", Math.round(camEl * 10) / 10.0);
                j.put("magnetic", Math.round(mag * 10) / 10.0);
                j.put("declination", Math.round(decl * 10) / 10.0);
                j.put("accuracy", compassAcc);
                notifyListeners("heading", j);
            }
            @Override
            public void onAccuracyChanged(Sensor sensor, int a) { compassAcc = a; }
        };
        sm.registerListener(compass, s, SensorManager.SENSOR_DELAY_UI);
        call.resolve();
    }

    @PluginMethod
    public void stopCompass(PluginCall call) {
        if (sm != null && compass != null) sm.unregisterListener(compass);
        compass = null;
        call.resolve();
    }

    /** 偏角（磁北と真北のずれ）を、いまいる場所で計り直す */
    @PluginMethod
    public void setPlace(PluginCall call) { place(call); call.resolve(); }

    private void place(PluginCall call) {
        Double lat = call.getDouble("lat"), lon = call.getDouble("lon");
        if (lat == null || lon == null) return;
        decl = new GeomagneticField(lat.floatValue(), lon.floatValue(), 0f, System.currentTimeMillis()).getDeclination();
    }

    /** 書き出したファイルを、端末の「ダウンロード/図を重ねる」に保存する（WebView ではリンクからのダウンロードが動かないため） */
    @PluginMethod
    public void saveFile(PluginCall call) {
        String name = call.getString("name", "data.txt"), mime = call.getString("mime", "text/plain"), text = call.getString("text", "");
        String b64 = call.getString("base64"), folder = call.getString("folder");
        byte[] b = b64 != null ? android.util.Base64.decode(b64, android.util.Base64.DEFAULT) : text.getBytes(StandardCharsets.UTF_8);
        String sub = "図を重ねる" + (folder != null && !folder.isEmpty() ? "/" + folder.replaceAll("[\\\\/:*?\"<>|]", "_") : "");
        try {
            String where;
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + sub);
                Uri u = getContext().getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (u == null) throw new Exception("保存先を作れない");
                try (OutputStream os = getContext().getContentResolver().openOutputStream(u)) { os.write(b); }
                String shown = name;
                try (Cursor c = getContext().getContentResolver().query(u, new String[]{ MediaStore.MediaColumns.DISPLAY_NAME }, null, null, null)) {
                    if (c != null && c.moveToFirst()) shown = c.getString(0);
                }
                where = "ダウンロード/" + sub + "/" + shown;
                /* 共有の画面を出す（Google ドライブや LINE などへそのまま送れる） */
                if (Boolean.TRUE.equals(call.getBoolean("share", false))) {
                    final Uri su = u;
                    final String sm = mime, st = shown;
                    getActivity().runOnUiThread(() -> {
                        try {
                            android.content.Intent it = new android.content.Intent(android.content.Intent.ACTION_SEND);
                            it.setType(sm);
                            it.putExtra(android.content.Intent.EXTRA_STREAM, su);
                            it.putExtra(android.content.Intent.EXTRA_SUBJECT, st);
                            it.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            android.content.Intent ch = android.content.Intent.createChooser(it, st);
                            ch.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            getActivity().startActivity(ch);
                        } catch (Exception ex) { }
                    });
                }
            } else {
                File d0 = getContext().getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (d0 == null) throw new Exception("保存先がない");
                File d = new File(d0, sub);
                d.mkdirs();
                File f = new File(d, name);
                try (FileOutputStream os = new FileOutputStream(f)) { os.write(b); }
                where = f.getAbsolutePath();
            }
            JSObject r = new JSObject();
            r.put("path", where);
            call.resolve(r);
        } catch (Exception e) {
            call.reject("保存できなかった：" + e.getMessage());
        }
    }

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
