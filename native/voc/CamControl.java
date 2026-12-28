package local.djiunchained.voc;

import java.util.Locale;

/**
 * O4 Air Unit camera settings over DUML cmdSet 0x02 (exposure mode, ISO, shutter, white balance, video format).
 * Byte maps were measured on real O4 Lite / O4 Pro units by the open-source "Open FPV Cast" project (MIT);
 * ISO / shutter / white balance / exposure mode are identical on both units, 2.7K exists on the Pro only.
 * Every GET reply is [status, value...]; status 0x00 = ok, 0xE3 = refused (not available in this mode), 0xE0 = not implemented.
 */
final class CamControl {
    interface Sender { byte[] send(int cmdId, byte[] payload, long timeoutMs); }

    private static final int EXP_SET = 0x1E, EXP_GET = 0x1F, SHUT_SET = 0x28, SHUT_GET = 0x29,
            ISO_SET = 0x2A, ISO_GET = 0x2B, WB_SET = 0x2C, WB_GET = 0x2D, FMT_SET = 0x18, FMT_GET = 0x19;
    private static final long TIMEOUT_MS = 1500;

    static final int[] ISO = {50, 100, 200, 400, 800, 1600, 3200, 6400, 12800, 25600};   // wire byte = index + 2
    static final int[] SHUTTER = {8000, 6400, 5000, 4000, 3200, 2500, 2000, 1600, 1250, 1000,
            800, 640, 500, 400, 320, 240, 200, 160, 120, 100, 80, 60};
    private static final String[] FMT_KEY = {"16:9|1080p", "16:9|2.7k", "16:9|4k", "4:3|1080p", "4:3|2.7k", "4:3|4k"};
    private static final int[] FMT_BYTE = {0x0a, 0x2d, 0x10, 0x62, 0x5f, 0x67};
    private static final int[] FPS = {30, 50, 60, 100, 120};
    private static final int[] FPS_BYTE = {3, 5, 6, 10, 7};

    private final Sender sender;

    CamControl(Sender sender) { this.sender = sender; }

    // ---- reading ----
    private byte[] value(int getCmd) {
        byte[] r = sender.send(getCmd, new byte[0], TIMEOUT_MS);
        if (r == null || r.length < 1 || r[0] != 0) return null;
        byte[] v = new byte[r.length - 1];
        System.arraycopy(r, 1, v, 0, v.length);
        return v;
    }

    private String exp() {
        byte[] v = value(EXP_GET);
        if (v == null || v.length < 1) return "null";
        return v[0] == 4 ? "\"manual\"" : v[0] == 1 ? "\"auto\"" : "null";
    }

    private String iso() {
        byte[] v = value(ISO_GET);
        if (v == null || v.length < 1) return "null";
        int b = v[0] & 0xFF;
        if (b == 0) return "\"auto\"";
        if (b == 1) return "\"auto-high\"";
        return b - 2 < ISO.length ? String.valueOf(ISO[b - 2]) : "null";
    }

    private String shutter() {
        byte[] v = value(SHUT_GET);
        if (v == null || v.length < 3) return "null";
        int den = ((v[1] & 0xFF) | ((v[2] & 0xFF) << 8)) & 0x7FFF;
        for (int s : SHUTTER) if (s == den) return String.valueOf(den);
        return "null";
    }

    private String wb() {
        byte[] v = value(WB_GET);
        if (v == null || v.length < 3) return "null";
        int k = ((v[1] & 0xFF) | ((v[2] & 0xFF) << 8)) * 100;
        String kel = (k >= 2000 && k <= 10000) ? String.valueOf(k) : "null";
        return "{\"mode\":\"" + (v[0] == 0 ? "auto" : "custom") + "\",\"k\":" + kel + "}";
    }

    private String fmt() {
        byte[] v = value(FMT_GET);
        if (v == null || v.length < 2) return "null";
        String key = null;
        for (int i = 0; i < FMT_BYTE.length; i++) if ((v[0] & 0xFF) == FMT_BYTE[i]) key = FMT_KEY[i];
        int fps = 0;
        for (int i = 0; i < FPS_BYTE.length; i++) if ((v[1] & 0xFF) == FPS_BYTE[i]) fps = FPS[i];
        if (key == null || fps == 0) return "null";
        String[] ar = key.split("\\|");
        return "{\"a\":\"" + ar[0] + "\",\"r\":\"" + ar[1] + "\",\"f\":" + fps + "}";
    }

