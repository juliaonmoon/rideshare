package ca.rideshare.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.location.Location;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import androidx.core.app.NotificationCompat;

import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationCallback;
import com.google.android.gms.location.LocationRequest;
import com.google.android.gms.location.LocationResult;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Keeps running while RideShare is not on screen (for example while Google Maps is giving voice directions):
 * it sends the driver's position to the RideShare database (only while a ride is in progress) and shows a phone
 * notification when a rider asks for a seat. Both use a short-lived tracking token.
 * Android requires the permanent notification below for any app that reads location in the background.
 * The service stops by itself when the token expires or the driver has nothing on for today.
 */
public class LocationService extends Service {
    static final String CHANNEL = "rideshare_tracking";
    static final String ALERT_CHANNEL = "rideshare_requests";
    private static final long POLL_MS = 15000;
    static final String ACTION_ACCEPT = "ca.rideshare.app.ACCEPT";
    static final String ACTION_DECLINE = "ca.rideshare.app.DECLINE";
    static final String ACTION_STEP = "ca.rideshare.app.STEP";
    static final String ACTION_QUIET = "ca.rideshare.app.QUIET";
    static final String ACTION_LEAVE_GO = "ca.rideshare.app.LEAVE_GO";   // "I'm leaving" on a leave-by reminder
    static final String STEPS_CHANNEL = "rideshare_steps";
    private static final double ARRIVE_M = 250;   // close enough to a pickup to say "your driver is here" (stop points are only known to about 100 m)
    private static final double DROP_M = 300;     // close enough to a drop-off to offer the Dropped off button
    static volatile boolean running = false;
    // Testing without driving: the app can tell the helper to pretend the car is at a point (used only from the admin test tools).
    static volatile double fakeLat = 0, fakeLng = 0;
    static volatile long fakeUntil = 0;
    // Test autopilot (admin test mode only): the helper drives the pretend car to each pickup / drop-off by itself.
    static volatile boolean autopilot = false;
    private volatile boolean haveLeave = false;   // someone is accepted and the driver has not set off (test autopilot sets the car moving)
    private String apKey = ""; private long apSince = 0;
    private boolean fakeLooping = false;
    private final Runnable fakeLoop = new Runnable() {
        @Override public void run() {
            if (!io.isShutdown() && fakeActive()) io.execute(LocationService.this::tickFake);
            main.postDelayed(this, 4000);
        }
    };
    static boolean fakeActive() { return System.currentTimeMillis() < fakeUntil; }
    static volatile long lastOk = 0;
    static volatile String lastError = "";

    private FusedLocationProviderClient client;
    private LocationCallback callback;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    // The floating button is only for when the driver or rider is in another app (Maps). While RideShare itself is open, it is hidden.
    private static volatile boolean appVisible = false;
    private static volatile LocationService live;
    // RideShare just handed over to Google Maps: show the floating button for the drive even before the server confirms the trip.
    private static volatile long navUntil = 0;
    private static volatile boolean exited = false;   // the driver swiped RideShare away: no floating button until they open the app again
    static void navStarted() {
        exited = false;
        navUntil = System.currentTimeMillis() + 45 * 60 * 1000L;
        LocationService s = live;
        if (s != null) s.main.post(s::syncBubble);
    }
    static void appVisible(boolean visible) {
        appVisible = visible;
        if (visible) exited = false;
        LocationService s = live;
        if (s != null) s.main.post(s::syncBubble);
    }
    private String url = "", key = "", token = "";
    private volatile boolean ride = false;        // a ride is in progress, so positions are sent
    private final Set<String> announced = new HashSet<>();   // seat requests whose phone alert is on screen
    private boolean firstPoll = true;            // requests already waiting when we start are not announced
    private int inactive = 0;
    private final Set<String> notified = new HashSet<>();
    private volatile boolean shareRider = false;    // a rider chose to share their position with the driver: use the location (also with the screen off)
    private volatile String shareMatch = "";        // the ride to send the rider's position for ("" = none)
    private int shareIdle = 0;                      // polls in a row with nothing to share
    private long lastRiderPost = 0;
    private volatile boolean riderOnly = false;     // started for a rider: watch rides and alert, but do not use or send the location
    private volatile boolean riderActive = false;   // the rider has a request or ride that matters today
    private volatile double destLat = Double.NaN, destLng = Double.NaN;   // where the driver's trip ends
    private boolean wasFar = false, ending = false; private int nearEnd = 0; private long lastEndTry = 0;
    static final String NO_NET = "NO_NET";
    private long endSince = 0;
    private long lastQuietPost = 0;
    private final java.util.Map<String, Long> arriveSince = new java.util.HashMap<>();
    private final Set<String> arriveSent = new HashSet<>();
    private final java.util.Map<String, String> riderStage = new java.util.HashMap<>();
    static final int ID_RIDER = 500000, END_M = 250;
    private volatile boolean tripOn = false;   // the driver has a trip on today (so the floating button shows for the whole trip, not only while a rider is on board)
    private volatile JSONArray rides = new JSONArray();   // riders on the way (from the last check): who, which step, where
    private volatile Location lastLoc = null;
    private final Set<String> nearShown = new HashSet<>();   // "near a stop" pop-ups already shown ("pick:id", "drop:id")
    private final Set<Integer> stepIds = new HashSet<>();    // step notifications currently shown
    private boolean polling = false;
    private final Runnable poller = new Runnable() {
        @Override public void run() {
            if (!io.isShutdown()) io.execute(LocationService.this::pollAlerts);
            main.postDelayed(this, autopilot ? 3000 : rides.length() > 0 ? 6000 : POLL_MS);   // test mode: every 3 s; a ride under way: every 6 s; otherwise 15 s   // a ride is under way: check every 6 seconds so the next step shows up fast
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        live = this;
        SharedPreferences sp = getSharedPreferences("rideshare_tracking", MODE_PRIVATE);
        if (intent != null && intent.hasExtra("token")) {
            sp.edit().putString("url", intent.getStringExtra("url")).putString("key", intent.getStringExtra("key"))
                    .putString("token", intent.getStringExtra("token")).putBoolean("riderOnly", intent.getBooleanExtra("riderOnly", false)).putBoolean("shareRider", intent.getBooleanExtra("shareRider", false)).apply();
        }
        url = sp.getString("url", "");
        key = sp.getString("key", "");
        token = sp.getString("token", "");
        riderOnly = sp.getBoolean("riderOnly", false);
        shareRider = riderOnly && sp.getBoolean("shareRider", false);
        if (riderStage.isEmpty()) loadRiderStages();
        if (token.isEmpty() || url.isEmpty()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        createChannel();
        Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new NotificationCompat.Builder(this, CHANNEL)
                .setContentTitle("RideShare is on")
                .setContentText("You get alerts about your rides and seat requests.")
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setOngoing(true)
                .setContentIntent(pi)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                startForeground(1, n, (riderOnly && !shareRider) ? ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC : ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            } catch (Exception e) {   // started from the background: Android does not allow the location type, so go on as alerts only
                shareRider = false;
                startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            }
        } else {
            startForeground(1, n);
        }
        if (!riderOnly || shareRider) startUpdates();
        if (!polling) { polling = true; main.post(poller); }
        if (!fakeLooping) { fakeLooping = true; main.post(fakeLoop); }
        running = true;
        if (intent != null && intent.getAction() != null) handleAnswer(intent);   // Accept / Decline pressed on a seat-request alert
        return START_STICKY;
    }

    private void startUpdates() {
        if (callback != null) return;
        client = LocationServices.getFusedLocationProviderClient(this);
        callback = new LocationCallback() {
            @Override
            public void onLocationResult(LocationResult result) {
                Location loc = result.getLastLocation();
                if (loc == null || fakeActive()) return;   // while testing with a pretend position, the real one is ignored
                lastLoc = loc;
                io.execute(() -> { post(loc); checkStops(loc); postRider(loc); });
            }
        };
        LocationRequest req = new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 4000)
                .setMinUpdateIntervalMillis(2000).build();
        try {
            client.requestLocationUpdates(req, callback, Looper.getMainLooper());
        } catch (SecurityException e) {
            lastError = "Location permission missing";
            stopSelf();
        }
    }

    /** A rider who turned sharing on: send the position for that ride (the server only keeps it for the driver of that ride, and deletes it after). */
    private void postRider(Location loc) {
        String match = shareMatch;
        if (match == null || match.isEmpty()) return;
        long nowMs = System.currentTimeMillis();
        if (nowMs - lastRiderPost < 8000) return;
        lastRiderPost = nowMs;
        try {
            JSONObject body = new JSONObject().put("p_token", token).put("p_match", match)
                    .put("p_lat", loc.getLatitude()).put("p_lng", loc.getLongitude())
                    .put("p_accuracy", loc.hasAccuracy() ? (double) loc.getAccuracy() : JSONObject.NULL);
            String b = rpc("share_rider_position_token", body);
            if ("false".equals(b)) shareMatch = "";   // the server says sharing is over
        } catch (Exception ignore) { /* next reading */ }
    }

