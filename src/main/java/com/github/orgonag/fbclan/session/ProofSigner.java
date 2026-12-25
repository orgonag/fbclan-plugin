package com.github.orgonag.fbclan.session;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECPoint;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** One in-memory login. Only the returned proofs go on the wire. */
public final class ProofSigner
{
    private static final Set<String> WRITES = Set.of("fb_lfg", "fb_submit_drop", "fb_submit_pbs", "fb_submit_stats",
        "fb_submit_progress");
    private final transient SecureRandom random = new SecureRandom();
    private final transient PrivateKey privateKey;
    private final String publicKey;
    private volatile long skewMs; // The server's clock minus this computer's.

    public ProofSigner() throws GeneralSecurityException
    {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"), random);
        KeyPair pair = generator.generateKeyPair();
        privateKey = pair.getPrivate();
        ECPoint point = ((ECPublicKey) pair.getPublic()).getW();
        publicKey = String.format(Locale.ROOT, "04%064x%064x", point.getAffineX(), point.getAffineY());
    }

    public long skewMs() { return skewMs; }

    /** The server refuses proofs more than a minute out. True when this computer's clock explains that. */
    public boolean adjust(Date server)
    {
        long skew = server == null ? skewMs : server.getTime() - System.currentTimeMillis();
        if (Math.abs(skew - skewMs) < 30_000L) return false;
        skewMs = skew;
        return true;
    }

    public Proof enroll(String characterName) throws GeneralSecurityException
    {
        return sign("enroll", null, characterName);
    }

    public Proof renew(String token) throws GeneralSecurityException
    {
        return sign("renew", token, "");
    }

    public Proof write(String token, String rpc, String body) throws GeneralSecurityException
    {
        if (!WRITES.contains(rpc)) throw new IllegalArgumentException("Unknown player operation");
        return sign("write/" + rpc, token, body);
    }

    public Proof screenshot(String token, String events, byte[] png) throws GeneralSecurityException
    {
        if (png.length == 0 || png.length > 8 * 1024 * 1024) throw new IllegalArgumentException("Invalid image size");
        Set<String> seen = new HashSet<>();
        for (String id : events.split(",", -1))
        {
            if (!UUID.fromString(id).toString().equals(id) || !seen.add(id) || seen.size() > 64)
                throw new IllegalArgumentException("Invalid drop events");
        }
        return sign("screenshot", token, events + "\n" + hex(MessageDigest.getInstance("SHA-256").digest(png)));
    }

    private Proof sign(String action, String token, String payload) throws GeneralSecurityException
    {
        String tokenHash = action.equals("enroll") ? "-" : tokenHash(token);
        byte[] nonce = new byte[16];
        random.nextBytes(nonce);
        String nonceHex = hex(nonce);
        long atMs = System.currentTimeMillis() + skewMs;
        String message = String.join("\n", "fbclan:v1", action, publicKey, Long.toString(atMs),
            nonceHex, tokenHash, digest(payload));
        // Web Crypto expects 32-byte r followed by 32-byte s, without ASN.1 framing.
        Signature signer = Signature.getInstance("SHA256withECDSAinP1363Format");
        signer.initSign(privateKey, random);
        signer.update(message.getBytes(StandardCharsets.UTF_8));
        return new Proof(publicKey, atMs, nonceHex, hex(signer.sign()));
    }

    private static String tokenHash(String token) throws GeneralSecurityException
    {
        if (token == null || !token.matches("[0-9a-f]{64}"))
        {
            throw new IllegalArgumentException("Invalid session token");
        }
        return digest(token);
    }

    private static String digest(String text) throws GeneralSecurityException
    {
        return hex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static String hex(byte[] bytes)
    {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes)
        {
            out.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        }
        return out.toString();
    }

    public static final class Proof
    {
        public final String publicKey;
        public final long atMs;
        public final String nonce;
        public final String signature;

        private Proof(String publicKey, long atMs, String nonce, String signature)
        {
            this.publicKey = publicKey;
            this.atMs = atMs;
            this.nonce = nonce;
            this.signature = signature;
        }
    }
}
