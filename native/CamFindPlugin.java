package com.thadinana.gsc;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

/** Finds the drone phone (ThadiNaNaCam) on the local Wi-Fi / hotspot: asks every address on UDP 8099. */
@CapacitorPlugin(name = "CamFind")
public class CamFindPlugin extends Plugin {

    @PluginMethod
    public void find(final PluginCall call) {
        new Thread(() -> {
            JSObject r = new JSObject();
            r.put("url", search());
            call.resolve(r);
        }, "camfind").start();
    }

    /** "http://ip:port" of the first camera that answers, or "". */
    static String search() {
        byte[] ask = "THADICAM?".getBytes(StandardCharsets.US_ASCII);
        try (DatagramSocket s = new DatagramSocket()) {
            s.setBroadcast(true);
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String n = ni.getName();
                // never sweep the mobile data or VPN networks
                if (!ni.isUp() || ni.isLoopback() || n.startsWith("rmnet") || n.startsWith("ccmni")
                        || n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("dummy")) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress a = ia.getAddress();
                    if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                    if (ia.getBroadcast() != null) send(s, ask, ia.getBroadcast());
                    // some phones drop broadcasts, so also ask each address of the /24
                    byte[] ip = a.getAddress();
                    int own = ip[3] & 0xFF;
                    for (int h = 1; h < 255; h++) {
                        if (h == own) continue;
                        ip[3] = (byte) h;
                        send(s, ask, InetAddress.getByAddress(ip));
                    }
                }
            }
            long end = System.currentTimeMillis() + 1500;
            byte[] buf = new byte[64];
            while (System.currentTimeMillis() < end) {
                s.setSoTimeout((int) Math.max(1, end - System.currentTimeMillis()));
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try { s.receive(p); } catch (SocketTimeoutException e) { break; }
                String t = new String(p.getData(), 0, p.getLength(), StandardCharsets.US_ASCII);
                if (t.startsWith("THADICAM!"))
                    return "http://" + p.getAddress().getHostAddress() + ":" + Integer.parseInt(t.substring(9).trim());
            }
        } catch (Exception ignored) {}
        return "";
    }

    private static void send(DatagramSocket s, byte[] data, InetAddress to) {
        try { s.send(new DatagramPacket(data, data.length, to, 8099)); } catch (Exception ignored) {}
    }
}
