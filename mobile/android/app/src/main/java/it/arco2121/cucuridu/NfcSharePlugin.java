package it.arco2121.cucuridu;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.nfc.NfcAdapter;
import android.nfc.cardemulation.CardEmulation;
import android.provider.Settings;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/**
 * Condivisione del link d'invito via NFC: finche' e' attiva, chi avvicina il telefono a questo
 * si vede aprire il link della stanza. Android Beam non esiste piu' dalla versione 10, quindi il
 * telefono si finge un tag NFC (Host Card Emulation, vedi NdefHostApduService).
 *
 * L'emulazione funziona solo con l'app in primo piano e lo schermo acceso: appena l'app va in
 * background si spegne da sola e alla riapertura riparte.
 */
@CapacitorPlugin(name = "NfcShare")
public class NfcSharePlugin extends Plugin {

    // Link che vogliamo servire; null = condivisione spenta
    private String sharedUrl = null;
    private boolean resumed = false;
    private boolean preferredSet = false;

    /** Dice se il telefono sa farlo e se l'NFC e' acceso, senza cambiare nulla. */
    @PluginMethod
    public void getStatus(PluginCall call) {
        call.resolve(status(isEmulating()));
    }

    /** Inizia a servire il link passato in "url" (sostituisce quello precedente). */
    @PluginMethod
    public void start(PluginCall call) {
        String url = call.getString("url");
        if (url == null || url.trim().isEmpty()) {
            call.reject("url mancante");
            return;
        }
        url = url.trim();

        try {
            NdefTagEmulator.setUrl(url);
        } catch (IllegalArgumentException e) {
            call.reject("Link non condivisibile via NFC: " + e.getMessage());
            return;
        }

        synchronized (this) {
            sharedUrl = url;
            call.resolve(status(apply()));
        }
    }

    @PluginMethod
    public void stop(PluginCall call) {
        synchronized (this) {
            sharedUrl = null;
            NdefTagEmulator.clear();
            call.resolve(status(apply()));
        }
    }

    /** Apre le impostazioni NFC di Android, per quando l'utente lo ha spento. */
    @PluginMethod
    public void openSettings(PluginCall call) {
        try {
            Activity activity = getActivity();
            Intent intent = new Intent(Settings.ACTION_NFC_SETTINGS);
            if (activity != null) {
                activity.startActivity(intent);
            } else {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(intent);
            }
            call.resolve();
        } catch (Exception e) {
            call.reject("Impossibile aprire le impostazioni NFC");
        }
    }

    @Override
    protected void handleOnResume() {
        super.handleOnResume();
        synchronized (this) {
            resumed = true;
            if (sharedUrl != null) {
                // l'utente potrebbe aver acceso l'NFC dalle impostazioni mentre eravamo fuori
                notifyListeners("stateChanged", status(apply()));
            }
        }
    }

    @Override
    protected void handleOnPause() {
        synchronized (this) {
            resumed = false;
            apply();
        }
        super.handleOnPause();
    }

    @Override
    protected void handleOnDestroy() {
        synchronized (this) {
            sharedUrl = null;
            resumed = false;
            NdefTagEmulator.clear();
            apply();
        }
        super.handleOnDestroy();
    }

    /**
     * Allinea l'emulazione allo stato voluto: accesa solo se c'e' un link, l'NFC e' disponibile
     * e l'app e' in primo piano. Restituisce true se sta emulando.
     */
    private boolean apply() {
        boolean on = sharedUrl != null && resumed && unavailableReason() == null;
        NdefTagEmulator.setEnabled(on);
        setPreferredService(on);
        return on;
    }

    private boolean isEmulating() {
        return sharedUrl != null && resumed && unavailableReason() == null;
    }

    /** null se si puo' emulare, altrimenti "unsupported" o "nfc_disabled". */
    private String unavailableReason() {
        Context context = getContext();
        if (context == null) return "unsupported";
        if (!context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)) {
            return "unsupported";
        }
        NfcAdapter adapter = NfcAdapter.getDefaultAdapter(context);
        if (adapter == null) return "unsupported";
        if (!adapter.isEnabled()) return "nfc_disabled";
        return null;
    }

    private JSObject status(boolean active) {
        String reason = unavailableReason();
        JSObject res = new JSObject();
        res.put("supported", !"unsupported".equals(reason));
        res.put("enabled", reason == null);
        res.put("active", active);
        // il motivo ha senso solo se qualcuno ci ha chiesto di condividere
        if (reason != null && sharedUrl != null) {
            res.put("reason", reason);
        }
        return res;
    }

    /**
     * Rende questo servizio quello preferito mentre l'app e' in primo piano, cosi' non ce lo
     * contende un'altra app NFC (es. i pagamenti). Android lo permette solo ad Activity
     * "resumed": questi metodi girano sul thread UI e quindi runOnUiThread esegue subito.
     */
    private void setPreferredService(boolean on) {
        if (on == preferredSet) return;
        final Activity activity = getActivity();
        if (activity == null) return;

        activity.runOnUiThread(() -> {
            try {
                NfcAdapter adapter = NfcAdapter.getDefaultAdapter(activity);
                if (adapter == null) return;
                CardEmulation emulation = CardEmulation.getInstance(adapter);
                ComponentName service = new ComponentName(activity, NdefHostApduService.class);
                if (on) {
                    emulation.setPreferredService(activity, service);
                } else {
                    emulation.unsetPreferredService(activity);
                }
            } catch (Exception ignored) {
                // senza servizio preferito l'emulazione funziona lo stesso, solo meno blindata
            }
        });
        preferredSet = on;
    }
}
