package dev.kvba.reader;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.Arrays;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public class FeedTest {
    private static final String REPO = "Owner/demo";
    private static final String ID = "0123456789abcdef0123456789abcdef";
    private static final String KEY = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
    private static final String CODE = "KVBA1:" + REPO + ":" + ID + ":" + KEY;
    private static final String PATH = "/feeds/" + KEY;
    private final Feed feed = new Feed(CODE);

    private byte[] make(long seq, String text) throws Exception {
        Cipher c = Cipher.getInstance(Feed.AES);
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(new byte[32], "AES"));
        c.updateAAD(("kvba.pages.v1|" + REPO + "|" + ID + "|" + seq).getBytes(UTF_8));
        var b64 = Base64.getUrlEncoder().withoutPadding();
        String data = b64.encodeToString(c.doFinal(text.getBytes(UTF_8)));
        return ("{\"v\":1,\"seq\":" + seq + ",\"nonce\":\"" + b64.encodeToString(c.getIV())
                + "\",\"data\":\"" + data + "\"}").getBytes(UTF_8);
    }

    @Test public void onlyCanonicalProjectSites() {
        assertEquals("https://owner.github.io/demo/feeds/" + ID + ".json", feed.address);
        for (String r : List.of("a/x?y", "evil.com/x", "u/..", "x/y/z", "x/z.github.io",
                "a--b/z", "x@evil.com/t", "https://example.org", "x/t#frag", "a/b%2fz")) {
            assertThrows(IllegalArgumentException.class, () -> new Feed(CODE.replace(REPO, r)));
        }
        for (String code : List.of(CODE + "\n", CODE + "=", CODE.substring(1), CODE.replace(ID, "../"),
                CODE.replace(KEY, "E" + KEY.substring(1, 42) + "B")))
            assertThrows(IllegalArgumentException.class, () -> new Feed(code));
    }

    @Test public void authenticateAllFieldsAndRejectRollback() throws Exception {
        String text = "<rss>虚构简报</rss>";
        byte[] data = make(2, text);
        var snapshot = feed.open(data, null);
        assertArrayEquals(text.getBytes(UTF_8), snapshot.xml);
        assertEquals(2, feed.open(data, snapshot).seq);
        assertEquals(3, feed.open(make(3, text), snapshot).seq);
        assertThrows(Exception.class, () -> feed.open(make(1, text), snapshot));
        assertThrows(Exception.class, () -> feed.open(make(2, "other"), snapshot));
        String wire = new String(data, UTF_8);
        for (String tamper : List.of(wire.replace("seq\":2", "seq\":3"), wire.replace("v\":1", "v\":2"),
                wire.replace("nonce\":\"", "nonce\":\"X"),wire + "{}",wire.replace("data", "text")))
            assertThrows(Exception.class, () -> feed.open(tamper.getBytes(UTF_8), null));
        for (String code : List.of(CODE.replace("Owner", "owner"), CODE.replace(ID, "a" + ID.substring(1)),
                CODE.replace(KEY, "B" + KEY.substring(1))))
            assertThrows(Exception.class, () -> new Feed(code).open(data, null));
        data[data.length - 6] ^= 1;
        assertThrows(Exception.class, () -> feed.open(data, null));
    }

    @Test public void bytesCappedBeforeParsing() throws Exception {
        assertThrows(IOException.class, () -> Feed.read(new ByteArrayInputStream(new byte[Feed.LIMIT + 1]), Feed.LIMIT));
        assertThrows(Exception.class, () -> feed.open(new byte[Feed.LIMIT + 1], null));
        char[] chars = new char[300_000];
        Arrays.fill(chars, 'X');
        byte[] data = make(5, new String(chars));
        assertEquals(chars.length, feed.open(Feed.read(new ByteArrayInputStream(data), Feed.LIMIT), null).xml.length);
    }

    private String[] request(String text) throws Exception {
        return Loopback.parse(new ByteArrayInputStream(text.getBytes(UTF_8)));
    }

    @Test public void requestNeedsHostAndPrivatePath() throws Exception {
        String get = "GET " + PATH + " HTTP/1.1\r\nHost: " + Loopback.HOST + "\r\nUser-Agent: local\r\n\r\n";
        assertEquals(PATH, request(get)[1]);
        assertEquals("HEAD", request(get.replace("GET", "HEAD").replace("Host", "host"))[0]);
        for (String malformed : List.of("", get.replace(PATH, "/"), get.replace(PATH, PATH + "?a"),
                get.replace("GET", "POST"), get.replace("Host", "Nope"), get.replace("Host", "Host "),
                get.replace(Loopback.HOST, "other.local"), get.replace("Host:", "Host: x\r\nHost:"),
                get.replace("HTTP/1.1", "HTTP/1.0"),get.replace("local", "x".repeat(9000))))
            assertNull(request(malformed));
        assertFalse(Loopback.matches(PATH, PATH.toLowerCase()));
        assertTrue(Loopback.matches(PATH, PATH));
    }
}
