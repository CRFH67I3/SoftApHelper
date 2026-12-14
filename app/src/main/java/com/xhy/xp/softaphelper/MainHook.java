package com.xhy.xp.softaphelper;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.IpPrefix;
import android.net.LinkAddress;
import android.net.MacAddress;
import android.net.wifi.SoftApConfiguration;
import android.os.Build;
import android.util.Log;
import android.util.SparseIntArray;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam;

/**
 * SoftApHelper module entry.
 *
 * <p>Migrated from the legacy {@code de.robv.android.xposed} API to the modern
 * libxposed API (io.github.libxposed:api:102). The hook model is now an
 * interceptor chain: modules implement {@link io.github.libxposed.api.XposedInterface.Hooker}
 * and call {@code hook(executable).intercept(...)} instead of the old
 * {@code XC_MethodHook}/{@code XC_MethodReplacement} callbacks.</p>
 */
public class MainHook extends XposedModule {

    public static final String TAG = "SoftApHelper";

    private static final String className_P =
            "com.android.server.connectivity.tethering.TetherInterfaceStateMachine";
    private static final String className_Q = "android.net.ip.IpServer";

    private static final String methodName_P_Q = "getRandomWifiIPv4Address";
    private static final String methodName_R = "requestIpv4Address";

    private static final String callerMethodName_Q = "configureIPv4";

    private static final String WIFI_HOST_IFACE_ADDR = "192.168.1.1";

    // TetheringType
    public static final int TETHERING_INVALID = -1;
    public static final int TETHERING_WIFI = 0;
    public static final int TETHERING_USB = 1;
    public static final int TETHERING_BLUETOOTH = 2;
    public static final int TETHERING_WIFI_P2P = 3;
    public static final int TETHERING_NCM = 4;
    public static final int TETHERING_ETHERNET = 5;
    public static final int TETHERING_WIGIG = 6;

    private static final String WIFI_HOST_IFACE_ADDRESS = WIFI_HOST_IFACE_ADDR + "/24";
    private static final String USB_HOST_IFACE_ADDRESS = "192.168.42.1/24";
    private static final String BT_HOST_IFACE_ADDRESS = "192.168.44.1/24";
    private static final String P2P_HOST_IFACE_ADDRESS = "192.168.49.1/24";
    private static final String ETHERNET_HOST_IFACE_ADDRESS = "192.168.45.1/24";

    private static final HashMap<Integer, String> AddressMap = new HashMap<>();

    public static final int BAND_5GHZ = 1 << 1;

    // SoftApInfo channel width encoding
    private static final int WIDTH_20MHZ = 2;
    private static final int WIDTH_40MHZ = 3;
    private static final int WIDTH_80MHZ = 4;
    private static final int WIDTH_160MHZ = 6;
    private static final int WIDTH_320MHZ = 11;

    static {
        AddressMap.put(TETHERING_WIFI, WIFI_HOST_IFACE_ADDRESS);
        AddressMap.put(TETHERING_USB, USB_HOST_IFACE_ADDRESS);
        AddressMap.put(TETHERING_BLUETOOTH, BT_HOST_IFACE_ADDRESS);
        AddressMap.put(TETHERING_WIFI_P2P, P2P_HOST_IFACE_ADDRESS);
        AddressMap.put(TETHERING_ETHERNET, ETHERNET_HOST_IFACE_ADDRESS);
    }

    private static volatile Context sContext;
    private static volatile String sLastEffectiveIp;

    /** Guard so hooks are only installed once per process. */
    private volatile boolean hooksInstalled;

    private void logI(String msg) {
        log(Log.INFO, TAG, msg);
    }

    private void logW(String msg) {
        log(Log.WARN, TAG, msg);
    }

    @SuppressWarnings("unused")
    private void logE(String msg, Throwable tr) {
        log(Log.ERROR, TAG, msg, tr);
    }

