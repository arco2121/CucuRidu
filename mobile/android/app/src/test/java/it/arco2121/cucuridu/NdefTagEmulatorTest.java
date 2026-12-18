package it.arco2121.cucuridu;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Simula un lettore NFC che legge il "tag" emulato dal telefono host, comando per comando,
 * come farebbe un altro telefono che si avvicina.
 */
public class NdefTagEmulatorTest {

    private static final String JOIN_URL = "http://192.168.43.1:3000/partecipaStanza/ABCDE";

    private NdefTagEmulator emulator;

    @Before
    public void setUp() {
        emulator = new NdefTagEmulator();
        NdefTagEmulator.setUrl(JOIN_URL);
        NdefTagEmulator.setEnabled(true);
    }

    @After
    public void tearDown() {
        NdefTagEmulator.clear();
        NdefTagEmulator.setEnabled(false);
    }

    private static byte[] apdu(int ins, int p1, int p2, byte[] data, int le) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x00);
        out.write(ins);
        out.write(p1);
        out.write(p2);
        if (data != null) {
            out.write(data.length);
            out.write(data, 0, data.length);
        }
        if (le >= 0) out.write(le);
        return out.toByteArray();
    }

    private static byte[] selectAid(byte[] aid) {
        return apdu(0xA4, 0x04, 0x00, aid, 0x00);
    }

    private static byte[] selectFile(int fileId) {
        return apdu(0xA4, 0x00, 0x0C, new byte[]{(byte) (fileId >> 8), (byte) fileId}, -1);
    }

    private static byte[] readBinary(int offset, int le) {
        return apdu(0xB0, offset >> 8, offset & 0xFF, null, le);
    }

    private static byte[] data(byte[] response) {
        return Arrays.copyOf(response, response.length - 2);
    }

    private static void assertStatus(byte[] expected, byte[] response) {
        assertArrayEquals(expected, Arrays.copyOfRange(response, response.length - 2, response.length));
    }

    /** Sequenza completa di un lettore: ritorna il messaggio NDEF letto dal tag. */
    private byte[] readWholeTag(int chunk) {
        assertStatus(NdefTagEmulator.SW_OK, emulator.process(selectAid(NdefTagEmulator.NDEF_AID)));
        assertStatus(NdefTagEmulator.SW_OK, emulator.process(selectFile(0xE103)));
        byte[] cc = emulator.process(readBinary(0, 0x0F));
        assertStatus(NdefTagEmulator.SW_OK, cc);
        assertEquals(0x0F, data(cc).length);

        assertStatus(NdefTagEmulator.SW_OK, emulator.process(selectFile(0xE104)));
        byte[] nlenResponse = emulator.process(readBinary(0, 2));
        assertStatus(NdefTagEmulator.SW_OK, nlenResponse);
        int nlen = ((data(nlenResponse)[0] & 0xFF) << 8) | (data(nlenResponse)[1] & 0xFF);

        ByteArrayOutputStream message = new ByteArrayOutputStream();
        int offset = 2;
        while (message.size() < nlen) {
            int le = Math.min(chunk, nlen - message.size());
            byte[] part = emulator.process(readBinary(offset, le));
            assertStatus(NdefTagEmulator.SW_OK, part);
            byte[] bytes = data(part);
            message.write(bytes, 0, bytes.length);
            offset += bytes.length;
        }
        return message.toByteArray();
    }

    /** Decodifica un messaggio con un solo record URI breve e ricostruisce il link. */
    private static String decodeUri(byte[] message) {
        assertEquals("header: MB+ME+SR, well-known", 0xD1, message[0] & 0xFF);
        assertEquals(1, message[1]);
        int payloadLength = message[2] & 0xFF;
        assertEquals("tipo URI", 'U', message[3]);
        assertEquals(4 + payloadLength, message.length);
        int prefix = message[4] & 0xFF;
        String rest = new String(message, 5, payloadLength - 1, StandardCharsets.UTF_8);
        switch (prefix) {
            case 0x00: return rest;
            case 0x03: return "http://" + rest;
            case 0x04: return "https://" + rest;
            default: throw new AssertionError("prefisso inatteso " + prefix);
        }
    }

    @Test
    public void reader_getsJoinLink() {
        assertEquals(JOIN_URL, decodeUri(readWholeTag(0xFF)));
    }

    @Test
    public void reader_getsJoinLink_whenReadingInSmallChunks() {
        assertEquals(JOIN_URL, decodeUri(readWholeTag(7)));
    }

    @Test
    public void capabilityContainer_declaresReadOnlyNdefFile() {
        emulator.process(selectAid(NdefTagEmulator.NDEF_AID));
        emulator.process(selectFile(0xE103));
        byte[] cc = data(emulator.process(readBinary(0, 0x0F)));

        assertEquals("CCLEN", 0x000F, ((cc[0] & 0xFF) << 8) | (cc[1] & 0xFF));
        assertEquals("TLV NDEF File Control", 0x04, cc[7]);
        assertEquals("ID file NDEF", 0xE104, ((cc[9] & 0xFF) << 8) | (cc[10] & 0xFF));
        assertEquals("lettura libera", 0x00, cc[13]);
        assertEquals("scrittura vietata", 0xFF, cc[14] & 0xFF);
    }

    @Test
    public void httpsLink_usesShortPrefix() {
        NdefTagEmulator.setUrl("https://cucuridu.example/partecipaStanza/XYZ");
        assertEquals("https://cucuridu.example/partecipaStanza/XYZ", decodeUri(readWholeTag(0xFF)));
    }

    @Test
    public void otherScheme_isKeptWhole() {
        NdefTagEmulator.setUrl("cucuridu://stanza/XYZ");
        assertEquals("cucuridu://stanza/XYZ", decodeUri(readWholeTag(0xFF)));
    }

    @Test
    public void disabled_answersNotFound() {
        NdefTagEmulator.setEnabled(false);
        assertArrayEquals(NdefTagEmulator.SW_NOT_FOUND, emulator.process(selectAid(NdefTagEmulator.NDEF_AID)));
    }

    @Test
    public void withoutUrl_answersNotFound() {
        NdefTagEmulator.clear();
        assertArrayEquals(NdefTagEmulator.SW_NOT_FOUND, emulator.process(selectAid(NdefTagEmulator.NDEF_AID)));
    }

    @Test
    public void wrongAid_isRejected() {
        byte[] other = {(byte) 0xA0, 0x00, 0x00, 0x00, 0x03, 0x10, 0x10};
        assertArrayEquals(NdefTagEmulator.SW_NOT_FOUND, emulator.process(selectAid(other)));
        // e dopo un AID sbagliato non si puo' leggere nulla
        assertArrayEquals(NdefTagEmulator.SW_NOT_FOUND, emulator.process(selectFile(0xE104)));
    }

    @Test
    public void readWithoutSelecting_isRefused() {
        assertArrayEquals(NdefTagEmulator.SW_CONDITIONS, emulator.process(readBinary(0, 2)));

        emulator.process(selectAid(NdefTagEmulator.NDEF_AID));
        assertArrayEquals("app selezionata ma nessun file", NdefTagEmulator.SW_CONDITIONS,
                emulator.process(readBinary(0, 2)));
    }

    @Test
    public void reset_forgetsPreviousConversation() {
        emulator.process(selectAid(NdefTagEmulator.NDEF_AID));
        emulator.process(selectFile(0xE104));
        emulator.reset();
        assertArrayEquals(NdefTagEmulator.SW_CONDITIONS, emulator.process(readBinary(0, 2)));
    }

    @Test
    public void unknownFile_isNotFound() {
        emulator.process(selectAid(NdefTagEmulator.NDEF_AID));
        assertArrayEquals(NdefTagEmulator.SW_NOT_FOUND, emulator.process(selectFile(0x1234)));
    }

    @Test
    public void tag_isReadOnly() {
        emulator.process(selectAid(NdefTagEmulator.NDEF_AID));
        emulator.process(selectFile(0xE104));
        byte[] write = apdu(0xD6, 0x00, 0x00, new byte[]{0x00, 0x00}, -1);
        assertArrayEquals(NdefTagEmulator.SW_SECURITY, emulator.process(write));
    }

    @Test
    public void unsupportedCommands_areAnswered() {
        assertArrayEquals(NdefTagEmulator.SW_INS_NOT_SUPPORTED, emulator.process(apdu(0x84, 0, 0, null, 8)));
        assertArrayEquals(NdefTagEmulator.SW_CLA_NOT_SUPPORTED,
                emulator.process(new byte[]{(byte) 0x80, (byte) 0xA4, 0x04, 0x00}));
        assertArrayEquals(NdefTagEmulator.SW_UNKNOWN, emulator.process(new byte[]{0x00}));
        assertArrayEquals(NdefTagEmulator.SW_UNKNOWN, emulator.process(null));
    }

    @Test
    public void readBeyondEnd_isRejected_andReadAtEndIsEmpty() {
        emulator.process(selectAid(NdefTagEmulator.NDEF_AID));
        emulator.process(selectFile(0xE104));
        int fileLength = NdefTagEmulator.buildNdefFile(JOIN_URL).length;

        assertArrayEquals(NdefTagEmulator.SW_WRONG_PARAMS, emulator.process(readBinary(fileLength + 1, 4)));
        byte[] atEnd = emulator.process(readBinary(fileLength, 4));
        assertArrayEquals(NdefTagEmulator.SW_OK, atEnd);
    }

    @Test
    public void tooLongUrl_isRejected() {
        StringBuilder url = new StringBuilder("http://192.168.43.1:3000/");
        for (int i = 0; i < 300; i++) url.append('a');
        try {
            NdefTagEmulator.setUrl(url.toString());
            fail("un link cosi' lungo non ci sta in un tag");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void emptyUrl_isRejected() {
        try {
            NdefTagEmulator.setUrl("");
            fail("link vuoto");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void realisticJoinLink_fitsInASingleRead() {
        // un host con IP di rete interna e codice stanza lungo deve starci in una sola lettura (MLe = 59)
        String url = "http://192.168.100.254:3000/partecipaStanza/ABCDEFGH";
        int length = NdefTagEmulator.buildNdefFile(url).length;
        assertEquals(true, length <= 0x3B);
    }
}
