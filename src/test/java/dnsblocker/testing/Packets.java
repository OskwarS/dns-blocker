package dnsblocker.testing;

import java.util.HexFormat;

/** Pakiety zapisane szesnastkowo, wspólne dla testów. */
public final class Packets {
    public static final String EXAMPLE_COM = "07 6578616d706c65 03 636f6d 00";
    public static final String A_IN = "0001 0001";
    public static final String AAAA_IN = "001c 0001";
    public static final String HTTPS_IN = "0041 0001";

    private Packets() {
    }

    public static byte[] bytes(String... hexParts) {
        return HexFormat.of().parseHex(String.join("", hexParts).replace(" ", ""));
    }
}
