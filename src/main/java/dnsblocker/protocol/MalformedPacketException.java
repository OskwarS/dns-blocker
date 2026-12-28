package dnsblocker.protocol;

/** Pakiet nie jest poprawnym komunikatem DNS. */
public class MalformedPacketException extends Exception {
    public MalformedPacketException(String message) {
        super(message);
    }
}
