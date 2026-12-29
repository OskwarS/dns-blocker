package dnsblocker.windows;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/** Ustawienia DNS systemu. Osobny interfejs pozwala testować przełączanie bez zmian w Windows. */
public interface SystemDns {
    /** Karty, które są teraz podłączone. */
    List<AdapterDns> activeAdapters() throws IOException;

    /** Bieżące ustawienia karty, także odłączonej; pusty wynik, gdy system już jej nie zna. */
    Optional<AdapterDns> find(String id) throws IOException;

    /** Ustawia 127.0.0.1 i ::1 jako jedyne serwery karty. */
    void useLoopback(AdapterDns adapter) throws IOException;

    /** Przywraca serwery ręczne lub tryb automatyczny. Musi działać także dla odłączonej karty. */
    void restore(AdapterDns original) throws IOException;

    /** Usuwa odpowiedzi zapamiętane przez system. */
    void flushCache() throws IOException;
}
