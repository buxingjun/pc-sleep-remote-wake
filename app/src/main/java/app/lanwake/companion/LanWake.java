package app.lanwake.companion;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.SystemClock;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

final class LanWake {
    private static final int PORT = 9;
    private static volatile String lastFailure = "";
    private static final Inet4Address LIMITED_BROADCAST =
            ipv4Address(new byte[]{-1, -1, -1, -1});

    static String lastFailure() {
        return lastFailure;
    }

    static byte[] mac(String address) {
        String hex = address.replaceAll("[\\s:-]", "");
        if (!hex.matches("[0-9A-Fa-f]{12}") || hex.equals("000000000000")) {
            throw new IllegalArgumentException("请填写目标电脑网卡的 MAC");
        }
        byte[] result = new byte[6];
        for (int index = 0; index < result.length; index++) {
            result[index] = (byte) Integer.parseInt(hex.substring(index * 2, index * 2 + 2), 16);
        }
        if ((result[0] & 1) != 0) {
            throw new IllegalArgumentException("请填写目标电脑网卡的 MAC");
        }
        return result;
    }

    static Inet4Address targetIpv4(String input) {
        String address = input.trim();
        if (address.isEmpty()) {
            return null;
        }
        if (!address.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")) {
            throw new IllegalArgumentException("请输入电脑的 IPv4 地址，例如 192.168.1.10");
        }
        String[] parts = address.split("\\.");
        byte[] octets = new byte[4];
        for (int index = 0; index < octets.length; index++) {
            int value = Integer.parseInt(parts[index]);
            if (value > 255) {
                throw new IllegalArgumentException("IPv4 地址的每一段须在 0 到 255 之间");
            }
            octets[index] = (byte) value;
        }
        int firstOctet = octets[0] & 255;
        if (firstOctet == 0 || firstOctet == 127 || firstOctet >= 224) {
            throw new IllegalArgumentException("请输入电脑的局域网单播 IPv4 地址");
        }
        return ipv4Address(octets);
    }

    static byte[] packet(byte[] mac) {
        if (mac.length != 6) {
            throw new IllegalArgumentException("Expected a six-byte MAC");
        }
        byte[] packet = new byte[102];
        Arrays.fill(packet, 0, 6, (byte) 255);
        for (int offset = 6; offset < packet.length; offset += mac.length) {
            System.arraycopy(mac, 0, packet, offset, mac.length);
        }
        return packet;
    }

    static String send(Context context, byte[] mac, Inet4Address target) {
        lastFailure = "";
        ConnectivityManager networking = context.getSystemService(ConnectivityManager.class);
        if (networking == null) {
            return WakeProtocol.NO_LAN;
        }
        byte[] bytes = packet(mac);
        boolean foundLan = false;
        Set<Network> networks = new LinkedHashSet<>();
        Network activeNetwork = networking.getActiveNetwork();
        if (activeNetwork != null) {
            networks.add(activeNetwork);
        }
        Collections.addAll(networks, networking.getAllNetworks());
        for (Network network : networks) {
            NetworkCapabilities caps = networking.getNetworkCapabilities(network);
            LinkProperties properties = networking.getLinkProperties(network);
            if (caps == null || properties == null
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) {
                continue;
            }
            Set<InetAddress> addresses = target == null
                    ? broadcastDestinations(properties)
                    : unicastAndBroadcastDestinations(properties, target);
            if (addresses.isEmpty()) {
                continue;
            }
            foundLan = true;
            if (transmit(network, addresses, bytes,
                    defaultRouteMatches(properties, target))) {
                return WakeProtocol.SENT;
            }
        }
        return foundLan ? WakeProtocol.FAILED : WakeProtocol.NO_LAN;
    }

    private static Set<InetAddress> broadcastDestinations(LinkProperties properties) {
        Set<InetAddress> addresses = new LinkedHashSet<>();
        for (LinkAddress link : properties.getLinkAddresses()) {
            int prefix = link.getPrefixLength();
            InetAddress address = link.getAddress();
            if (address instanceof Inet4Address && prefix >= 1 && prefix <= 30) {
                addresses.add(ipv4Address(broadcastAddress(address.getAddress(), prefix)));
            }
        }
        if (!addresses.isEmpty()) {
            addresses.add(LIMITED_BROADCAST);
        }
        return addresses;
    }

