package io.github.yixing233.hyperduo;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.TransportInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.telephony.ServiceState;
import android.telephony.SignalStrength;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyDisplayInfo;
import android.telephony.TelephonyManager;

/**
 * AOSP / LineageOS signal tracker (ported from TrioAosp TrioState.java).
 * All callbacks run on the SystemUI main thread.
 */
final class AospSignalTracker {

    /** 0..4, or -1 when Wi-Fi is not connected. */
    static volatile int wifiLevel = -1;

    /** 0..4, or -1 when there is no usable SIM. */
    static volatile int signalLevel = -1;

    /** "5G", "4G", "3G", "2G" or "" when unknown / no service. */
    static volatile String netType = "";

    private static boolean sStarted;
    private static Context sCtx;
    private static Network sWifiNet;
    private static WifiManager sWifi;
    private static TelephonyManager sTm;
    private static Object sMobileCallback;
    private static int sLevel;
    private static boolean sInService;
    private static int sBaseType = TelephonyManager.NETWORK_TYPE_UNKNOWN;
    private static int sOverride = TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE;

    private AospSignalTracker() {
    }

    static void start(Context ctx) {
        if (sStarted || ctx == null) {
            return;
        }
        sStarted = true;
        final Context app = ctx.getApplicationContext();
        sCtx = app != null ? app : ctx;
        try {
            startWifi();
        } catch (Throwable t) {
            TrioHooks.log(TrioHooks.LOG_WARN, "AOSP wifi start failed: " + t);
        }
        try {
            startMobile();
        } catch (Throwable t) {
            TrioHooks.log(TrioHooks.LOG_WARN, "AOSP mobile start failed: " + t);
        }
    }

    private static void changed() {
        TrioHooks.invalidateHosts();
    }

    // ---- Wi-Fi ----------------------------------------------------------

    @SuppressLint("MissingPermission")
    private static void startWifi() {
        sWifi = sCtx.getSystemService(WifiManager.class);
        final ConnectivityManager cm = sCtx.getSystemService(ConnectivityManager.class);
        if (cm == null) {
            return;
        }
        final NetworkRequest req = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build();
        cm.registerNetworkCallback(req, new ConnectivityManager.NetworkCallback() {
            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                final TransportInfo info = caps.getTransportInfo();
                int level = 0;
                if (info instanceof WifiInfo) {
                    final int rssi = ((WifiInfo) info).getRssi();
                    if (rssi > -127 && sWifi != null) {
                        level = sWifi.calculateSignalLevel(rssi);
                    }
                }
                sWifiNet = network;
                level = Math.max(0, Math.min(4, level));
                if (level != wifiLevel) {
                    wifiLevel = level;
                    changed();
                }
            }

            @Override
            public void onLost(Network network) {
                if (network.equals(sWifiNet) || sWifiNet == null) {
                    sWifiNet = null;
                    if (wifiLevel != -1) {
                        wifiLevel = -1;
                        changed();
                    }
                }
            }
        }, new Handler(Looper.getMainLooper()));
    }

    // ---- Mobile ---------------------------------------------------------

    @SuppressLint("NewApi")
    private static final class MobileCallback extends TelephonyCallback implements
            TelephonyCallback.SignalStrengthsListener,
            TelephonyCallback.ServiceStateListener,
            TelephonyCallback.DisplayInfoListener {

        @Override
        public void onSignalStrengthsChanged(SignalStrength s) {
            if (s != null) {
                sLevel = s.getLevel();
            }
            publishMobile();
        }

        @Override
        public void onServiceStateChanged(ServiceState s) {
            sInService = s != null && s.getState() == ServiceState.STATE_IN_SERVICE;
            publishMobile();
        }

        @Override
        public void onDisplayInfoChanged(TelephonyDisplayInfo d) {
            if (d != null) {
                sBaseType = d.getNetworkType();
                sOverride = d.getOverrideNetworkType();
            }
            publishMobile();
        }
    }

    private static void startMobile() {
        registerMobile();
        final IntentFilter f = new IntentFilter();
        f.addAction("android.intent.action.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED");
        f.addAction("android.intent.action.SIM_STATE_CHANGED");
        final BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                registerMobile();
            }
        };
        final Handler mainHandler = new Handler(Looper.getMainLooper());
        if (Build.VERSION.SDK_INT >= 33) {
            sCtx.registerReceiver(receiver, f, null, mainHandler, Context.RECEIVER_EXPORTED);
        } else {
            sCtx.registerReceiver(receiver, f, null, mainHandler);
        }
    }

    @SuppressLint({"MissingPermission", "NewApi"})
    private static void registerMobile() {
        if (Build.VERSION.SDK_INT < 31) {
            return;
        }
        try {
            if (sTm != null && sMobileCallback instanceof TelephonyCallback) {
                sTm.unregisterTelephonyCallback((TelephonyCallback) sMobileCallback);
            }
        } catch (Throwable ignored) {
            // nothing registered yet
        }
        final TelephonyManager base = sCtx.getSystemService(TelephonyManager.class);
        if (base == null) {
            return;
        }
        final int subId = SubscriptionManager.getDefaultDataSubscriptionId();
        sTm = (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID)
                ? base.createForSubscriptionId(subId)
                : base;
        final MobileCallback cb = new MobileCallback();
        sMobileCallback = cb;
        sTm.registerTelephonyCallback(sCtx.getMainExecutor(), cb);
        publishMobile();
    }

    private static void publishMobile() {
        int level = -1;
        String type = "";
        final boolean hasSim = sTm != null
                && sTm.getSimState() != TelephonyManager.SIM_STATE_ABSENT;
        if (hasSim) {
            level = sInService ? Math.max(0, Math.min(4, sLevel)) : 0;
            if (sInService) {
                type = typeLabel(sBaseType, sOverride);
            }
        }
        if (level != signalLevel || !type.equals(netType)) {
            signalLevel = level;
            netType = type;
            changed();
        }
    }

    @SuppressLint("InlinedApi")
    private static String typeLabel(int base, int override) {
        if (Build.VERSION.SDK_INT >= 30) {
            if (override == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA
                    || override == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED) {
                return "5G";
            }
        }
        switch (base) {
            case TelephonyManager.NETWORK_TYPE_NR:
                return "5G";
            case TelephonyManager.NETWORK_TYPE_LTE:
            case TelephonyManager.NETWORK_TYPE_IWLAN:
                return "4G";
            case TelephonyManager.NETWORK_TYPE_UMTS:
            case TelephonyManager.NETWORK_TYPE_HSDPA:
            case TelephonyManager.NETWORK_TYPE_HSUPA:
            case TelephonyManager.NETWORK_TYPE_HSPA:
            case TelephonyManager.NETWORK_TYPE_HSPAP:
            case TelephonyManager.NETWORK_TYPE_TD_SCDMA:
            case TelephonyManager.NETWORK_TYPE_EVDO_0:
            case TelephonyManager.NETWORK_TYPE_EVDO_A:
            case TelephonyManager.NETWORK_TYPE_EVDO_B:
            case TelephonyManager.NETWORK_TYPE_EHRPD:
                return "3G";
            case TelephonyManager.NETWORK_TYPE_GPRS:
            case TelephonyManager.NETWORK_TYPE_EDGE:
            case TelephonyManager.NETWORK_TYPE_CDMA:
            case TelephonyManager.NETWORK_TYPE_1xRTT:
            case TelephonyManager.NETWORK_TYPE_GSM:
                return "2G";
            default:
                return "";
        }
    }
}