    /** The rider's sharing is over: stop using the location and go back to alerts only. */
    private void endRiderShare() {
        shareRider = false; shareMatch = ""; shareIdle = 0;
        getSharedPreferences("rideshare_tracking", MODE_PRIVATE).edit().putBoolean("shareRider", false).apply();
        if (client != null && callback != null) client.removeLocationUpdates(callback);
        callback = null;
        try {
            Notification n = new NotificationCompat.Builder(this, CHANNEL).setContentTitle("RideShare is on")
                    .setContentText("You get alerts about your rides and seat requests.").setSmallIcon(android.R.drawable.ic_menu_mylocation)
                    .setOngoing(true).setContentIntent(openIntent()).setCategory(NotificationCompat.CATEGORY_SERVICE).build();
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC); else startForeground(1, n);
        } catch (Exception ignore) { }
    }

    private void post(Location loc) {
        if (!ride && !tripOn) return;   // no trip on today: nothing is sent
        long nowMs = System.currentTimeMillis();
        if (!ride && nowMs - lastQuietPost < 8000) return;   // no rider yet: one reading every 8 seconds is enough to measure the drive
        lastQuietPost = nowMs;
        HttpURLConnection c = null;
        try {
            JSONObject body = new JSONObject();
            body.put("p_token", token);
            body.put("p_lat", loc.getLatitude());
            body.put("p_lng", loc.getLongitude());
            body.put("p_speed", loc.hasSpeed() ? (double) Math.max(0f, Math.min(100f, loc.getSpeed() * 3.6f)) : JSONObject.NULL);
            body.put("p_heading", loc.hasBearing() ? (double) loc.getBearing() : JSONObject.NULL);
            body.put("p_accuracy", loc.hasAccuracy() ? (double) loc.getAccuracy() : JSONObject.NULL);
            c = (HttpURLConnection) new URL(url + "/rest/v1/rpc/share_position_token").openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("apikey", key);
            try (OutputStream os = c.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            if (code >= 200 && code < 300) {
                lastOk = System.currentTimeMillis();
                lastError = "";
            } else {
                InputStream es = c.getErrorStream();
                String msg = "";
                if (es != null) {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(es))) {
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = br.readLine()) != null && sb.length() < 400) sb.append(line);
                        msg = sb.toString();
                    }
                }
                lastError = "HTTP " + code + " " + msg;
                if (msg.contains("No ride in progress")) { ride = false; lastError = ""; }
                // The token expired or was revoked: switch off by ourselves.
                if (msg.contains("Invalid or expired")) {
                    main.post(this::stopSelf);
                }
            }
        } catch (Exception e) {
            lastError = String.valueOf(e.getMessage());
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Asks the server about this driver: ride in progress? still on duty? any new seat requests? */
    private void pollAlerts() {
        flushPending();
        repostRouteIfDismissed();
        pollRider();
        pollMessages();
        pollCancels();
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url + "/rest/v1/rpc/driver_alerts_token").openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("apikey", key);
            try (OutputStream os = c.getOutputStream()) {
                os.write(new JSONObject().put("p_token", token).toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            InputStream is = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
            StringBuilder sb = new StringBuilder();
            if (is != null) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(is))) {
                    String line;
                    while ((line = br.readLine()) != null && sb.length() < 8000) sb.append(line);
                }
            }
            String body = sb.toString();
            if (code < 200 || code >= 300) {
                if (body.contains("Invalid or expired")) main.post(this::stopSelf);
                else if (code == 404) ride = true;   // older database without alerts: send positions the old way (the server refuses them when there is no ride)
                return;   // no network or an error: try again next time
            }
            JSONObject o = new JSONObject(body);
            ride = o.optBoolean("ride", false);
            tripOn = o.optBoolean("active", false);
            destLat = o.isNull("dest_lat") ? Double.NaN : o.optDouble("dest_lat");
            destLng = o.isNull("dest_lng") ? Double.NaN : o.optDouble("dest_lng");
            if (o.optBoolean("active", false) || riderActive) inactive = 0;
            else if (++inactive >= 4) { main.post(this::stopSelf); return; }   // nothing on today: about a minute of quiet, then off
            JSONArray pend = o.optJSONArray("pending");
            if (pend != null) {
                Set<String> nowPend = new HashSet<>();
                for (int i = 0; i < pend.length(); i++) {
                    JSONObject p = pend.getJSONObject(i);
                    String id = p.optString("id");
                    if (!id.isEmpty()) nowPend.add(id);
                    if (id.isEmpty() || !notified.add(id)) continue;
                    String dt = detourText(p), lt = leaveText(p);
                    if (!firstPoll) { announce(id, p.optString("name", "A rider"), p.optString("pickup"), p.optString("dropoff"), dt.isEmpty() ? lt : lt.isEmpty() ? dt : dt + ". " + lt, shortDetail(dt, lt)); announced.add(id); }
                }
                // a request that is no longer waiting (answered, ended, or now outside the detour limits) must not stay on the phone
                for (String old : new HashSet<>(announced)) {
                    if (nowPend.contains(old)) continue;
                    try { getSystemService(NotificationManager.class).cancel(idOf(ID_REQ, old)); } catch (Exception ignore) { }
                    announced.remove(old);
                }
            }
            firstPoll = false;
            haveLeave = o.optJSONArray("leave") != null && o.optJSONArray("leave").length() > 0;
            try {
                android.util.Log.d("RideShareLeave", "poll: leave=" + (o.optJSONArray("leave") == null ? "missing" : o.optJSONArray("leave").toString()) + " pending=" + (pend == null ? 0 : pend.length()) + " tripOn=" + tripOn + " ride=" + ride);
                handleLeave(o.optJSONArray("leave"));
            } catch (Exception e) { android.util.Log.e("RideShareLeave", "reminder failed", e); }
            JSONArray rs = o.optJSONArray("rides");
            rides = rs == null ? new JSONArray() : rs;
            updateStepNotes();
            routeWatch();
            runAutopilot();
            main.post(this::syncBubble);
            Location here = fakeActive() ? fakeLocation() : lastLoc;
            if (here != null) checkStops(here);
        } catch (Exception e) {
            // no network right now: try again next time
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ---------- a small floating RideShare button over Google Maps while a ride is under way: one tap brings the driver back to RideShare ----------
    private View bubble;
    private View closeTarget;                    // the X shown at the bottom while the button is being dragged
    private boolean bubbleDismissed = false;      // dragged onto the X: stay away until the next ride
    private boolean hadRides = false;
    private WindowManager.LayoutParams bubbleLp;

    static boolean canOverlay(android.content.Context c) { return Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(c); }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        exited = true; navUntil = 0;
        main.post(this::hideBubble);
        super.onTaskRemoved(rootIntent);
    }

    private void syncBubble() {
        boolean navOn = navUntil > System.currentTimeMillis();
        boolean need = (tripOn || rides.length() > 0 || navOn) && !exited && !appVisible && !getSharedPreferences("rideshare_bubble", MODE_PRIVATE).getBoolean("hidden", false);
        if (!tripOn && rides.length() == 0 && !navOn) bubbleDismissed = false;   // a new ride brings it back
        if (need && !bubbleDismissed && bubble == null && canOverlay(this)) showBubble(); else if ((!need || bubbleDismissed) && bubble != null) hideBubble();
    }

    private void showBubble() {
        try {
            final WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            final float d = getResources().getDisplayMetrics().density;
            int size = (int) (58 * d);
            ImageView v = new ImageView(this);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL); bg.setColor(0xFFFFFFFF); bg.setStroke((int) (3 * d), 0xFF0B7A5B);
            v.setBackground(bg);
            int pad = (int) (8 * d); v.setPadding(pad, pad, pad, pad);
            v.setImageDrawable(getPackageManager().getApplicationIcon(getPackageName()));
            v.setElevation(8 * d);
            int type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;
            final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(size, size, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            // the top-right corner to start with; after that, wherever the driver last dragged it
            SharedPreferences bp = getSharedPreferences("rideshare_bubble", MODE_PRIVATE);
            if (!bp.getBoolean("pos_v5", false)) bp.edit().remove("x").remove("y").putBoolean("pos_v5", true).apply();
            int screenW = getResources().getDisplayMetrics().widthPixels;
            lp.x = bp.getInt("x", (int) (4 * d)); lp.y = bp.getInt("y", (int) (getResources().getDisplayMetrics().heightPixels * 0.6f));
            if (lp.x < 0 || lp.x > screenW - size) lp.x = screenW - size - (int) (10 * d);
            int screenH = getResources().getDisplayMetrics().heightPixels;
            if (lp.y < topLimit() || lp.y > screenH - size - (int) (80 * d)) lp.y = topLimit();
            v.setOnTouchListener(new View.OnTouchListener() {
                private float sx, sy; private int ox, oy; private boolean moved;
                private final Runnable hold = new Runnable() { @Override public void run() {   // press and hold: the button goes away until the next ride
                    if (!moved) { try { ((android.os.Vibrator) getSystemService(VIBRATOR_SERVICE)).vibrate(40); } catch (Exception ignore) { } bubbleDismissed = true; hideBubble(); } } };
                @Override public boolean onTouch(View view, MotionEvent e) {
                    switch (e.getAction()) {
                        case MotionEvent.ACTION_DOWN: sx = e.getRawX(); sy = e.getRawY(); ox = lp.x; oy = lp.y; moved = false; main.postDelayed(hold, 700); return true;
                        case MotionEvent.ACTION_MOVE:
                            if (Math.abs(e.getRawX() - sx) > 12 * d || Math.abs(e.getRawY() - sy) > 12 * d) { moved = true; main.removeCallbacks(hold); }
                            if (moved) {
                                lp.x = ox + (int) (e.getRawX() - sx); lp.y = oy + (int) (e.getRawY() - sy);
                                lp.x = Math.max(0, Math.min(lp.x, getResources().getDisplayMetrics().widthPixels - lp.width)); lp.y = Math.max(topLimit(), Math.min(lp.y, getResources().getDisplayMetrics().heightPixels - lp.height));
                                try { wm.updateViewLayout(view, lp); } catch (Exception ignore) { }
                                showCloseTarget(true, overTarget(e.getRawX(), e.getRawY()));
                            }
                            return true;
                        case MotionEvent.ACTION_UP:
                            main.removeCallbacks(hold);
                            if (bubble == null) return true;   // already dismissed by press and hold
                            if (moved && overTarget(e.getRawX(), e.getRawY())) { showCloseTarget(false, false); bubbleDismissed = true; main.post(LocationService.this::hideBubble); return true; }
                            showCloseTarget(false, false);
                            if (moved) { getSharedPreferences("rideshare_bubble", MODE_PRIVATE).edit().putInt("x", lp.x).putInt("y", lp.y).apply(); }
                            if (!moved) { try { startActivity(new Intent(LocationService.this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)); } catch (Exception ignore) { } }
                            return true;
                        default: return false;
                    }
                }
            });
            wm.addView(v, lp);
            bubble = v; bubbleLp = lp;
        } catch (Exception e) {
            bubble = null;   // no permission or the system refused: the notifications still work
        }
    }

    /** Is the finger over the X at the bottom centre of the screen? */
    private int topLimit() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        int sb = id > 0 ? getResources().getDimensionPixelSize(id) : (int) (28 * getResources().getDisplayMetrics().density);
        return sb + (int) (8 * getResources().getDisplayMetrics().density);
    }

    private boolean overTarget(float rawX, float rawY) {
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        return rawY > m.heightPixels - 190 * m.density && Math.abs(rawX - m.widthPixels / 2f) < 90 * m.density;
    }

    private void showCloseTarget(boolean show, boolean hot) {
        try {
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            float d = getResources().getDisplayMetrics().density;
            if (show && closeTarget == null) {
                android.widget.TextView t = new android.widget.TextView(this);
                t.setText("X"); t.setTextColor(0xFFFFFFFF); t.setTextSize(22); t.setGravity(Gravity.CENTER);
                int size = (int) (64 * d);
                int type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(size, size, type,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL; lp.y = (int) (70 * d);
                wm.addView(t, lp);
                closeTarget = t;
            }
            if (closeTarget != null && show) {
                GradientDrawable g = new GradientDrawable();
                g.setShape(GradientDrawable.OVAL); g.setColor(hot ? 0xFFB42318 : 0xCC333333);
                closeTarget.setBackground(g);
            }
            if (!show && closeTarget != null) { wm.removeView(closeTarget); closeTarget = null; }
        } catch (Exception ignore) { closeTarget = null; }
    }

    private void hideBubble() {
        showCloseTarget(false, false);
        if (bubble == null) return;
        try { ((WindowManager) getSystemService(WINDOW_SERVICE)).removeView(bubble); } catch (Exception ignore) { }
        bubble = null;
    }

    /** Test autopilot (fast): a rider is accepted -> the pretend car sets off at once; 6 s later it reaches the pickup; 6 s after Picked up it reaches the drop-off; then it drives to the destination and the trip ends. */
    private void runAutopilot() {
        if (!autopilot) return;
        JSONArray rs = rides;
        long t0 = System.currentTimeMillis();
        if (rs.length() == 0) {
            if ("end".equals(apKey)) { if (!tripOn) { apKey = ""; fakeUntil = 0; } return; }   // wait for the trip to end, then back to the real GPS
            if (apKey.length() > 0) {   // every ride is done: pretend to arrive at the destination so the trip ends by itself
                if (!Double.isNaN(destLat) && !Double.isNaN(destLng)) { apKey = "end"; fakeLat = destLat; fakeLng = destLng; fakeUntil = t0 + 15 * 60 * 1000; } else { apKey = ""; fakeUntil = 0; }
                return;
            }
            if (haveLeave && !fakeActive() && lastLoc != null) { fakeLat = lastLoc.getLatitude() + 0.01; fakeLng = lastLoc.getLongitude(); fakeUntil = t0 + 15 * 60 * 1000; }   // a rider is accepted and the car is parked: set off
            return;
        }
        JSONObject r = rs.optJSONObject(0);
        if (r == null) return;
        boolean picked = "picked_up".equals(r.optString("stage"));
        String key = r.optString("id") + (picked ? ":drop" : ":pick");
        long now = System.currentTimeMillis();
        if (!key.equals(apKey)) { apKey = key; apSince = now; }
        String la = picked ? "dropoff_lat" : "pickup_lat", lo = picked ? "dropoff_lng" : "pickup_lng";
        if (now - apSince >= 6000 && !r.isNull(la)) { fakeLat = r.optDouble(la); fakeLng = r.optDouble(lo); fakeUntil = now + 15 * 60 * 1000; }
    }

    // ---------- the steps of a ride: Arrived (automatic), Picked up and Dropped off (one tap in a notification) ----------

    private static double meters(double lat1, double lng1, double lat2, double lng2) {
        double r = 6371000, p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2), dp = p2 - p1, dl = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * r * Math.asin(Math.sqrt(a));
    }

    private Location fakeLocation() {
        Location l = new Location("rideshare-test");
        l.setLatitude(fakeLat); l.setLongitude(fakeLng); l.setSpeed(0f); l.setAccuracy(10f);
        return l;
    }

    /** While a pretend position is active: send it like a real one and check the stops. */
    private void tickFake() {
        Location l = fakeLocation();
        lastLoc = l;
        post(l);
        checkStops(l);
    }

    // ID ranges (never overlapping): seat requests 100000.., step notes 200000.., stop pop-ups 300000.., error notes 400000.., each + 0..4095
    static final int ID_REQ = 100000, ID_STEP = 200000, ID_POP = 300000, ID_ERR = 400000, ID_LEAVE = 700000;
    private static int idOf(int base, String matchId) { return base + (matchId.hashCode() & 0xfff); }

    private PendingIntent stepIntent(String step, String matchId, String name, int nid) {
        // one tap: records the step, says what the next stop is, and refreshes Google Maps (see StepGoActivity)
        Intent i = new Intent(this, StepGoActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("match", matchId).putExtra("step", step).putExtra("name", name).putExtra("nid", nid);
        return PendingIntent.getActivity(this, nid * 8 + ("picked_up".equals(step) ? 3 : 5), i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private PendingIntent openIntent() {
        Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(this, 2, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** A quiet notification per rider with the next step and its button (nothing pops up; it sits in the notification shade). */
    private void updateStepNotes() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        Set<Integer> now = new HashSet<>();
        JSONArray rs = rides;
        for (int i = 0; i < rs.length(); i++) {
            JSONObject r = rs.optJSONObject(i);
            if (r == null) continue;
            String id = r.optString("id"), name = r.optString("name", "Rider"), stage = r.optString("stage");
            boolean picked = "picked_up".equals(stage);
            int nid = idOf(ID_STEP, id);
            now.add(nid);
            Notification n = new NotificationCompat.Builder(this, STEPS_CHANNEL)
                    .setContentTitle(picked ? "Drop off " + name : "Pick up " + name)
                    .setContentText(picked ? r.optString("dropoff_name") : r.optString("pickup_name") + (sOpt(r, "meet_note").isEmpty() ? "" : " - " + sOpt(r, "meet_note")))
                    .setSmallIcon(android.R.drawable.ic_menu_directions)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .setOnlyAlertOnce(true)
                    .setOngoing(true)
                    .setContentIntent(openIntent())
                    .addAction(0, picked ? "Dropped off " + name : "Picked up " + name, stepIntent(picked ? "dropped_off" : "picked_up", id, name, nid))
                    .build();
            try { nm.notify(nid, n); } catch (Exception ignore) { }
        }
        for (Integer old : new HashSet<>(stepIds)) if (!now.contains(old)) { nm.cancel(old); nm.cancel(old + (ID_POP - ID_STEP)); }
        // also clear step notifications left over from before the helper restarted (a ride that is already finished)
        try {
            for (android.service.notification.StatusBarNotification sbn : nm.getActiveNotifications()) {
                int id = sbn.getId();
                boolean step = id >= ID_STEP && id <= ID_STEP + 0xfff, pop = id >= ID_POP && id <= ID_POP + 0xfff;
                if ((step && !now.contains(id)) || (pop && !now.contains(id - (ID_POP - ID_STEP)))) nm.cancel(id);
            }
        } catch (Exception ignore) { }
        stepIds.clear(); stepIds.addAll(now);
    }

    /** Near a pickup: tell the rider "your driver is here" (automatic) and pop up the Picked up button. Near a drop-off: pop up Dropped off. */
    private void checkStops(Location loc) {
        JSONArray rs = rides;
        for (int i = 0; i < rs.length(); i++) {
            JSONObject r = rs.optJSONObject(i);
            if (r == null) continue;
            String id = r.optString("id"), name = r.optString("name", "Rider"), stage = r.optString("stage");
            long now = System.currentTimeMillis();
            if ("on_my_way".equals(stage) && r.optBoolean("pickup_exact", false) && !r.isNull("pickup_lat")) autoArrive(id, name, loc, r.optDouble("pickup_lat"), r.optDouble("pickup_lng"), now);
            if ("picked_up".equals(stage)) {
                if (r.optBoolean("dropoff_exact", false) && !r.isNull("dropoff_lat")
                        && meters(loc.getLatitude(), loc.getLongitude(), r.optDouble("dropoff_lat"), r.optDouble("dropoff_lng")) <= DROP_M && dueAlert("drop:" + id, now)) {
                    headsUp(id, "Near " + name + "'s drop-off", "Tap when " + name + " is out of the car.", "dropped_off", "Dropped off " + name, name);
                }
            } else if (r.optBoolean("pickup_exact", false) && !r.isNull("pickup_lat")
                    && meters(loc.getLatitude(), loc.getLongitude(), r.optDouble("pickup_lat"), r.optDouble("pickup_lng")) <= ARRIVE_M && dueAlert("pick:" + id, now)) {
                headsUp(id, "At " + name + "'s pickup", "Tap when " + name + " is in the car." + (sOpt(r, "meet_note").isEmpty() ? "" : " Meeting spot: " + sOpt(r, "meet_note")), "picked_up", "Picked up " + name, name);
            }
        }
        autoEnd(loc);
    }

    /** Like Google navigation: when the driver reaches the destination and nobody is left to pick up or drop off, the trip ends by itself. */
    private void autoEnd(Location loc) {
        if (ending || !tripOn || Double.isNaN(destLat) || Double.isNaN(destLng)) return;
        double m = meters(loc.getLatitude(), loc.getLongitude(), destLat, destLng);
        if (m > 1500) wasFar = true;   // the trip really started somewhere else, so starting out near the destination does not end it
        if (!wasFar || m > END_M || !freshAccurate(loc, false)) { endSince = 0; return; }
        if (rides.length() > 0) return;   // somebody is still on board or waiting
        long ft = fakeActive() ? System.currentTimeMillis() : loc.getTime();
        if (endSince == 0) { endSince = ft; return; }
        if (ft - endSince < 15000) return;   // fresh, accurate readings at the destination for 15 seconds, so driving past does not count
        long now = System.currentTimeMillis();
        if (now - lastEndTry < 30000) return;
        lastEndTry = now; ending = true;
        try {
            String b = rpc("end_trip_token", new JSONObject().put("p_token", token));
            if (b != null && b.trim().equals("true")) {
                tripOn = false; wasFar = false; nearEnd = 0; navUntil = 0; clearRoute();
                Notification n = new NotificationCompat.Builder(this, STEPS_CHANNEL)
                        .setContentTitle("Trip ended").setContentText("You have arrived. Thank you for driving!")
                        .setSmallIcon(android.R.drawable.ic_menu_directions).setPriority(NotificationCompat.PRIORITY_LOW)
                        .setAutoCancel(true).setContentIntent(openIntent()).build();
                try { getSystemService(NotificationManager.class).notify(3100, n); } catch (Exception ignore) { }
                main.post(this::syncBubble);
            }
        } catch (Exception ignore) { /* try again later */ }
        ending = false;
    }

    private String rpc(String fn, JSONObject body) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url + "/rest/v1/rpc/" + fn).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("apikey", key);
            try (OutputStream os = c.getOutputStream()) { os.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null && sb.length() < 8000) sb.append(line);
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** The rider's side: an alert when the seat is confirmed, when the driver is on the way, and when the driver has arrived and is waiting. */
    private void pollRider() {
        try {
            String b = rpc("rider_alerts_token", new JSONObject().put("p_token", token));
            if (b == null) return;   // no network, or an older database without rider alerts
            JSONObject o = new JSONObject(b);
            riderActive = o.optBoolean("active", false);
            shareMatch = o.isNull("share_match") ? "" : o.optString("share_match", "");
            if (riderOnly && shareRider) { if (shareMatch.isEmpty()) { if (++shareIdle >= 3) endRiderShare(); } else shareIdle = 0; }
            JSONArray rs = o.optJSONArray("rides");
            Set<String> seen = new HashSet<>();
            if (rs != null) {
                for (int i = 0; i < rs.length(); i++) {
                    JSONObject r = rs.optJSONObject(i);
                    if (r == null) continue;
                    String id = r.optString("id"), stage = r.optString("stage");
                    seen.add(id);
                    String prev = riderStage.put(id, stage);
                    if (!stage.equals(prev) && !"picked_up".equals(stage)) notifyRider(r, stage);
                    if (r.optBoolean("late", false) && lateShown.add(id)) notifyLate(r);
                    long chg = r.optLong("chg_ms", 0), prevT = r.optLong("prev_ms", 0);
                    if (chg > 0 && propShown.add(id + ":" + chg)) notifyProposal(r, chg, prevT);
                    int lm = r.isNull("late_min") ? -1000 : r.optInt("late_min", -1000);
                    if (lm < 2) etaShown.remove(id);
                    else if (lm >= 3) { Integer last = etaShown.get(id); if (last == null || lm >= last + 5) { etaShown.put(id, lm); notifyEta(r, lm); } }
                }
            }
            JSONArray fs = o.optJSONArray("finds");
            if (fs != null) {
                for (int i = 0; i < fs.length(); i++) {
                    JSONObject f = fs.optJSONObject(i);
                    if (f != null && findShown.add(f.optString("id"))) notifyFind(f);
                }
            }
            riderStage.keySet().retainAll(seen);
            saveRiderStages();
        } catch (Exception ignore) { /* try again next time */ }
    }

    private final Set<String> msgSeen = new HashSet<>();
    static final int ID_MSG = 600000;

    /** A short message from the driver or rider of a seat: show it as a notification (tap to open the app). */
    private void pollMessages() {
        try {
            String b = rpc("messages_token", new JSONObject().put("p_token", token));
            if (b == null) return;   // no network, or an older database without messages
            JSONArray a = new JSONArray(b);
            for (int i = 0; i < a.length(); i++) {
                JSONObject m = a.optJSONObject(i);
                if (m == null) continue;
                String id = m.optString("id");
                if (id.isEmpty() || !msgSeen.add(id)) continue;
                String body = m.optString("body");
                Notification n = new NotificationCompat.Builder(this, ALERT_CHANNEL)
                        .setContentTitle("Message from " + m.optString("from_name", "your ride"))
                        .setContentText(body)
                        .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                        .setSmallIcon(android.R.drawable.ic_dialog_email)
                        .setPriority(NotificationCompat.PRIORITY_HIGH)
                        .setAutoCancel(true)
                        .setContentIntent(openIntent())
                        .build();
                try { getSystemService(NotificationManager.class).notify(idOf(ID_MSG, id), n); } catch (Exception ignore) { }
            }
        } catch (Exception ignore) { /* try again next time */ }
    }

    private final Set<String> cancelShown = new HashSet<>();   // "a rider cancelled" notices already shown on the phone
    static final int ID_CANCEL = 700000;

    /** A rider cancelled, tapped I'm here, or started sharing their location: the driver may be in Google Maps, so tell them and keep it in the shade until tapped. */
    private void pollCancels() {
        try {
            String b = rpc("driver_notice_alerts_token", new JSONObject().put("p_token", token));
            if (b == null) return;   // no network, or an older database without this alert
            JSONArray a = new JSONArray(b);
            // Remembered across restarts, so reopening the app never repeats an old alert. An alert the server no longer lists is removed.
            android.content.SharedPreferences kept = getSharedPreferences("rs_alerts", MODE_PRIVATE);
            cancelShown.addAll(kept.getStringSet("notices", new HashSet<String>()));
            Set<String> live = new HashSet<>();
            for (int i = 0; i < a.length(); i++) { JSONObject c = a.optJSONObject(i); if (c != null) live.add(c.optString("id")); }
            for (String old : new java.util.ArrayList<>(cancelShown)) {
                if (live.contains(old)) continue;
                try { getSystemService(NotificationManager.class).cancel(idOf(ID_CANCEL, old)); } catch (Exception ignore) { }
                cancelShown.remove(old);
            }
            kept.edit().putStringSet("notices", new HashSet<>(live)).apply();
            for (int i = 0; i < a.length(); i++) {
                JSONObject c = a.optJSONObject(i);
                if (c == null) continue;
                String id = c.optString("id");
                if (id.isEmpty() || !cancelShown.add(id)) continue;
                boolean cancel = "ride_cancelled_by_rider".equals(c.optString("kind", "ride_cancelled_by_rider"));
                String text = c.optString("body") + (cancel ? " Open the app and tap Update route in Google Maps." : "");
                Notification n = new NotificationCompat.Builder(this, ALERT_CHANNEL)
                        .setContentTitle(c.optString("title", "A rider cancelled")).setContentText(text)
                        .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                        .setSmallIcon(android.R.drawable.ic_dialog_alert)
                        .setPriority(NotificationCompat.PRIORITY_HIGH)
                        .setDefaults(Notification.DEFAULT_ALL)
                        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                        .setAutoCancel(false)
                        .setContentIntent(openIntent())
                        .addAction(android.R.drawable.ic_menu_directions, cancel ? "Update route" : "Open", openIntent())
                        .build();
                try { getSystemService(NotificationManager.class).notify(idOf(ID_CANCEL, id), n); } catch (Exception ignore) { }
            }
        } catch (Exception ignore) { /* try again next time */ }
    }

    private final Set<String> propShown = new HashSet<>();   // new-pickup-time requests already shown (seat:time)
    private final java.util.Map<String, Integer> etaShown = new java.util.HashMap<>();   // seat -> minutes late we last warned about

    /** The driver asks for a later pickup time: tell the rider. Tapping opens the app, where Accept / Keep / Cancel for free are. */
    private void notifyProposal(JSONObject r, long newMs, long prevMs) {
        String id = r.optString("id"), who = r.optString("driver_name", "Your driver");
        String text = who + " is running late. New pickup time: " + clock(newMs) + (prevMs > 0 ? " (was " + clock(prevMs) + ")" : "") + ". Open the app to keep your ride, or cancel for free if you prefer.";
        Notification n = new NotificationCompat.Builder(this, ALERT_CHANNEL)
                .setContentTitle("Your driver is running late").setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(Notification.DEFAULT_ALL)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setContentIntent(openIntent())
                .build();
        try { getSystemService(NotificationManager.class).notify(idOf(ID_RIDER + 0x2000, id), n); } catch (Exception ignore) { }
    }

    /** The driver's live position says the pickup will be about N minutes late (3 or more): the rider can keep the ride or cancel for free. */
    private void notifyEta(JSONObject r, int mins) {
        String id = r.optString("id"), who = r.optString("driver_name", "Your driver");
        String text = who + " looks about " + mins + " minutes late (an estimate). Open the app to keep your ride or cancel for free. If you do nothing, the ride stays.";
        Notification n = new NotificationCompat.Builder(this, ALERT_CHANNEL)
                .setContentTitle(who + " may be late").setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(Notification.DEFAULT_ALL)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setContentIntent(openIntent())
                .build();
        try { getSystemService(NotificationManager.class).notify(idOf(ID_RIDER + 0x3000, id), n); } catch (Exception ignore) { }
    }

    private final Set<String> findShown = new HashSet<>();   // "a driver fits your ride" notices already shown

    /** A driver posted a trip that fits the rider's waiting request. Tapping opens the app to ask for a seat. */
    private void notifyFind(JSONObject f) {
        String id = f.optString("id"), text = f.optString("body", "A driver posted a trip that fits your request. Open the app to ask for a seat.");
        Notification n = new NotificationCompat.Builder(this, ALERT_CHANNEL)
                .setContentTitle(f.optString("title", "A driver fits your ride")).setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(Notification.DEFAULT_ALL)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setContentIntent(openIntent())
                .build();
        try { getSystemService(NotificationManager.class).notify(idOf(ID_RIDER + 0x4000, id), n); } catch (Exception ignore) { }
    }

    private final Set<String> lateShown = new HashSet<>();   // seats whose "running late" alert has been shown

    /** The driver is more than a minute past the rider's pickup time and has not arrived. */
    private void notifyLate(JSONObject r) {
        String id = r.optString("id"), who = r.optString("driver_name", "Your driver");
        long pickup = r.optLong("pickup_ms", 0);
        String text = pickup == 0 ? who + " has not arrived yet." : "Your pickup time was " + clock(pickup) + ". You can cancel for free if " + who + " has not arrived by " + clock(pickup + 3 * 60000L) + ".";
        Notification n = new NotificationCompat.Builder(this, ALERT_CHANNEL)
                .setContentTitle(who + " is running late").setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(Notification.DEFAULT_ALL)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setContentIntent(openIntent())
                .build();
        try { getSystemService(NotificationManager.class).notify(idOf(ID_RIDER + 0x1000, id), n); } catch (Exception ignore) { }
    }

    private void notifyRider(JSONObject r, String stage) {
        String id = r.optString("id"), who = r.optString("driver_name", "Your driver"), car = sOpt(r, "car"), note = sOpt(r, "meet_note");
        String title, text;
        if ("arrived".equals(stage)) {
            title = who + " has arrived";
            text = (car.isEmpty() ? "Look for your driver." : "Look for " + car + ".") + " Please come to the pickup spot now.";
        } else if ("on_my_way".equals(stage)) {
            title = who + " is on the way";
            text = car.isEmpty() ? "Get ready at the meeting spot." : "Look for " + car + ".";
        } else {
            title = "Seat confirmed";
            text = who + " accepted your seat." + (car.isEmpty() ? "" : " " + car + ".");
        }
        if (!note.isEmpty()) text += " Meeting spot: " + note;
        Notification n = new NotificationCompat.Builder(this, ALERT_CHANNEL)
                .setContentTitle(title).setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(openIntent())
                .build();
        try { getSystemService(NotificationManager.class).notify(idOf(ID_RIDER, id), n); } catch (Exception ignore) { }
    }

    /** Android keeps a pop-up on screen for only a few seconds, so while the car is at a stop and the button has not been tapped,
     *  pop it up again every 10 seconds (at most 90 times, about 15 minutes). The button also stays in the notification list the whole time. */
    private final java.util.Map<String, long[]> alertTimes = new java.util.HashMap<>();   // key -> { last time, times shown }
    /** A text from the server that may be JSON null: org.json would turn null into the word "null". */
    private static String sOpt(JSONObject o, String k) { return o == null || o.isNull(k) ? "" : o.optString(k, ""); }

    private boolean dueAlert(String key, long now) {
        long[] a = alertTimes.get(key);
        if (a == null) { alertTimes.put(key, new long[]{now, 1}); return true; }
        if (a[1] < 3 && now - a[0] >= 60000) { a[0] = now; a[1]++; return true; }   // at most 3 pop-ups, a minute apart
        return false;
    }

    private void headsUp(String matchId, String title, String text, String step, String button, String name) {
        int nid = idOf(ID_POP, matchId);
        // Swiping the pop-up away means "stop reminding me for this stop" (the quiet notification with the button stays in the list).
        String key = ("picked_up".equals(step) ? "pick:" : "drop:") + matchId;
        Intent quiet = new Intent(this, LocationService.class).setAction(ACTION_QUIET).putExtra("key", key).putExtra("nid", nid);
        PendingIntent quietPi = PendingIntent.getService(this, nid * 8 + 7, quiet, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new NotificationCompat.Builder(this, ALERT_CHANNEL)
                .setContentTitle(title).setContentText(text)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(Notification.DEFAULT_ALL)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setContentIntent(openIntent())
                .setDeleteIntent(quietPi)
                .addAction(0, button, stepIntent(step, matchId, name, nid))
                .addAction(0, "Not yet", quietPi)
                .build();
        try { getSystemService(NotificationManager.class).notify(nid, n); } catch (Exception ignore) { }
    }

    /** Calls ride_step_token. Returns an empty string on success, or the reason it failed. */
    private String stepCall(String matchId, String step) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url + "/rest/v1/rpc/ride_step_token").openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("apikey", key);
            try (OutputStream os = c.getOutputStream()) {
                os.write(new JSONObject().put("p_token", token).put("p_match", matchId).put("p_step", step).toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            if (code >= 200 && code < 300) return "";
            InputStream is = c.getErrorStream();
            StringBuilder sb = new StringBuilder();
            if (is != null) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(is))) {
                    String line;
                    while ((line = br.readLine()) != null && sb.length() < 600) sb.append(line);
                }
            }
            String msg = "Please open RideShare and try there.";
            try { msg = new JSONObject(sb.toString()).optString("message", msg); } catch (Exception ignore) { }
            return msg;
        } catch (Exception e) {
            return NO_NET;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** A step button was tapped in a notification. */
    private void doStep(String matchId, String step, String name, int nid) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        String err = stepCall(matchId, step);
        if (err.isEmpty()) {
            nm.cancel(idOf(ID_POP, matchId));
            nm.cancel(idOf(ID_STEP, matchId));
            pollAlerts();   // refresh right away: shows the next step, or clears the finished rider
        } else if (NO_NET.equals(err)) {
            queueStep(matchId, step, name);
            post2("Saved: " + name, "No signal right now. Your tap is saved and will be sent when you are back online.", ID_ERR + (nid & 0xfff));
        } else {
            post2("Could not update " + name, err, ID_ERR + (nid & 0xfff));
        }
    }

    static LocationService get() { return live; }

    static class StepResult { boolean ok; String message = ""; Uri nav; }

    /** What the next stop is, in plain words ("pick up Sam", "drop off Frankie", "your destination"), from the last route read. */
    String nextStopText() { return nextText.isEmpty() ? "your destination" : nextText; }
    private volatile String nextText = "";

    /** For a Picked up / Dropped off tap: records the step, then returns what to tell the driver and the Google Maps link for the stops that are left. */
    StepResult stepThenRoute(String matchId, String step, String name) {
        StepResult r = new StepResult();
        NotificationManager nm = getSystemService(NotificationManager.class);
        String err = stepCall(matchId, step);
        if (NO_NET.equals(err)) { queueStep(matchId, step, name); r.message = "No signal. Your tap for " + name + " is saved and will be sent when you are back online."; return r; }
        if (!err.isEmpty()) { r.message = err; return r; }
        r.ok = true;
        nm.cancel(idOf(ID_POP, matchId));
        nm.cancel(idOf(ID_STEP, matchId));
        r.nav = routeUri();
        r.message = ("picked_up".equals(step) ? name + " is in the car." : name + " is dropped off.") + " Next stop: " + nextStopText() + (r.nav != null ? ". Updating Google Maps." : ".");
        if (!io.isShutdown()) io.execute(this::pollAlerts);   // refresh the cards
        return r;
    }

    /** The Google Maps link for the stops that are left. Also remembers it as the route Maps has, so no "Your stops changed" alert follows. */
    Uri routeUri() {
        try {
            String b = rpc("driver_route_token", new JSONObject().put("p_token", token));
            Uri nav = b == null ? null : buildNavUri(new JSONObject(b));
            if (nav != null) {
                java.util.List<String> wps = new java.util.ArrayList<>(java.util.Arrays.asList(String.valueOf(nav.getQueryParameter("waypoints")).split("\\|")));
                java.util.Collections.sort(wps);
                getSharedPreferences("rideshare_tracking", MODE_PRIVATE).edit().putString("route_sig", nav.getQueryParameter("destination") + "#" + wps)
                        .putString("route_uri", nav.toString()).putString("route_state", "done").remove("route_gone_at").apply();
                try { getSystemService(NotificationManager.class).cancel(3000); } catch (Exception ignore) { }
            }
            return nav;
        } catch (Exception e) { return null; }
    }

    private PendingIntent answerIntent(String action, String id, String name, int nid) {
        Intent i = new Intent(this, LocationService.class).setAction(action).putExtra("match", id).putExtra("name", name).putExtra("nid", nid);
        return PendingIntent.getService(this, nid * 2 + (ACTION_ACCEPT.equals(action) ? 1 : 2), i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** "+4 min detour (+1.8 km). Total +9 of 15 min" from the numbers the database sends with the request (empty if it did not send any). */
    private static String detourText(JSONObject p) {
        if (p.isNull("detour_min")) return "";
        StringBuilder b = new StringBuilder("+").append(Math.round(p.optDouble("detour_min", 0))).append(" min detour");
        if (!p.isNull("detour_km") && p.optDouble("detour_km", 0) > 0.05) b.append(" (+").append(String.format(java.util.Locale.US, "%.1f", p.optDouble("detour_km", 0))).append(" km)");
        if (!p.isNull("total_min") && !p.isNull("limit_min")) {
            b.append(". Total +").append(Math.round(p.optDouble("total_min", 0))).append(" of ").append(Math.round(p.optDouble("limit_min", 0))).append(" min");
            if (!p.isNull("limit_km") && !p.isNull("total_km")) b.append(", +").append(String.format(java.util.Locale.US, "%.1f", p.optDouble("total_km", 0))).append(" of ").append(Math.round(p.optDouble("limit_km", 0))).append(" km");
        }
        return b.toString();
    }

    /** "Leave by 7:48" for a driver who has not set off, "About 9 min to reach them" for one who is driving (empty when the database sent nothing). */
    private static String leaveText(JSONObject p) {
        JSONObject l = p.optJSONObject("leave");
        if (l == null || !l.optBoolean("ok", false)) return "";
        if (l.optBoolean("moving", false)) return "About " + Math.max(1, Math.round(l.optDouble("offset_min", 1))) + " min to reach them";
        if (l.isNull("leave_by_ms")) return "";
        long ms = l.optLong("leave_by_ms");
        return ms < System.currentTimeMillis() ? "Too late to reach them in time" : "Leave by " + clock(ms);
    }

    private static String clock(long ms) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("h:mm a", java.util.Locale.US);
        f.setTimeZone(java.util.TimeZone.getTimeZone("America/Vancouver"));
        return f.format(new java.util.Date(ms));
    }

    /** Reminders for riders the driver accepted but has not set off for: 5 minutes before the leave-by time, at it, and a minute past it. Each shows once. */
    private final java.util.Map<String, Integer> leaveStage = new java.util.HashMap<>();   // the riders' ids -> the last reminder shown (1, 2 or 3)
    static volatile long leaveTestAt = 0;   // admin test: pretend a rider must be left for at this time (set from the test tools)
    private void handleLeave(JSONArray lv) {
        if (leaveTestAt > 0 && System.currentTimeMillis() < leaveTestAt + 600000) {
            try { lv = new JSONArray().put(new JSONObject().put("id", "test").put("name", "Test rider").put("leave_by_ms", leaveTestAt)); } catch (Exception ignore) { }
        } else if (leaveTestAt > 0) leaveTestAt = 0;
        if (lv == null || lv.length() == 0) {   // nobody waiting for the driver to set off, or the driver is already moving
            if (!leaveStage.isEmpty()) { leaveStage.clear(); try { getSystemService(NotificationManager.class).cancel(ID_LEAVE); } catch (Exception ignore) { } }
            return;
        }
        long soonest = Long.MAX_VALUE; String who = "your rider"; StringBuilder ids = new StringBuilder();
        for (int i = 0; i < lv.length(); i++) {
            JSONObject z = lv.optJSONObject(i);
            if (z == null || z.optLong("leave_by_ms", 0) == 0) continue;
            if (ids.length() > 0) ids.append(',');
            ids.append(z.optString("id"));
            if (z.optLong("leave_by_ms") < soonest) { soonest = z.optLong("leave_by_ms"); who = z.optString("name", "your rider"); }
        }
        if (soonest == Long.MAX_VALUE) return;
        long rem = soonest - System.currentTimeMillis();
        int stage = rem <= -60000 ? 3 : rem <= 0 ? 2 : rem <= 300000 ? 1 : 0;
        android.util.Log.d("RideShareLeave", "leave-by in " + (rem / 1000) + " s, stage " + stage + ", shown " + leaveStage.get(ids.toString()));
        if (stage == 0) return;
        String key = ids.toString();
        Integer shown = leaveStage.get(key);
        if (shown != null && shown >= stage) return;
        leaveStage.put(key, stage);
        String title, text;
        if (stage == 1) { title = "Leave in " + Math.max(1, Math.round(rem / 60000.0)) + " minutes"; text = "To reach " + who + " in time, leave by " + clock(soonest) + "."; }
        else if (stage == 2) { title = "Time to leave now"; text = "Leave now to reach " + who + " in their ready time."; }
        else { title = "You are past your leave-by time"; text = who + " may not be reached in time. Leave now, or cancel your offer."; }
        // "I'm leaving" opens RideShare, which runs Start trip: tells the riders and hands over to Google Maps (Android only lets an opened screen start Maps).
        Intent go = new Intent(Intent.ACTION_VIEW, Uri.parse("ca.rideshare.app://start-trip"))
                .setClass(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent goPi = PendingIntent.getActivity(this, 70, go, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Intent cancel = new Intent(Intent.ACTION_VIEW, Uri.parse("ca.rideshare.app://cancel-offer"))
                .setClass(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent cancelPi = PendingIntent.getActivity(this, 71, cancel, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new NotificationCompat.Builder(this, ALERT_CHANNEL)
                .setContentTitle(title).setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(Notification.DEFAULT_ALL)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setContentIntent(openIntent())
                .addAction(0, "I'm leaving", goPi)
                .addAction(0, "Cancel my offer", cancelPi)
                .build();
        try { getSystemService(NotificationManager.class).notify(ID_LEAVE, n); } catch (Exception ignore) { }
    }

    /** "I'm leaving" on a reminder: tells every waiting rider that the driver is on the way (the same step as Start trip). */
    private void doLeaveGo(String ids) {
        String bad = "";
        for (String id : ids.split(",")) {
            if (id.isEmpty()) continue;
            if ("test".equals(id)) { leaveTestAt = 0; continue; }   // the admin test rider is not a real ride
            String err = stepCall(id, "on_my_way");
            if (NO_NET.equals(err)) queueStep(id, "on_my_way", "your rider");
            else if (!err.isEmpty()) bad = err;
        }
        try { getSystemService(NotificationManager.class).cancel(ID_LEAVE); } catch (Exception ignore) { }
        leaveStage.clear();
        if (!bad.isEmpty()) post2("Could not tell your riders", bad, ID_ERR + 7);
        pollAlerts();
    }

    /** The one-line version for the small notification: "+2 min detour. Leave by 11:56 PM". */
    private static String shortDetail(String dt, String lt) {
        String first = dt.contains(". ") ? dt.substring(0, dt.indexOf(". ")) : dt;
        if (first.endsWith(".")) first = first.substring(0, first.length() - 1);
        String l = lt.endsWith(".") ? lt.substring(0, lt.length() - 1) : lt;
        return first.isEmpty() ? l : l.isEmpty() ? first : first + " \u00B7 " + l;
    }

    private void announce(String id, String name, String pickup, String dropoff, String detour, String shortDetail) {
        final int nid = idOf(ID_REQ, id);
        Intent open = new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        // three short lines even when small (name, route, detour and leave-by), more lines when expanded
        android.widget.RemoteViews small = new android.widget.RemoteViews(getPackageName(), R.layout.notif_request);
        android.widget.RemoteViews big = new android.widget.RemoteViews(getPackageName(), R.layout.notif_request_big);
        for (android.widget.RemoteViews rv : new android.widget.RemoteViews[]{small, big}) {
            rv.setTextViewText(R.id.req_title, name + " asked for a seat");
            rv.setTextViewText(R.id.req_route, pickup + " to " + dropoff);
        }
        small.setTextViewText(R.id.req_detail, shortDetail.isEmpty() ? "Accept or decline below" : shortDetail);
        big.setTextViewText(R.id.req_detail, detour.isEmpty() ? "Accept or decline below" : detour.replace(". ", "\n"));
        Notification n = new NotificationCompat.Builder(this, ALERT_CHANNEL)
                .setContentTitle(name + " asked for a seat")
                .setContentText(pickup + " to " + dropoff)
                .setStyle(new NotificationCompat.DecoratedCustomViewStyle())
                .setCustomContentView(small)
                .setCustomBigContentView(big)
                .setCustomHeadsUpContentView(small)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(Notification.DEFAULT_ALL)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .addAction(0, "Accept", answerIntent(ACTION_ACCEPT, id, name, nid))
                .addAction(0, "Decline", answerIntent(ACTION_DECLINE, id, name, nid))
                .build();
        try {
            getSystemService(NotificationManager.class).notify(nid, n);
        } catch (Exception e) {
            // notifications are blocked: the alert is lost, the request is still waiting in the app
        }
    }

    private void handleAnswer(Intent intent) {
        if (ACTION_QUIET.equals(intent.getAction())) {   // the pop-up was swiped away: no more reminders for this stop
            String key = intent.getStringExtra("key");
            if (key != null) alertTimes.put(key, new long[]{System.currentTimeMillis(), 99});
            int qn = intent.getIntExtra("nid", 0);
            if (qn != 0) { try { getSystemService(NotificationManager.class).cancel(qn); } catch (Exception ignore) { } }   // the Not yet button closes the pop-up
            return;
        }
        if (ACTION_LEAVE_GO.equals(intent.getAction())) {
            final String ids = intent.getStringExtra("matches");
            if (ids != null && !io.isShutdown()) io.execute(() -> doLeaveGo(ids));
            return;
        }
        if (ACTION_STEP.equals(intent.getAction())) {
            final String mid = intent.getStringExtra("match"), step = intent.getStringExtra("step");
            final String nm2 = intent.getStringExtra("name") == null ? "The rider" : intent.getStringExtra("name");
            final int nid2 = intent.getIntExtra("nid", 0);
            if (mid != null && step != null && !io.isShutdown()) io.execute(() -> doStep(mid, step, nm2, nid2));
            return;
        }
        final boolean accept = ACTION_ACCEPT.equals(intent.getAction());
        final String id = intent.getStringExtra("match");
        final String name = intent.getStringExtra("name") == null ? "The rider" : intent.getStringExtra("name");
        final int nid = intent.getIntExtra("nid", 0);
        if (id == null || io.isShutdown()) return;
        io.execute(() -> answer(id, name, accept, nid));
    }

    /** Accepts or declines a request with the same rules as the app. Returns "" on success, NO_NET without signal, or the reason it failed. */
    private String answerCall(String id, boolean accept) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url + "/rest/v1/rpc/respond_match_token").openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("apikey", key);
            try (OutputStream os = c.getOutputStream()) {
                os.write(new JSONObject().put("p_token", token).put("p_match", id).put("p_accept", accept).toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            if (code >= 200 && code < 300) return "";
            InputStream is = c.getErrorStream();
            StringBuilder sb = new StringBuilder();
            if (is != null) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(is))) {
                    String line;
                    while ((line = br.readLine()) != null && sb.length() < 4000) sb.append(line);
                }
            }
            String msg = "Please open RideShare and try there.";
            try { msg = new JSONObject(sb.toString()).optString("message", msg); } catch (Exception ignore) { }
            return msg;
        } catch (Exception e) {
            return NO_NET;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void answer(String id, String name, boolean accept, int nid) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        String e = answerCall(id, accept);
        if (e.isEmpty()) {
            nm.cancel(nid);
            if (accept) routeAlert(name);
        } else if (NO_NET.equals(e)) {
            queueAnswer(id, name, accept);
            post2("Saved: " + (accept ? "Accept " : "Decline ") + name, "No signal right now. Your answer is saved and will be sent when you are back online (for up to 10 minutes).", ID_ERR + (nid & 0xfff));
        } else {
            nm.cancel(nid);
            post2("Could not answer " + name, e, ID_ERR + (nid & 0xfff));
        }
    }

    // ---------- taps made without signal are saved on the phone and sent later, in order ----------
    private final Object pendLock = new Object();
    private void queueItem(JSONObject o) {
        synchronized (pendLock) {
            try {
                SharedPreferences sp = getSharedPreferences("rideshare_pending", MODE_PRIVATE);
                JSONArray a = new JSONArray(sp.getString("items", "[]"));
                for (int i = 0; i < a.length(); i++) {
                    JSONObject x = a.optJSONObject(i);
                    if (x != null && x.optString("t").equals(o.optString("t")) && x.optString("match").equals(o.optString("match")) && x.optString("step").equals(o.optString("step"))) return;
                }
                a.put(o);
                sp.edit().putString("items", a.toString()).apply();
            } catch (Exception ignore) { }
        }
    }
    private void queueStep(String id, String step, String name) {
        try { queueItem(new JSONObject().put("t", "step").put("match", id).put("step", step).put("name", name).put("ts", System.currentTimeMillis())); } catch (Exception ignore) { }
    }
    private void queueAnswer(String id, String name, boolean accept) {
        try { queueItem(new JSONObject().put("t", "answer").put("match", id).put("accept", accept).put("name", name).put("ts", System.currentTimeMillis())); } catch (Exception ignore) { }
    }
    private void flushPending() {
        synchronized (pendLock) {
            try {
                SharedPreferences sp = getSharedPreferences("rideshare_pending", MODE_PRIVATE);
                JSONArray a = new JSONArray(sp.getString("items", "[]"));
                if (a.length() == 0) return;
                JSONArray keep = new JSONArray();
                boolean offline = false;
                long now = System.currentTimeMillis();
                NotificationManager nm = getSystemService(NotificationManager.class);
                for (int i = 0; i < a.length(); i++) {
                    JSONObject it = a.optJSONObject(i);
                    if (it == null) continue;
                    if (offline) { keep.put(it); continue; }
                    boolean isAnswer = "answer".equals(it.optString("t"));
                    long age = now - it.optLong("ts", 0);
                    String id = it.optString("match"), name = it.optString("name", "The rider");
                    if (age > (isAnswer ? 10 * 60 * 1000L : 3 * 3600 * 1000L)) {
                        if (isAnswer) post2("Answer not sent", name + ": it took too long without signal. Open RideShare to check.", ID_ERR + (idOf(ID_ERR, id) & 0xfff));
                        continue;
                    }
                    String e = isAnswer ? answerCall(id, it.optBoolean("accept")) : stepCall(id, it.optString("step"));
                    if (NO_NET.equals(e)) { offline = true; keep.put(it); continue; }
                    if (e.isEmpty()) {
                        if (isAnswer) { nm.cancel(idOf(ID_REQ, id)); if (it.optBoolean("accept")) routeAlert(name); }
                        else { nm.cancel(idOf(ID_POP, id)); nm.cancel(idOf(ID_STEP, id)); }
                    }
                    // any other reason (already done, no longer allowed): drop it quietly
                }
                sp.edit().putString("items", keep.toString()).apply();
            } catch (Exception ignore) { }
        }
    }

    // ---------- a fresh, accurate, nearly stopped position ----------
    private boolean freshAccurate(Location loc, boolean needSlow) {
        if (fakeActive()) return true;
        if (loc == null || System.currentTimeMillis() - loc.getTime() > 20000) return false;
        if (loc.hasAccuracy() && loc.getAccuracy() > 50f) return false;
        return !needSlow || !loc.hasSpeed() || loc.getSpeed() < 3.0f;   // under about 11 km/h
    }

    /** "Your driver has arrived" is sent only when the car is close to the pickup, nearly stopped, and the position is fresh and accurate for 8 seconds. */
    private void autoArrive(String id, String name, Location loc, double lat, double lng, long now) {
        boolean close = meters(loc.getLatitude(), loc.getLongitude(), lat, lng) <= ARRIVE_M;
        if (!close || !freshAccurate(loc, true)) { arriveSince.remove(id); return; }
        Long since = arriveSince.get(id);
        if (since == null) { arriveSince.put(id, now); return; }
        if (now - since < 8000 || !arriveSent.add(id)) return;
        String e = stepCall(id, "arrived");
        if (NO_NET.equals(e)) queueStep(id, "arrived", name);
        else if (!e.isEmpty()) arriveSent.remove(id);
    }

    private void loadRiderStages() {
        try {
            JSONObject o = new JSONObject(getSharedPreferences("rideshare_tracking", MODE_PRIVATE).getString("rider_stages", "{}"));
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) { String k = it.next(); riderStage.put(k, o.optString(k)); }
        } catch (Exception ignore) { }
    }
    private void saveRiderStages() {
        try {
            JSONObject o = new JSONObject();
            for (java.util.Map.Entry<String, String> e : riderStage.entrySet()) o.put(e.getKey(), e.getValue());
            getSharedPreferences("rideshare_tracking", MODE_PRIVATE).edit().putString("rider_stages", o.toString()).apply();
        } catch (Exception ignore) { }
    }

    /** After an accept: one tap in the notification re-starts Google Maps with every remaining stop, including the new rider.
     *  (Android only lets the driver's own tap start Maps, so the notification is the tap.) If the route cannot be built, the tap opens RideShare's trip plan instead. */
    private void routeAlert(String name) {
        PendingIntent pi = null;
        String text = "Tap to preview your trip and stops, then start when you are ready.";
        try {
            String b = rpc("driver_route_token", new JSONObject().put("p_token", token));
            Uri nav = b == null ? null : buildNavUri(new JSONObject(b));
            if (nav != null) {
                // Only alert when the set of stops really changed since the last "Update route"; the same stops again is not news.
                java.util.List<String> wps = new java.util.ArrayList<>(java.util.Arrays.asList(String.valueOf(nav.getQueryParameter("waypoints")).split("\\|")));
                java.util.Collections.sort(wps);
                String sig = nav.getQueryParameter("destination") + "#" + wps;
                SharedPreferences rp = getSharedPreferences("rideshare_tracking", MODE_PRIVATE);
                if (sig.equals(rp.getString("route_sig", ""))) return;
                rp.edit().putString("route_sig", sig).putString("route_uri", nav.toString()).putString("route_name", name).putString("route_state", "shown").apply();
            }
            postRoute(name, nav);
            return;
        } catch (Exception ignore) { /* fall back to the trip plan */ }
        postRoute(name, null);
    }

    /** The stops left to visit changed (Picked up, Dropped off, a rider added or cancelled): tell the driver to update Google Maps. */
    /** The name of a rider who was on this trip last poll, had not been picked up, and is gone now = the rider cancelled (null if nobody did). Also remembers this poll's riders. */
    private String cancelledRider(SharedPreferences rp) {
        String who = null;
        try {
            JSONObject prev = new JSONObject(rp.getString("ride_stages", "{}")), cur = new JSONObject();
            Set<String> ids = new HashSet<>();
            for (int i = 0; i < rides.length(); i++) {
                JSONObject r = rides.optJSONObject(i); if (r == null) continue;
                String id = r.optString("id"); ids.add(id);
                cur.put(id, r.optString("stage") + "|" + r.optString("name", "A rider"));
            }
            java.util.Iterator<String> it = prev.keys();
            while (it.hasNext()) {
                String id = it.next(); if (ids.contains(id)) continue;
                String v = prev.optString(id); int bar = v.indexOf('|');
                String stage = bar < 0 ? v : v.substring(0, bar), name = bar < 0 ? "A rider" : v.substring(bar + 1);
                if (!"picked_up".equals(stage) && !"dropped_off".equals(stage)) who = name;   // gone before the pickup: cancelled
            }
            rp.edit().putString("ride_stages", cur.toString()).apply();
        } catch (Exception ignore) { }
        return who;
    }

    private void routeWatch() {
        SharedPreferences rp = getSharedPreferences("rideshare_tracking", MODE_PRIVATE);
        String cancelledBy = cancelledRider(rp);
        String last = rp.getString("route_sig", "");
        if (rides.length() == 0 && last.isEmpty()) return;   // no ride under way and no route handed to Maps
        try {
            String b = rpc("driver_route_token", new JSONObject().put("p_token", token));
            Uri nav = b == null ? null : buildNavUri(new JSONObject(b));
            if (nav == null) return;
            java.util.List<String> wps = new java.util.ArrayList<>(java.util.Arrays.asList(String.valueOf(nav.getQueryParameter("waypoints")).split("\\|")));
            java.util.Collections.sort(wps);
            String sig = nav.getQueryParameter("destination") + "#" + wps;
            if (sig.equals(last)) return;
            if (last.isEmpty()) { rp.edit().putString("route_sig", sig).putString("route_uri", nav.toString()).putString("route_state", "done").apply(); return; }   // first look: Maps already has this route
            String label = cancelledBy != null ? "cancel:" + cancelledBy : "Your stops";
            rp.edit().putString("route_sig", sig).putString("route_uri", nav.toString()).putString("route_name", label).putString("route_state", "shown").apply();
            postRoute(label, nav);
        } catch (Exception ignore) { /* try again next poll */ }
    }

    /** The "Update route" alert. Tapping it opens Google Maps and clears it for good. Swiping it away without a tap brings it back (see repostRouteIfDismissed). */
    private void postRoute(String name, Uri nav) {
        PendingIntent pi = null;
        String text = "Tap to preview your trip and stops, then start when you are ready.";
        boolean cancelled = name != null && name.startsWith("cancel:");
        String who = cancelled ? name.substring(7) : name;
        if (nav != null) {
            Intent maps = new Intent(this, RouteGoActivity.class).setData(nav).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);   // records the tap, then opens Google Maps
            pi = PendingIntent.getActivity(this, 8, maps, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            String wp = nav.getQueryParameter("waypoints");
            boolean straight = wp == null || wp.isEmpty();   // no rider stops left: just the trip's destination
            if (cancelled) text = straight ? "Tap to update Google Maps and go straight to your destination." : "Tap to update Google Maps with the stops that are left.";
            else text = "Your stops".equals(name) ? "Tap to update Google Maps with the stops that are left." : "Tap to update your route in Google Maps. Navigation restarts with the new stop.";
        }
        if (pi == null) {
            Intent link = new Intent(Intent.ACTION_VIEW, Uri.parse("ca.rideshare.app://plan"))
                    .setClass(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            pi = PendingIntent.getActivity(this, 7, link, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        }
        Notification n = new NotificationCompat.Builder(this, ALERT_CHANNEL)
                .setContentTitle(cancelled ? who + " cancelled" : "Your stops".equals(name) ? "Your stops changed" : name + " is added to your trip")
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(Notification.DEFAULT_ALL)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setDeleteIntent(PendingIntent.getBroadcast(this, 9, new Intent(this, RouteDismissReceiver.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .addAction(0, "Update route", pi)
                .addAction(0, "Dismiss", PendingIntent.getBroadcast(this, 10, new Intent(this, RouteDismissReceiver.class).putExtra("stop", true), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .build();
        try { getSystemService(NotificationManager.class).notify(3000, n); } catch (Exception ignore) { }
    }

    /** The driver swiped the alert away without tapping it: show it again after a minute, until they tap Update route (or the trip ends). */
    private void repostRouteIfDismissed() {
        SharedPreferences rp = getSharedPreferences("rideshare_tracking", MODE_PRIVATE);
        String st = rp.getString("route_state", "");
        if (!"shown".equals(st) && !"dismissed".equals(st)) return;   // nothing waiting, or the driver tapped it / pressed Dismiss
        boolean present = false;
        try { for (android.service.notification.StatusBarNotification sn : getSystemService(NotificationManager.class).getActiveNotifications()) if (sn.getId() == 3000) present = true; } catch (Exception ignore) { present = "shown".equals(st); }
        long now = System.currentTimeMillis();
        if (present) { if (rp.getLong("route_gone_at", 0) != 0) rp.edit().remove("route_gone_at").apply(); return; }
        long gone = rp.getLong("route_gone_at", 0);
        if (gone == 0) { rp.edit().putLong("route_gone_at", now).apply(); return; }   // just disappeared: wait a minute before showing it again
        if (now - gone < 60000) return;
        String u = rp.getString("route_uri", "");
        rp.edit().putString("route_state", "shown").remove("route_gone_at").apply();
        postRoute(rp.getString("route_name", "Your rider"), u.isEmpty() ? null : Uri.parse(u));
    }

    private void clearRoute() {
        getSharedPreferences("rideshare_tracking", MODE_PRIVATE).edit().remove("route_sig").remove("route_uri").remove("route_name").remove("route_state").remove("route_dismissed_at").remove("route_gone_at").remove("ride_stages").apply();
        try { getSystemService(NotificationManager.class).cancel(3000); } catch (Exception ignore) { }
    }

    /** A Google Maps link that starts navigation through every remaining stop (nearest next, a pickup before its drop-off), ending at the destination. */
    private Uri buildNavUri(JSONObject o) {
        JSONArray st = o.optJSONArray("stops");
        java.util.List<double[]> stops = new java.util.ArrayList<>();   // { lat, lng, 0 pick / 1 drop, match index }
        java.util.List<String> ids = new java.util.ArrayList<>();
        java.util.Set<String> hasPick = new HashSet<>();
        java.util.Map<Integer, String> stopNames = new java.util.HashMap<>();
        if (st != null) {
            for (int i = 0; i < st.length(); i++) {
                JSONObject s = st.optJSONObject(i);
                if (s == null || s.isNull("lat") || s.isNull("lng")) continue;
                String id = s.optString("match_id");
                int ix = ids.indexOf(id); if (ix < 0) { ids.add(id); ix = ids.size() - 1; }
                boolean pick = "pick".equals(s.optString("type"));
                if (pick) hasPick.add(id);
                stopNames.put(ix, s.optString("name", "your rider"));
                stops.add(new double[]{s.optDouble("lat"), s.optDouble("lng"), pick ? 0 : 1, ix});
            }
        }
        double dlat = o.isNull("dest_lat") ? Double.NaN : o.optDouble("dest_lat"), dlng = o.isNull("dest_lng") ? Double.NaN : o.optDouble("dest_lng");
        if (stops.isEmpty() && (Double.isNaN(dlat) || Double.isNaN(dlng))) return null;
        Location here = fakeActive() ? fakeLocation() : lastLoc;
        double cl = here != null ? here.getLatitude() : (stops.isEmpty() ? dlat : stops.get(0)[0]), cn = here != null ? here.getLongitude() : (stops.isEmpty() ? dlng : stops.get(0)[1]);
        java.util.Set<Integer> picked = new HashSet<>();
        for (int i = 0; i < ids.size(); i++) if (!hasPick.contains(ids.get(i))) picked.add(i);   // already on board: only the drop-off is left
        java.util.List<double[]> order = new java.util.ArrayList<>();
        java.util.List<double[]> left = new java.util.ArrayList<>(stops);
        while (!left.isEmpty()) {
            double[] best = null; double bd = Double.MAX_VALUE;
            for (double[] x : left) {
                if (x[2] == 1 && !picked.contains((int) x[3])) continue;   // a drop-off only after its pickup
                double dd = meters(cl, cn, x[0], x[1]);
                if (dd < bd) { bd = dd; best = x; }
            }
            if (best == null) best = left.get(0);
            left.remove(best); order.add(best); cl = best[0]; cn = best[1];
            if (best[2] == 0) picked.add((int) best[3]);
        }
        nextText = order.isEmpty() ? "your destination" : (order.get(0)[2] == 0 ? "pick up " : "drop off ") + stopNames.get((int) order.get(0)[3]);
        double[] last = null;
        if (Double.isNaN(dlat) || Double.isNaN(dlng)) { last = order.remove(order.size() - 1); dlat = last[0]; dlng = last[1]; }
        StringBuilder wp = new StringBuilder();
        int n = 0;
        for (double[] x : order) { if (n++ >= 9) break; if (wp.length() > 0) wp.append('|'); wp.append(x[0]).append(',').append(x[1]); }
        String u = "https://www.google.com/maps/dir/?api=1&travelmode=driving&dir_action=navigate&destination=" + dlat + "," + dlng + (wp.length() > 0 ? "&waypoints=" + Uri.encode(wp.toString()) : "");
        return Uri.parse(u);
    }

    private void post2(String title, String text, int id) {
        Notification n = new NotificationCompat.Builder(this, ALERT_CHANNEL)
                .setContentTitle(title).setContentText(text).setSmallIcon(android.R.drawable.ic_dialog_info)
                .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).build();
        try { getSystemService(NotificationManager.class).notify(id, n); } catch (Exception ignore) { }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel al = new NotificationChannel(ALERT_CHANNEL, "Seat requests", NotificationManager.IMPORTANCE_HIGH);
            al.setDescription("An alert when a rider asks for a seat while you are driving");
            al.setBypassDnd(true); // only honoured once the phone's owner allows it in settings (RideShare asks for that)
            getSystemService(NotificationManager.class).createNotificationChannel(al);
        }
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel st = new NotificationChannel(STEPS_CHANNEL, "Trip steps", NotificationManager.IMPORTANCE_LOW);
            st.setDescription("The next step of each ride (Picked up, Dropped off), one tap each");
            getSystemService(NotificationManager.class).createNotificationChannel(st);
        }
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Location sharing", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shown while RideShare shares your location during a trip");
            getSystemService(NotificationManager.class).createNotificationChannel(ch);
        }
    }

    @Override
    public void onDestroy() {
        clearRoute();
        if (live == this) live = null;
        main.post(this::hideBubble);
        running = false;
        main.removeCallbacks(poller);
        main.removeCallbacks(fakeLoop);
        autopilot = false; fakeUntil = 0;
        polling = false;
        if (client != null && callback != null) client.removeLocationUpdates(callback);
        callback = null;
        io.shutdown();
        getSharedPreferences("rideshare_tracking", MODE_PRIVATE).edit().clear().apply();
        super.onDestroy();
    }
}