    /** All settings as the camera reports them (null = could not be read). */
    String readAll() {
        String e = exp(), i = iso(), s = shutter(), w = wb(), f = fmt();
        boolean any = !(e.equals("null") && i.equals("null") && s.equals("null") && w.equals("null") && f.equals("null"));
        return "{\"ok\":" + any + ",\"exp\":" + e + ",\"iso\":" + i + ",\"shutter\":" + s + ",\"wb\":" + w + ",\"fmt\":" + f + "}";
    }

    // ---- writing ----
    /** Returns "ok", "refused", "unsupported", "timeout" or "bad:<reason>". */
    private String set(int cmd, byte[] payload) {
        byte[] r = sender.send(cmd, payload, TIMEOUT_MS);
        if (r == null) return "timeout";
        if (r.length < 1) return "timeout";
        int st = r[0] & 0xFF;
        return st == 0 ? "ok" : st == 0xE3 ? "refused" : st == 0xE0 ? "unsupported" : "refused";
    }

    /** Applies one setting, reads that setting back, and returns {"ok":..,"status":"..","key":..,"value":..}. */
    String apply(String k, String v, String a, String r, String f) {
        String status;
        String back;
        try {
            switch (k == null ? "" : k) {
                case "exp":
                    status = set(EXP_SET, "manual".equals(v) ? new byte[]{4, 0} : new byte[]{1, 0});
                    back = exp(); break;
                case "iso": {
                    int b = -1;
                    if ("auto".equals(v)) b = 0;
                    else if ("auto-high".equals(v)) b = 1;
                    else { int n = Integer.parseInt(v); for (int i = 0; i < ISO.length; i++) if (ISO[i] == n) b = i + 2; }
                    if (b < 0) return bad("iso");
                    status = set(ISO_SET, new byte[]{(byte) b});
                    back = iso(); break;
                }
                case "shutter": {
                    int den = Integer.parseInt(v);
                    boolean known = false;
                    for (int s : SHUTTER) if (s == den) known = true;
                    if (!known) return bad("shutter");
                    int w = 0x8000 | den;
                    status = set(SHUT_SET, new byte[]{1, (byte) (w & 0xFF), (byte) ((w >> 8) & 0xFF), 0});
                    back = shutter(); break;
                }
                case "wb": {
                    if ("auto".equals(v)) status = set(WB_SET, new byte[]{0, 0});
                    else {
                        int kel = Math.max(2000, Math.min(10000, Integer.parseInt(v)));
                        int w = Math.round(kel / 100f);
                        status = set(WB_SET, new byte[]{6, (byte) (w & 0xFF), (byte) ((w >> 8) & 0xFF), (byte) 0xFF, (byte) 0xFF});
                    }
                    back = wb(); break;
                }
                case "fmt": {
                    int fb = -1, pb = -1;
                    String key = (a + "|" + (r == null ? "" : r.toLowerCase(Locale.ROOT)));
                    for (int i = 0; i < FMT_KEY.length; i++) if (FMT_KEY[i].equals(key)) fb = FMT_BYTE[i];
                    int fps = Integer.parseInt(f);
                    for (int i = 0; i < FPS.length; i++) if (FPS[i] == fps) pb = FPS_BYTE[i];
                    if (fb < 0 || pb < 0) return bad("fmt");
                    status = set(FMT_SET, new byte[]{(byte) fb, (byte) pb, 0});
                    back = fmt(); break;
                }
                default: return bad("unknown setting");
            }
        } catch (RuntimeException e) {
            return bad("value");
        }
        return "{\"ok\":" + "ok".equals(status) + ",\"status\":\"" + status + "\",\"key\":\"" + k + "\",\"value\":" + back + "}";
    }

    private static String bad(String why) {
        return "{\"ok\":false,\"status\":\"bad: " + why + "\"}";
    }
}
