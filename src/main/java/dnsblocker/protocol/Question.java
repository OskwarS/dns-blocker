package dnsblocker.protocol;

/** Pytanie DNS. Nazwa jest małymi literami i bez końcowej kropki; domena główna to pusty napis. */
public record Question(String name, int type, int dnsClass) {
}
