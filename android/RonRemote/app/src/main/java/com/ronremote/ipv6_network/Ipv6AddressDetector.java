package com.ronremote.ipv6_network;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;

import androidx.annotation.NonNull;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * Detects usable IPv6 addresses on Android API 23+, prefers Global Unicast Addresses (2000::/3),
 * and monitors live network/address changes to handle dynamic IPv6 prefix rotations.
 */
public class Ipv6AddressDetector {

    public static class Ipv6Snapshot {
        public final String preferredGlobalIpv6;
        public final List<String> allGlobalIpv6;
        public final List<String> linkLocalIpv6;
        public final String transportName;

        public Ipv6Snapshot(
                String preferredGlobalIpv6,
                List<String> allGlobalIpv6,
                List<String> linkLocalIpv6,
                String transportName
        ) {
            this.preferredGlobalIpv6 = preferredGlobalIpv6;
            this.allGlobalIpv6 = allGlobalIpv6;
            this.linkLocalIpv6 = linkLocalIpv6;
            this.transportName = transportName;
        }

        public boolean hasGlobalIpv6() {
            return preferredGlobalIpv6 != null && !preferredGlobalIpv6.isEmpty();
        }
    }

    public interface NetworkChangeListener {
        void onIpv6Changed(Ipv6Snapshot snapshot);
        void onNetworkLost();
    }

    private final ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback activeCallback;
    private String lastPublishedAddress = "";

    public Ipv6AddressDetector(Context context) {
        this.connectivityManager = (ConnectivityManager)
                context.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    public static boolean isGlobalUnicastIpv6(String address) {
        if (address == null || address.isEmpty()) {
            return false;
        }
        String clean = stripScopeId(address);
        try {
            InetAddress inet = InetAddress.getByName(clean);
            if (!(inet instanceof Inet6Address)) {
                return false;
            }
            Inet6Address v6 = (Inet6Address) inet;
            if (v6.isAnyLocalAddress() || v6.isLoopbackAddress()
                    || v6.isLinkLocalAddress() || v6.isMulticastAddress()
                    || v6.isSiteLocalAddress()) {
                return false;
            }
            byte[] bytes = v6.getAddress();
            int firstByte = bytes[0] & 0xFF;
            // Global Unicast IPv6 lives in 2000::/3 (first byte 0x20..0x3F).
            // Excludes ULA fc00::/7 (0xFC..0xFD) and IPv4-mapped ::ffff:0:0/96.
            return firstByte >= 0x20 && firstByte <= 0x3F;
        } catch (Exception e) {
            return false;
        }
    }

    public static String stripScopeId(String raw) {
        int idx = raw.indexOf('%');
        return idx >= 0 ? raw.substring(0, idx) : raw;
    }

    public Ipv6Snapshot detectCurrentSnapshot() {
        List<String> globalAddresses = new ArrayList<>();
        List<String> linkLocalAddresses = new ArrayList<>();
        String transport = "Unknown";

        // 1. Inspect active default network via ConnectivityManager (API 23+)
        if (connectivityManager != null) {
            Network activeNetwork = connectivityManager.getActiveNetwork();
            if (activeNetwork != null) {
                NetworkCapabilities caps = connectivityManager.getNetworkCapabilities(activeNetwork);
                if (caps != null) {
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        transport = "Wi-Fi";
                    } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                        transport = "Cellular";
                    } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                        transport = "Ethernet";
                    } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                        transport = "VPN";
                    }
                }
                LinkProperties linkProps = connectivityManager.getLinkProperties(activeNetwork);
                if (linkProps != null) {
                    for (LinkAddress la : linkProps.getLinkAddresses()) {
                        InetAddress addr = la.getAddress();
                        if (addr instanceof Inet6Address) {
                            String host = stripScopeId(addr.getHostAddress());
                            if (isGlobalUnicastIpv6(host)) {
                                if (!globalAddresses.contains(host)) {
                                    globalAddresses.add(host);
                                }
                            } else if (addr.isLinkLocalAddress() && !linkLocalAddresses.contains(host)) {
                                linkLocalAddresses.add(host);
                            }
                        }
                    }
                }
            }
        }

        // 2. Fallback scan across all UP NetworkInterfaces (API 23+ compatible)
        if (globalAddresses.isEmpty()) {
            try {
                Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
                if (interfaces != null) {
                    for (NetworkInterface nif : Collections.list(interfaces)) {
                        if (!nif.isUp() || nif.isLoopback()) {
                            continue;
                        }
                        for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                            if (addr instanceof Inet6Address) {
                                String host = stripScopeId(addr.getHostAddress());
                                if (isGlobalUnicastIpv6(host)) {
                                    if (!globalAddresses.contains(host)) {
                                        globalAddresses.add(host);
                                    }
                                } else if (addr.isLinkLocalAddress() && !linkLocalAddresses.contains(host)) {
                                    linkLocalAddresses.add(host);
                                }
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }

        String preferred = globalAddresses.isEmpty() ? "" : globalAddresses.get(0);
        return new Ipv6Snapshot(preferred, globalAddresses, linkLocalAddresses, transport);
    }

    public void startMonitoring(NetworkChangeListener listener) {
        stopMonitoring();
        if (connectivityManager == null) {
            return;
        }
        activeCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                notifyIfChanged(listener);
            }

            @Override
            public void onLinkPropertiesChanged(@NonNull Network network, @NonNull LinkProperties linkProperties) {
                notifyIfChanged(listener);
            }

            @Override
            public void onLost(@NonNull Network network) {
                Ipv6Snapshot snap = detectCurrentSnapshot();
                if (!snap.hasGlobalIpv6()) {
                    lastPublishedAddress = "";
                    listener.onNetworkLost();
                } else {
                    notifyIfChanged(listener);
                }
            }
        };

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            connectivityManager.registerDefaultNetworkCallback(activeCallback);
        } else {
            NetworkRequest req = new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build();
            connectivityManager.registerNetworkCallback(req, activeCallback);
        }
    }

    private void notifyIfChanged(NetworkChangeListener listener) {
        Ipv6Snapshot snap = detectCurrentSnapshot();
        if (!snap.preferredGlobalIpv6.equals(lastPublishedAddress)) {
            lastPublishedAddress = snap.preferredGlobalIpv6;
            listener.onIpv6Changed(snap);
        }
    }

    public void stopMonitoring() {
        if (connectivityManager != null && activeCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(activeCallback);
            } catch (Exception ignored) {
            }
            activeCallback = null;
        }
    }
}