    private static Context getContext() {
        Context context = sContext;
        if (context != null) {
            return context;
        }
        try {
            Class<?> appGlobals = Class.forName("android.app.AppGlobals");
            Method getInitialApplication = appGlobals.getDeclaredMethod("getInitialApplication");
            getInitialApplication.setAccessible(true);
            context = (Context) getInitialApplication.invoke(null);
        } catch (Throwable ignored) {
        }
        if (context == null) {
            try {
                Class<?> activityThreadClass = Class.forName("android.app.ActivityThread");
                Method currentActivityThread =
                        activityThreadClass.getDeclaredMethod("currentActivityThread");
                currentActivityThread.setAccessible(true);
                Object activityThread = currentActivityThread.invoke(null);
                if (activityThread != null) {
                    Method getSystemContext =
                            activityThread.getClass().getDeclaredMethod("getSystemContext");
                    getSystemContext.setAccessible(true);
                    context = (Context) getSystemContext.invoke(activityThread);
                }
            } catch (Throwable ignored) {
            }
        }
        if (context != null) {
            sContext = context;
        }
        return context;
    }

    private static final class Config {
        final String bssid;
        final boolean bssidEnabled;
        final boolean randomMacEachTime;
        final String ip;
        final String ethernetIp;
        final boolean lock5gEnabled;
        final String lock5gChannels;
        final int lock5gBandwidth;
        final boolean blockIpv6Enabled;

        Config(String bssid, boolean bssidEnabled, boolean randomMacEachTime, String ip,
               String ethernetIp, boolean lock5gEnabled, String lock5gChannels,
               int lock5gBandwidth, boolean blockIpv6Enabled) {
            this.bssid = bssid;
            this.bssidEnabled = bssidEnabled;
            this.randomMacEachTime = randomMacEachTime;
            this.ip = ip;
            this.ethernetIp = ethernetIp;
            this.lock5gEnabled = lock5gEnabled;
            this.lock5gChannels = lock5gChannels;
            this.lock5gBandwidth = lock5gBandwidth;
            this.blockIpv6Enabled = blockIpv6Enabled;
        }
    }

