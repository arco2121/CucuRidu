package it.arco2121.cucuridu;

import android.nfc.cardemulation.HostApduService;
import android.os.Bundle;

/**
 * Servizio di Host Card Emulation: quando un altro telefono (o un lettore NFC) si avvicina,
 * Android ci inoltra i comandi APDU e noi rispondiamo come farebbe un tag con il link d'invito.
 * Tutta la logica sta in NdefTagEmulator, qui c'e' solo il collegamento con Android.
 */
public class NdefHostApduService extends HostApduService {

    private final NdefTagEmulator emulator = new NdefTagEmulator();

    @Override
    public byte[] processCommandApdu(byte[] commandApdu, Bundle extras) {
        return emulator.process(commandApdu);
    }

    @Override
    public void onDeactivated(int reason) {
        emulator.reset();
    }
}
