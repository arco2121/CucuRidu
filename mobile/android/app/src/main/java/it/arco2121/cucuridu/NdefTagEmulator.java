package it.arco2121.cucuridu;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Finge un tag NFC Forum Type 4 che contiene un solo record NDEF di tipo URI.
 *
 * Chi avvicina il telefono (Android, e in genere anche iPhone XS o successivi) lo legge come un
 * normale tag e il sistema apre il link nel browser, senza che l'app sia installata.
 *
 * Questa classe non usa nessuna API Android, cosi' la logica del protocollo si puo' testare con
 * un normale test JUnit. Il servizio HCE vero e proprio (NdefHostApduService) si limita a
 * passarle i comandi APDU.
 *
 * Contenuto (URL, on/off) condiviso e statico perche' lo imposta il plugin mentre il servizio
 * lo legge quando arriva un lettore. Lo stato della conversazione (quale file e' selezionato)
 * sta invece nell'istanza, una per servizio.
 */
final class NdefTagEmulator {

    // AID dell'applicazione NDEF definita dall'NFC Forum per i tag Type 4
    static final byte[] NDEF_AID = {
            (byte) 0xD2, 0x76, 0x00, 0x00, (byte) 0x85, 0x01, 0x01
    };

    // Dimensione massima del file NDEF (2 byte di lunghezza + messaggio), dichiarata nel CC
    static final int MAX_NDEF_FILE_SIZE = 0xFF;

    private static final int FILE_ID_CC = 0xE103;
    private static final int FILE_ID_NDEF = 0xE104;
    private static final int FILE_NONE = 0;
    private static final int FILE_CC = 1;
    private static final int FILE_NDEF = 2;

    // Capability Container: dice al lettore dove sta il file NDEF e che e' di sola lettura
    private static final byte[] CAPABILITY_CONTAINER = {
            0x00, 0x0F,             // CCLEN
            0x20,                   // versione mapping 2.0
            0x00, 0x3B,             // MLe: byte massimi per risposta
            0x00, 0x34,             // MLc: byte massimi per comando
            0x04, 0x06,             // TLV "NDEF File Control"
            (byte) 0xE1, 0x04,      // ID del file NDEF
            0x00, (byte) 0xFF,      // dimensione massima del file NDEF
            0x00,                   // lettura libera
            (byte) 0xFF             // scrittura vietata
    };

    static final byte[] SW_OK = {(byte) 0x90, 0x00};
    static final byte[] SW_WRONG_LENGTH = {0x67, 0x00};
    static final byte[] SW_SECURITY = {0x69, (byte) 0x82};
    static final byte[] SW_CONDITIONS = {0x69, (byte) 0x85};
    static final byte[] SW_NOT_FOUND = {0x6A, (byte) 0x82};
    static final byte[] SW_WRONG_PARAMS = {0x6B, 0x00};
    static final byte[] SW_INS_NOT_SUPPORTED = {0x6D, 0x00};
    static final byte[] SW_CLA_NOT_SUPPORTED = {0x6E, 0x00};
    static final byte[] SW_UNKNOWN = {0x6F, 0x00};

    private static volatile byte[] ndefFile = null;
    private static volatile boolean enabled = false;

    private boolean appSelected = false;
    private int selectedFile = FILE_NONE;

    /** Imposta il link da servire ai lettori. Lancia IllegalArgumentException se non ci sta in un tag. */
    static void setUrl(String url) {
        ndefFile = buildNdefFile(url);
    }

    static void clear() {
        ndefFile = null;
    }

    /** Finche' e' false l'emulazione risponde "non trovato" a qualsiasi lettore. */
    static void setEnabled(boolean value) {
        enabled = value;
    }

    /** Da chiamare quando il lettore si allontana: la prossima conversazione riparte da zero. */
    void reset() {
        appSelected = false;
        selectedFile = FILE_NONE;
    }

    /** Elabora un comando APDU e restituisce la risposta (dati + status word). */
    byte[] process(byte[] command) {
        if (command == null || command.length < 4) return SW_UNKNOWN;

        byte[] file = ndefFile;
        if (!enabled || file == null) return SW_NOT_FOUND;
        if (command[0] != 0x00) return SW_CLA_NOT_SUPPORTED;

        switch (command[1] & 0xFF) {
            case 0xA4:
                return select(command);
            case 0xB0:
                return readBinary(command, file);
            case 0xD6:
                return SW_SECURITY; // UPDATE BINARY: il tag e' di sola lettura
            default:
                return SW_INS_NOT_SUPPORTED;
        }
    }

    private byte[] select(byte[] command) {
        int p1 = command[2] & 0xFF;
        int lc = command.length > 4 ? command[4] & 0xFF : 0;
        if (command.length < 5 + lc) return SW_WRONG_LENGTH;
        byte[] data = Arrays.copyOfRange(command, 5, 5 + lc);

        // Selezione per nome: e' l'applicazione NDEF
        if (p1 == 0x04) {
            selectedFile = FILE_NONE;
            appSelected = Arrays.equals(data, NDEF_AID);
            return appSelected ? SW_OK : SW_NOT_FOUND;
        }

        // Selezione per ID di file: prima il Capability Container, poi il file NDEF
        if (p1 == 0x00 && appSelected && lc == 2) {
            int id = ((data[0] & 0xFF) << 8) | (data[1] & 0xFF);
            if (id == FILE_ID_CC) {
                selectedFile = FILE_CC;
                return SW_OK;
            }
            if (id == FILE_ID_NDEF) {
                selectedFile = FILE_NDEF;
                return SW_OK;
            }
        }
        return SW_NOT_FOUND;
    }

    private byte[] readBinary(byte[] command, byte[] ndef) {
        if (!appSelected || selectedFile == FILE_NONE) return SW_CONDITIONS;
        // il bit alto di P1 indicherebbe una selezione per ID breve, che non supportiamo
        if ((command[2] & 0x80) != 0) return SW_WRONG_PARAMS;

        byte[] source = selectedFile == FILE_CC ? CAPABILITY_CONTAINER : ndef;
        int offset = ((command[2] & 0x7F) << 8) | (command[3] & 0xFF);
        int le = command.length > 4 ? command[4] & 0xFF : 0;
        if (le == 0) le = 256;

        if (offset > source.length) return SW_WRONG_PARAMS;
        int count = Math.min(le, source.length - offset);

        byte[] response = new byte[count + 2];
        System.arraycopy(source, offset, response, 0, count);
        response[count] = SW_OK[0];
        response[count + 1] = SW_OK[1];
        return response;
    }

    /**
     * Costruisce il contenuto del file NDEF: 2 byte con la lunghezza del messaggio, seguiti da un
     * messaggio con un unico record URI breve. http:// e https:// usano l'abbreviazione prevista
     * dallo standard, cosi' il link occupa meno byte.
     */
    static byte[] buildNdefFile(String url) {
        if (url == null || url.isEmpty()) {
            throw new IllegalArgumentException("URL vuoto");
        }

        int prefixCode = 0x00;
        String rest = url;
        if (url.startsWith("http://")) {
            prefixCode = 0x03;
            rest = url.substring("http://".length());
        } else if (url.startsWith("https://")) {
            prefixCode = 0x04;
            rest = url.substring("https://".length());
        }

        byte[] restBytes = rest.getBytes(StandardCharsets.UTF_8);
        int payloadLength = 1 + restBytes.length;
        // record breve: la lunghezza del payload sta in un solo byte
        if (payloadLength > 0xFF) {
            throw new IllegalArgumentException("URL troppo lungo per un record NDEF breve");
        }

        byte[] message = new byte[4 + payloadLength];
        message[0] = (byte) 0xD1;            // MB, ME, SR, TNF = well-known
        message[1] = 0x01;                   // lunghezza del tipo
        message[2] = (byte) payloadLength;   // lunghezza del payload
        message[3] = 0x55;                   // tipo "U" (URI)
        message[4] = (byte) prefixCode;
        System.arraycopy(restBytes, 0, message, 5, restBytes.length);

        byte[] file = new byte[2 + message.length];
        if (file.length > MAX_NDEF_FILE_SIZE) {
            throw new IllegalArgumentException("URL troppo lungo per il tag NFC (" + file.length + " byte)");
        }
        file[0] = (byte) (message.length >> 8);
        file[1] = (byte) (message.length & 0xFF);
        System.arraycopy(message, 0, file, 2, message.length);
        return file;
    }
}
