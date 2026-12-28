package local.djiunchained.voc.protocol;

/**
 * DUML packet codec (camera control over the N3 logiclink, port 0x7530).
 * Layout: 55 | len(10b)+ver(6b) | crc8 | src | dst | seq(BE) | cmdType | cmdSet | cmdId | payload | crc16(LE)
 * CRC-8: init 0x77, poly 0x8C (reflected) over bytes 0..2. CRC-16: init 0x3692, poly 0x8408 (reflected) over bytes 0..end-3.
 */
public final class Duml {
    public static final int ADDR_CAMERA = 0x01;
    public static final int ADDR_MOBILE = 0x02;
    public static final int CMDTYPE_REQUEST = 0x40;   // exactly 0x40: ACK-required makes the camera drop the packet
    public static final int CMDTYPE_REPLY = 0x80;
    public static final int CMDSET_CAMERA = 0x02;
    public static final int CONTROL_PORT = 0x7530;

    private Duml() { }

    public record Packet(int src, int dst, int seq, int cmdType, int cmdSet, int cmdId, byte[] payload) { }

    static int crc8(byte[] d, int off, int len) {
        int c = 0x77;
        for (int i = off; i < off + len; i++) {
            c ^= d[i] & 0xFF;
            for (int k = 0; k < 8; k++) c = (c & 1) != 0 ? (c >>> 1) ^ 0x8C : c >>> 1;
        }
        return c & 0xFF;
    }

    static int crc16(byte[] d, int off, int len) {
        int c = 0x3692;
        for (int i = off; i < off + len; i++) {
            c ^= d[i] & 0xFF;
            for (int k = 0; k < 8; k++) c = (c & 1) != 0 ? (c >>> 1) ^ 0x8408 : c >>> 1;
        }
        return c & 0xFFFF;
    }

    public static byte[] encode(int src, int dst, int seq, int cmdType, int cmdSet, int cmdId, byte[] payload) {
        int total = payload.length + 13;
        byte[] out = new byte[total];
        out[0] = 0x55;
        out[1] = (byte) (total & 0xFF);
        out[2] = (byte) (((total >>> 8) & 0x03) | (1 << 2));     // version 1
        out[3] = (byte) crc8(out, 0, 3);
        out[4] = (byte) src;
        out[5] = (byte) dst;
        out[6] = (byte) ((seq >>> 8) & 0xFF);
        out[7] = (byte) (seq & 0xFF);
        out[8] = (byte) cmdType;
        out[9] = (byte) cmdSet;
        out[10] = (byte) cmdId;
        System.arraycopy(payload, 0, out, 11, payload.length);
        int c = crc16(out, 0, total - 2);
        out[total - 2] = (byte) (c & 0xFF);
        out[total - 1] = (byte) ((c >>> 8) & 0xFF);
        return out;
    }

    /** Wrap a payload in a LogicLink envelope (55 CC, port u16 LE, length u16 LE, 00 00). */
    public static byte[] logicLink(int port, byte[] payload) {
        byte[] out = new byte[8 + payload.length];
        out[0] = 0x55;
        out[1] = (byte) 0xCC;
        out[2] = (byte) (port & 0xFF);
        out[3] = (byte) ((port >>> 8) & 0xFF);
        out[4] = (byte) (payload.length & 0xFF);
        out[5] = (byte) ((payload.length >>> 8) & 0xFF);
        System.arraycopy(payload, 0, out, 8, payload.length);
        return out;
    }

    /** Returns null when the bytes are not a valid DUML packet (bad magic / CRC / truncated). */
    public static Packet decode(byte[] b) {
        if (b == null || b.length < 13 || b[0] != 0x55) return null;
        int total = (b[1] & 0xFF) | ((b[2] & 0x03) << 8);
        if (total < 13 || total > b.length) return null;
        if (crc8(b, 0, 3) != (b[3] & 0xFF)) return null;
        int c16 = (b[total - 2] & 0xFF) | ((b[total - 1] & 0xFF) << 8);
        if (crc16(b, 0, total - 2) != c16) return null;
        byte[] payload = new byte[total - 13];
        System.arraycopy(b, 11, payload, 0, payload.length);
        return new Packet(b[4] & 0xFF, b[5] & 0xFF, ((b[6] & 0xFF) << 8) | (b[7] & 0xFF),
                b[8] & 0xFF, b[9] & 0xFF, b[10] & 0xFF, payload);
    }
}
