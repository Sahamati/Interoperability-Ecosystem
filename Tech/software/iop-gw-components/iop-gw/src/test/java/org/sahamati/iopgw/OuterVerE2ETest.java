package org.sahamati.iopgw;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.sahamati.iopgw.crypto.Jose;
import org.sahamati.iopgw.crypto.PubKey;
import org.sahamati.iopgw.http.Json;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The outer {@code ver}: everything the gateway sends on /iop carries {@code gwApi.ver}
 * (default 1.0.0), never the core payload's {@code ver}; errors back to the core keep the payload's.
 *
 * <pre>
 * fiu-test-831  FIU; linkedAAs [aa-test-835]
 * aa-test-832   a real AA gateway, used as a hop
 * aa-test-833   a fake Target: records what reaches its /iop and answers with {@link #targetStatus}
 * aa-test-834   a real AA gateway, used as the Target
 * aa-test-835   a fake hop: records the envelope and answers 503
 * </pre>
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OuterVerE2ETest {

    TestNet net;
    TestNet.Party fiu;
    TestNet.Party aa832;
    TestNet.Party aa833;
    TestNet.Party aa834;
    TestNet.Party aa835;
    final List<HttpServer> servers = new ArrayList<>();
    final List<JsonNode> at833 = new CopyOnWriteArrayList<>();
    final List<JsonNode> at835 = new CopyOnWriteArrayList<>();
    volatile int targetStatus = 200;

    @BeforeAll
    void start() throws Exception {
        net = new TestNet();
        fiu = net.add("fiu-test-831", "FIU", "FIU");
        aa832 = net.add("aa-test-832", "AA", "AA");
        aa833 = net.add("aa-test-833", "AA", "AA");
        aa834 = net.add("aa-test-834", "AA", "AA");
        aa835 = net.add("aa-test-835", "AA", "AA");
        fiu.linked = List.of("aa-test-835");
        fiu.aigYaml = "aig:\n  aa:\n    - aa-test-835: [aa-test-833]\n";
        net.start(aa832);
        net.start(aa834);
        net.start(fiu);
        servers.add(fake(aa833, at833, true));
        servers.add(fake(aa835, at835, false));
    }

    @AfterAll
    void stop() {
        servers.forEach(s -> s.stop(0));
        net.close();
    }

    /** Records each body; as a Target answers {@link #targetStatus} with a signed envelope, as a hop 503. */
    HttpServer fake(TestNet.Party p, List<JsonNode> seen, boolean target) throws Exception {
        HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", p.publicPort), 0);
        s.createContext("/", ex -> {
            try {
                seen.add(Json.parseObject(ex.getRequestBody().readAllBytes()));
                if (!target) {
                    ex.sendResponseHeaders(503, -1);
                    return;
                }
                boolean ok = targetStatus < 400;
                byte[] b = ("{\"ver\":\"1.0.0\",\"timestamp\":\"2026-11-26T10:00:00.000Z\",\"txnid\":\"t-833\","
                        + "\"correlationId\":\"" + UUID.randomUUID() + "\","
                        + (ok ? "\"encryptedPayload\":\"a.b.c.d.e\"}" : "\"errorCode\":\"InvalidRequest\",\"errorMsg\":\"synthetic\"}"))
                        .getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("x-jws-signature", Jose.signDetached(b, p.sig, "RS256"));
                ex.sendResponseHeaders(targetStatus, b.length);
                ex.getResponseBody().write(b);
            } catch (Exception e) {
                throw new java.io.IOException(e);
            } finally {
                ex.close();
            }
        });
        s.start();
        return s;
    }

    private static byte[] payload() {
        return ("{\"ver\":\"2.0.0\",\"txnid\":\"" + UUID.randomUUID() + "\",\"ConsentDetail\":{}}").getBytes(StandardCharsets.UTF_8);
    }

    /** An /iop/Consent envelope with {@code ver} 7.7.7: with a Target for a hop, with an Initiator for a Target. */
    private byte[] envelope(TestNet.Party target, boolean forHop, org.sahamati.iopgw.crypto.KeyRing.PrivKey innerKey) throws Exception {
        String inner = Jose.signCompact(payload(), innerKey, "RS256");
        ObjectNode env = Json.object();
        env.put("ver", "7.7.7");
        env.put("timestamp", Json.now());
        env.put("txnid", UUID.randomUUID().toString());
        env.put("correlationId", UUID.randomUUID().toString());
        ObjectNode party = env.putObject(forHop ? "Target" : "Initiator");
        party.put("type", forHop ? "AA" : "FIU");
        party.put("id", forHop ? target.id : fiu.id);
        env.put("encryptedPayload", Jose.encrypt(inner, new PubKey(target.id + "-enc", target.encPub)));
        return Json.bytes(env);
    }

    private HttpResponse<byte[]> post(TestNet.Party to, String keyHeader, TestNet.Party from, byte[] body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(to.publicUrl() + "/iop/Consent"))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .header(keyHeader, from.apiKey())
                .header("x-jws-signature", Jose.signDetached(body, from.sig, "RS256"));
        return net.client.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static String ver(HttpResponse<byte[]> r) {
        return Json.text(Json.parseObject(r.body()), "ver");
    }

    // ------------------------------------------------------------------------------------

    @Test
    void initiatorEnvelopeCarriesGwApiVerAndCoreErrorKeepsPayloadVer() throws Exception {
        at835.clear();
        Map<String, String> h = TestNet.coreHeaders("AA", "aa-test-833", UUID.randomUUID().toString());
        h.put("Http-Retries", "0");
        HttpResponse<byte[]> r = net.call(fiu, "POST", "/fiu-dgw/Consent", h, new String(payload(), StandardCharsets.UTF_8));

        assertEquals(1, at835.size());
        assertEquals("1.0.0", Json.text(at835.get(0), "ver"), "the envelope carries gwApi.ver, not the payload's 2.0.0");
        assertTrue(r.statusCode() >= 500, new String(r.body()));
        assertEquals("true", r.headers().firstValue("IOP-Gw-Error").orElse(null));
        assertEquals("2.0.0", ver(r), "a gateway error to the core keeps the payload's ver");
    }

    @Test
    void hopNeverCopiesTheIncomingVer() throws Exception {
        at833.clear();
        targetStatus = 200;
        HttpResponse<byte[]> r = post(aa832, "client_api_key", fiu, envelope(aa833, true, fiu.sig));
        assertEquals(200, r.statusCode(), new String(r.body()));
        assertEquals(1, at833.size());
        assertEquals("1.0.0", Json.text(at833.get(0), "ver"), "the hop's new envelope carries gwApi.ver");

        targetStatus = 400;
        try {
            HttpResponse<byte[]> e = post(aa832, "client_api_key", fiu, envelope(aa833, true, fiu.sig));
            assertEquals(400, e.statusCode(), new String(e.body()));
            assertEquals("IopDownstreamError", Json.text(Json.parseObject(e.body()), "errorCode"));
            assertEquals("1.0.0", ver(e), "the hop's IopDownstreamError carries gwApi.ver");
        } finally {
            targetStatus = 200;
        }
    }

    @Test
    void targetReplyAndIopErrorsCarryGwApiVer() throws Exception {
        HttpResponse<byte[]> ok = post(aa834, "x-conn_aa_api_key", aa832, envelope(aa834, false, fiu.sig));
        assertEquals(200, ok.statusCode(), new String(ok.body()));
        assertEquals("1.0.0", ver(ok), "a reply as the Target carries gwApi.ver");

        // the inner JWS is signed by the wrong participant: the Target's gateway raises its own error
        HttpResponse<byte[]> own = post(aa834, "x-conn_aa_api_key", aa832, envelope(aa834, false, aa832.sig));
        assertEquals(400, own.statusCode(), new String(own.body()));
        assertEquals("1.0.0", ver(own), "a gateway error on /iop carries gwApi.ver");

        // an error at a hop before anything is forwarded (the Target is the hop itself)
        byte[] bad = ("{\"ver\":\"7.7.7\",\"txnid\":\"" + UUID.randomUUID() + "\",\"correlationId\":\"" + UUID.randomUUID()
                + "\",\"Target\":{\"type\":\"AA\",\"id\":\"aa-test-832\"},\"encryptedPayload\":\"a.b.c.d.e\"}")
                .getBytes(StandardCharsets.UTF_8);
        HttpResponse<byte[]> hopErr = post(aa832, "client_api_key", fiu, bad);
        assertEquals(400, hopErr.statusCode(), new String(hopErr.body()));
        assertEquals("1.0.0", ver(hopErr));
    }
}