    private static Set<InetAddress> unicastDestination(LinkProperties properties,
                                                      Inet4Address target) {
        int destination = ipv4Bits(target.getAddress());
        for (LinkAddress link : properties.getLinkAddresses()) {
            int prefix = link.getPrefixLength();
            InetAddress address = link.getAddress();
            if (!(address instanceof Inet4Address) || prefix < 1 || prefix > 31) {
                continue;
            }
            int source = ipv4Bits(address.getAddress());
            int hostMask = -1 >>> prefix;
            if (source == destination || ((source ^ destination) & ~hostMask) != 0) {
                continue;
            }
            int host = destination & hostMask;
            if (prefix == 31 || (host != 0 && host != hostMask)) {
                return Collections.singleton(target);
            }
        }
        return Collections.emptySet();
    }

    private static Set<InetAddress> unicastAndBroadcastDestinations(
            LinkProperties properties, Inet4Address target) {
        Set<InetAddress> unicast = unicastDestination(properties, target);
        if (unicast.isEmpty()) {
            return unicast;
        }
        Set<InetAddress> addresses = new LinkedHashSet<>(unicast);
        addresses.addAll(broadcastDestinations(properties));
        return addresses;
    }

    static byte[] broadcastAddress(byte[] ipv4, int prefix) {
        int broadcast = ipv4Bits(ipv4) | (-1 >>> prefix);
        return new byte[]{(byte) (broadcast >>> 24), (byte) (broadcast >>> 16),
                (byte) (broadcast >>> 8), (byte) broadcast};
    }

    private static int ipv4Bits(byte[] ipv4) {
        int address = 0;
        for (byte part : ipv4) {
            address = (address << 8) | (part & 255);
        }
        return address;
    }

    private static Inet4Address ipv4Address(byte[] bytes) {
        try {
            return (Inet4Address) InetAddress.getByAddress(bytes);
        } catch (UnknownHostException e) {
            throw new AssertionError(e);
        }
    }

    private static boolean transmit(Network network, Set<InetAddress> addresses, byte[] bytes,
                                    boolean allowDefaultNetworkFallback) {
        boolean sent = false;
        try (DatagramSocket socket = new DatagramSocket(null)) {
            try {
                network.bindSocket(socket);
            } catch (IOException | SecurityException error) {
                recordFailure(error);
                if (!allowDefaultNetworkFallback) {
                    return false;
                }
                // Some Android builds reject binding a socket to their active Wi-Fi
                // Network object. An unbound socket uses that same default network.
            }
            socket.setBroadcast(true);
            socket.bind(null);
            for (int attempt = 0; attempt < 3; attempt++) {
                for (InetAddress address : addresses) {
                    try {
                        socket.send(new DatagramPacket(bytes, bytes.length, address, PORT));
                        sent = true;
                        lastFailure = "";
                    } catch (IOException e) {
                        recordFailure(e);
                        // Continue with the remaining targets and attempts.
                    }
                }
                if (attempt < 2) {
                    SystemClock.sleep(80);
                }
            }
        } catch (IOException | SecurityException e) {
            recordFailure(e);
            return sent;
        }
        return sent;
    }

    private static boolean defaultRouteMatches(LinkProperties properties, Inet4Address target) {
        InetAddress routeTarget = target;
        if (routeTarget == null) {
            Set<InetAddress> broadcasts = broadcastDestinations(properties);
            if (broadcasts.isEmpty()) {
                return false;
            }
            routeTarget = broadcasts.iterator().next();
        }
        try (DatagramSocket probe = new DatagramSocket(null)) {
            probe.setBroadcast(true);
            probe.bind(null);
            probe.connect(routeTarget, PORT);
            InetAddress source = probe.getLocalAddress();
            for (LinkAddress link : properties.getLinkAddresses()) {
                if (source.equals(link.getAddress())) {
                    return true;
                }
            }
        } catch (IOException | SecurityException ignored) {
            return false;
        }
        return false;
    }

    private static void recordFailure(Exception error) {
        String message = error.getMessage();
        lastFailure = error.getClass().getSimpleName()
                + (message == null || message.isEmpty() ? "" : ": " + message);
    }
}