    private static boolean isValidIpv4(String ip) {
        if (ip == null || ip.isEmpty()) {
            return false;
        }
        String[] parts = ip.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3) {
                return false;
            }
            for (int j = 0; j < part.length(); j++) {
                if (!Character.isDigit(part.charAt(j))) {
                    return false;
                }
            }
            octets[i] = Integer.parseInt(part);
            if (octets[i] > 255) {
                return false;
            }
        }
        // /24 network and broadcast addresses cannot be used as host address
        if (octets[3] == 0 || octets[3] == 255) {
            return false;
        }
        // RFC1918 private ranges only
        return octets[0] == 10
                || (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31)
                || (octets[0] == 192 && octets[1] == 168);
    }

    private static int bandwidthToWidth(int mhz) {
        switch (mhz) {
            case 20:
                return WIDTH_20MHZ;
            case 40:
                return WIDTH_40MHZ;
            case 80:
                return WIDTH_80MHZ;
            case 160:
                return WIDTH_160MHZ;
            case 320:
                return WIDTH_320MHZ;
            default:
                return -1;
        }
    }

    private static boolean is5gChannel(int channel) {
        if (channel >= 36 && channel <= 64) {
            return (channel - 36) % 4 == 0;
        }
        if (channel >= 100 && channel <= 144) {
            return (channel - 100) % 4 == 0;
        }
        if (channel >= 149 && channel <= 177) {
            return (channel - 149) % 4 == 0;
        }
        return false;
    }

    private static Set<Integer> parse5gChannels(String raw) {
        Set<Integer> channels = new HashSet<>();
        if (raw == null || raw.isEmpty()) {
            return channels;
        }
        for (String token : raw.trim().split("[,，\\s]+")) {
            if (token.isEmpty()) {
                continue;
            }
            if (token.length() > 3) {
                return new HashSet<>();
            }
            for (int i = 0; i < token.length(); i++) {
                if (!Character.isDigit(token.charAt(i))) {
                    return new HashSet<>();
                }
            }
            int channel = Integer.parseInt(token);
            if (!is5gChannel(channel)) {
                return new HashSet<>();
            }
            channels.add(channel);
        }
        return channels;
    }

    private Config readConfig() {
        Context context = getContext();
        if (context == null) {
            logW("[Warning]: no context, config unavailable.");
            return null;
        }
        try (Cursor cursor = context.getContentResolver().query(
                ConfigContract.CONTENT_URI,
                new String[]{
                        ConfigContract.COL_BSSID,
                        ConfigContract.COL_ENABLED,
                        ConfigContract.COL_IP,
                        ConfigContract.COL_ETHERNET_IP,
                        ConfigContract.COL_5G_ENABLED,
                        ConfigContract.COL_5G_CHANNELS,
                        ConfigContract.COL_5G_BANDWIDTH,
                        ConfigContract.COL_BLOCK_IPV6,
                        ConfigContract.COL_RANDOM_MAC_EACH_TIME},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                return new Config(cursor.getString(0), cursor.getInt(1) != 0,
                        cursor.getInt(8) != 0, cursor.getString(2), cursor.getString(3),
                        cursor.getInt(4) != 0, cursor.getString(5), cursor.getInt(6),
                        cursor.getInt(7) != 0);
            }
        } catch (Throwable throwable) {
            logW("[Warning]: read config failed: " + throwable);
        }
        return null;
    }

    private String getConflictReason(Class<?> klass, Object thiz, IpPrefix prefix) throws Exception {
        Field field_mPrivateAddressCoordinator =
                ReflectUtils.findField(klass, "mPrivateAddressCoordinator");
        if (field_mPrivateAddressCoordinator == null) {
            // Android 15+: coordinator is no longer reachable from IpServer, scan local interfaces instead
            return findLocalPrefixConflict(prefix, findIfaceName(klass, thiz));
        }
        Object mPrivateAddressCoordinator = field_mPrivateAddressCoordinator.get(thiz);
        Class<?> privateAddressCoordinator = mPrivateAddressCoordinator.getClass();
        // Android 12+
        Method m_getConflictPrefix =
                ReflectUtils.findMethod(privateAddressCoordinator, "getConflictPrefix");
        if (m_getConflictPrefix != null) {
            Object conflict = m_getConflictPrefix.invoke(mPrivateAddressCoordinator, prefix);
            return conflict != null ? "conflicts with " + conflict : null;
        }

        // Android 11
        Method m_isDownstreamPrefixInUse =
                ReflectUtils.findMethod(privateAddressCoordinator, "isDownstreamPrefixInUse");
        Method m_isConflictWithUpstream =
                ReflectUtils.findMethod(privateAddressCoordinator, "isConflictWithUpstream");
        if (m_isDownstreamPrefixInUse != null && m_isConflictWithUpstream != null) {
            if ((boolean) m_isDownstreamPrefixInUse.invoke(mPrivateAddressCoordinator, prefix)) {
                return "conflicts with downstream prefix";
            }
            if ((boolean) m_isConflictWithUpstream.invoke(mPrivateAddressCoordinator, prefix)) {
                return "conflicts with upstream";
            }
            return null;
        }

        logE("[Error]: [isConflictPrefix] method not found.", null);
        return null;
    }

    private static String randomBssid(String current) {
        Random random = new Random();
        String bssid;
        do {
            byte[] mac = new byte[6];
            random.nextBytes(mac);
            // unicast + locally administered
            mac[0] = (byte) ((mac[0] & 0xFC) | 0x02);
            bssid = String.format(Locale.ROOT, "%02x:%02x:%02x:%02x:%02x:%02x",
                    mac[0], mac[1], mac[2], mac[3], mac[4], mac[5]);
        } while (bssid.equalsIgnoreCase(current));
        return bssid;
    }

    private static String findIfaceName(Class<?> klass, Object thiz) {
        try {
            Field field = ReflectUtils.findField(klass, "mIfaceName");
            if (field != null) {
                Object value = field.get(thiz);
                if (value instanceof String) {
                    return (String) value;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private void reportEffectiveIp(final String ifaceName) {
        String ip = null;
        for (int attempt = 0; attempt < 10 && ip == null; attempt++) {
            if (attempt > 0) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ignored) {
                    return;
                }
            }
            try {
                NetworkInterface nic = NetworkInterface.getByName(ifaceName);
                if (nic == null) {
                    continue;
                }
                for (InterfaceAddress interfaceAddress : nic.getInterfaceAddresses()) {
                    InetAddress local = interfaceAddress.getAddress();
                    if (local instanceof Inet4Address && !local.isLoopbackAddress()
                            && !local.isLinkLocalAddress()) {
                        ip = local.getHostAddress();
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (ip == null || ip.equals(sLastEffectiveIp)) {
            return;
        }
        Context context = getContext();
        if (context == null) {
            return;
        }
        try {
            ContentValues values = new ContentValues();
            values.put(ConfigContract.COL_EFFECTIVE_IP, ip);
            context.getContentResolver().update(ConfigContract.CONTENT_URI, values, null, null);
            sLastEffectiveIp = ip;
            logI("[Success] effective IP: " + ip + " (" + ifaceName + ")");
        } catch (Throwable throwable) {
            logW("[Warning]: write effective IP failed: " + throwable);
        }
    }

    private String findLocalPrefixConflict(IpPrefix prefix, String excludeIface) {
        try {
            InetAddress target = prefix.getAddress();
            if (!(target instanceof Inet4Address)) {
                return null;
            }
            int targetValue = ipv4ToInt(target);
            int targetLength = prefix.getPrefixLength();
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) {
                return null;
            }
            while (interfaces.hasMoreElements()) {
                NetworkInterface nic = interfaces.nextElement();
                String name = nic.getName();
                if (!nic.isUp() || nic.isLoopback()) {
                    continue;
                }
                if (excludeIface != null && excludeIface.equals(name)) {
                    continue;
                }
                for (InterfaceAddress interfaceAddress : nic.getInterfaceAddresses()) {
                    InetAddress local = interfaceAddress.getAddress();
                    if (!(local instanceof Inet4Address)) {
                        continue;
                    }
                    int localLength = interfaceAddress.getNetworkPrefixLength();
                    if (localLength < 0) {
                        continue;
                    }
                    int common = Math.min(targetLength, localLength);
                    int mask = common == 0 ? 0 : 0xFFFFFFFF << (32 - common);
                    if ((targetValue & mask) == (ipv4ToInt(local) & mask)) {
                        return "conflicts with " + name + " " + local + "/" + localLength;
                    }
                }
            }
        } catch (Throwable throwable) {
            logW("[Warning] conflict scan failed: " + throwable);
        }
        return null;
    }

    private static int ipv4ToInt(InetAddress address) {
        byte[] bytes = address.getAddress();
        return ((bytes[0] & 0xFF) << 24) | ((bytes[1] & 0xFF) << 16)
                | ((bytes[2] & 0xFF) << 8) | (bytes[3] & 0xFF);
    }

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        logI("[ModuleLoaded] " + param.getProcessName()
                + ", API " + getApiVersion()
                + ", framework " + getFrameworkName() + " (" + getFrameworkVersionCode() + ")");
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        // System server replaces the first package lifecycle phase in the modern API.
        installHooks(param.getClassLoader());
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        // Only the first (main) package of a process needs to install the hooks.
        if (!param.isFirstPackage()) {
            return;
        }
        installHooks(param.getClassLoader());
    }

    private synchronized void installHooks(ClassLoader classLoader) {
        if (hooksInstalled) {
            return;
        }
        hooksInstalled = true;
        final int sdk = Build.VERSION.SDK_INT;
        logI("[Init] installing hooks, sdk=" + sdk);

        // ---------------- 1. 固定热点 IPv4 地址 ----------------
        if (sdk <= Build.VERSION_CODES.Q) {
            // Android 9 (P) / 10 (Q): replace getRandomWifiIPv4Address() directly.
            final String className = sdk <= Build.VERSION_CODES.P ? className_P : className_Q;
            try {
                Class<?> klass = classLoader.loadClass(className);
                Method method = ReflectUtils.findMethod(klass, methodName_P_Q);
                if (method == null) {
                    logW("[Warning]: [" + methodName_P_Q + "] not found in " + className);
                } else {
                    hook(method).intercept(chain -> {
                        Config config = readConfig();
                        return config != null && isValidIpv4(config.ip)
                                ? config.ip : WIFI_HOST_IFACE_ADDR;
                    });
                    logI("[Success]: hooked " + className + "." + methodName_P_Q);
                }
            } catch (Throwable throwable) {
                logW("[Warning]: IPv4 hook (legacy) failed: " + throwable);
            }
        } else {
            // Android 11+: hook IpServer.requestIpv4Address().
            try {
                final Constructor<?> ctorLinkAddress =
                        LinkAddress.class.getDeclaredConstructor(String.class);
                final Constructor<?> ctorIpPrefix =
                        IpPrefix.class.getDeclaredConstructor(String.class);
                Class<?> klass = classLoader.loadClass(className_Q);
                Method method = ReflectUtils.findMethod(klass, methodName_R);
                if (method == null) {
                    logW("[Warning]: [" + methodName_R + "] not found in " + klass.getName());
                } else {
                    hook(method).intercept(chain -> {
                        final Object thiz = chain.getThisObject();
                        Field fieldInterfaceType = ReflectUtils.findField(klass, "mInterfaceType");
                        int interfaceType = 0;
                        if (fieldInterfaceType == null) {
                            logW("[Warning]: field mInterfaceType not found.");
                        } else {
                            interfaceType = fieldInterfaceType.getInt(thiz);
                        }

                        String address = AddressMap.get(interfaceType);
                        Config config = null;
                        if (interfaceType == TETHERING_WIFI
                                || interfaceType == TETHERING_ETHERNET) {
                            config = readConfig();
                        }
                        if (config != null && interfaceType == TETHERING_WIFI
                                && isValidIpv4(config.ip)) {
                            address = config.ip + "/24";
                        } else if (config != null && interfaceType == TETHERING_ETHERNET
                                && isValidIpv4(config.ethernetIp)) {
                            address = config.ethernetIp + "/24";
                        }

                        final LinkAddress linkAddress =
                                (LinkAddress) ctorLinkAddress.newInstance(address);
                        final IpPrefix prefix = (IpPrefix) ctorIpPrefix.newInstance(address);

                        Object result = null;
                        boolean replaced = false;
                        if (address != null
                                && StackUtils.isCallingFrom(className_Q, callerMethodName_Q)) {
                            String conflict = getConflictReason(klass, thiz, prefix);
                            if (conflict != null) {
                                logW(address + " " + conflict + ", do not replace.");
                            } else {
                                logI("[Success Edit]:" + address);
                                result = linkAddress;
                                replaced = true;
                            }
                        }
                        if (!replaced) {
                            result = chain.proceed();
                        }

                        // afterHook: report the effective Wi-Fi tethering IP.
                        try {
                            Field fieldType = ReflectUtils.findField(klass, "mInterfaceType");
                            int type = fieldType != null
                                    ? fieldType.getInt(thiz) : TETHERING_INVALID;
                            if (type == TETHERING_WIFI
                                    && StackUtils.isCallingFrom(className_Q, callerMethodName_Q)) {
                                String ifaceName = findIfaceName(klass, thiz);
                                if (ifaceName != null) {
                                    final String name = ifaceName;
                                    new Thread(() -> reportEffectiveIp(name)).start();
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        return result;
                    });
                    logI("[Success]: hooked " + className_Q + "." + methodName_R);
                }
            } catch (Throwable throwable) {
                logW("[Warning]: IPv4 hook failed: " + throwable);
            }
        }

        // ---------------- 2. 阻止热点下发 IPv6 (Android 11+) ----------------
        if (sdk >= Build.VERSION_CODES.R) {
            try {
                Class<?> klassIpServer = classLoader.loadClass(className_Q);
                Method method =
                        ReflectUtils.findMethod(klassIpServer, "updateUpstreamIPv6LinkProperties");
                if (method == null) {
                    logW("[Warning]: [updateUpstreamIPv6LinkProperties] not found.");
                } else {
                    Field fieldInterfaceType =
                            ReflectUtils.findField(klassIpServer, "mInterfaceType");
                    hook(method).intercept(chain -> {
                        // keep the null-LinkProperties path so stale RA params get cleared
                        if (chain.getArgs().isEmpty() || chain.getArg(0) == null) {
                            return chain.proceed();
                        }
                        int type = fieldInterfaceType != null
                                ? fieldInterfaceType.getInt(chain.getThisObject()) : -1;
                        if (type != TETHERING_WIFI) {
                            return chain.proceed();
                        }
                        Config config = readConfig();
                        if (config == null || !config.blockIpv6Enabled) {
                            return chain.proceed();
                        }
                        // skip RA params, so no IPv6 prefix/default route is advertised downstream
                        logI("[Success] IPv6: blocked downstream RA for Wi-Fi tethering.");
                        return null;
                    });
                    logI("[Success]: hooked updateUpstreamIPv6LinkProperties");
                }
            } catch (ClassNotFoundException ignored) {
                // IpServer is not visible from this process
            } catch (Throwable throwable) {
                logE("[Error]: IPv6 block hook failed: " + throwable, throwable);
            }
        }

        // ---------------- 3. 固定 5G 热点信道 / 带宽 (Android 12L+) ----------------
        if (sdk >= Build.VERSION_CODES.S_V2) {
            try {
                Class<?> softApConfiguration = classLoader.loadClass(
                        "android.net.wifi.SoftApConfiguration");
                for (Constructor<?> constructor : softApConfiguration.getDeclaredConstructors()) {
                    hook(constructor).intercept(chain -> {
                        Object[] args = chain.getArgs().toArray();
                        try {
                            applySoftApConfig(args);
                        } catch (Throwable throwable) {
                            logE("[Error] apply SoftApConfiguration failed", throwable);
                        }
                        return chain.proceed(args);
                    });
                }
                logI("[Success]: hooked SoftApConfiguration constructors");
            } catch (Throwable throwable) {
                logW("[Warning]: SoftApConfiguration hook failed: " + throwable);
            }
        }

        // ---------------- 4. 隐藏热点计费网络标记 (Android 10+) ----------------
        if (sdk >= Build.VERSION_CODES.Q) {
            try {
                Class<?> klass = classLoader.loadClass(
                        "android.net.dhcp.DhcpServingParamsParcelExt");
                Method method = ReflectUtils.findMethod(klass, "setMetered");
                if (method == null) {
                    logW("[Warning]: [setMetered] not found in " + klass.getName());
                } else {
                    hook(method).intercept(chain -> {
                        Object[] args = chain.getArgs().toArray();
                        if (args.length > 0) {
                            args[0] = false;
                        }
                        return chain.proceed(args);
                    });
                    logI("[Success]: hooked DhcpServingParamsParcelExt.setMetered");
                }
            } catch (Throwable throwable) {
                logW("[Warning]: metered hook failed: " + throwable);
            }
        }
    }

    /**
     * Applies BSSID / 5 GHz channel / bandwidth overrides to a
     * {@link SoftApConfiguration} constructor argument array.
     */
    @SuppressWarnings("unchecked")
    private void applySoftApConfig(Object[] args) {
        // Only the full internal constructor (>= 24 params) carries the fields we touch.
        if (args == null || args.length < 24) {
            return;
        }

        // staticBSSID / random-each-start: read app config, takes effect on next hotspot start
        Config config = readConfig();
        if (config != null && config.bssidEnabled) {
            String bssid = config.randomMacEachTime
                    ? randomBssid(config.bssid) : config.bssid;
            try {
                args[1] = MacAddress.fromString(bssid);
                logI("[Success] " + (config.randomMacEachTime
                        ? "random BSSID: " : "static BSSID: ") + bssid);
            } catch (Throwable throwable) {
                logE("[Error] invalid BSSID: " + bssid, throwable);
            }
        }

        SparseIntArray channels = (SparseIntArray) args[4];
        if (channels == null) {
            return;
        }
        Set<Integer> allowedAcsChannels5g = (Set<Integer>) args[21];
        int channel5gIndex = channels.indexOfKey(BAND_5GHZ);

        // config has set 5G channel
        if (channel5gIndex >= 0) {
            int channel = channels.get(BAND_5GHZ);

            // 5GHz + allowedAcsChannels5g.size == 0
            if (channel == 0 && (allowedAcsChannels5g == null || allowedAcsChannels5g.isEmpty())) {
                if (config == null || !config.lock5gEnabled) {
                    logI("[Info] 5G lock disabled, keep defaults.");
                } else {
                    Set<Integer> lockChannels = parse5gChannels(config.lock5gChannels);
                    int lockWidth = bandwidthToWidth(config.lock5gBandwidth);
                    if (lockChannels.isEmpty() || lockWidth < 0) {
                        logW("[Warning] invalid 5G config: channels="
                                + config.lock5gChannels + ", bandwidth="
                                + config.lock5gBandwidth + ", keep defaults.");
                    } else {
                        // 5G ACS channels
                        args[21] = lockChannels;
                        // max bandwidth
                        args[23] = lockWidth;
                        logI("[Success] 5G lock: channels=" + lockChannels
                                + ", bandwidth=" + config.lock5gBandwidth
                                + "MHz, width=" + lockWidth);
                    }
                }
            }
        }
    }
}
