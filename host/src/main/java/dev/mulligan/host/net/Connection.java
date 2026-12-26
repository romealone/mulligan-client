package dev.mulligan.host.net;

import dev.mulligan.protocol.Protocol;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * One connection carrying protocol messages as text frames: a four-byte length, then that
 * many bytes. Frames above the protocol's size limit end the connection.
 *
 * <p>After {@link #secure(boolean)} every frame is encrypted between the two players'
 * computers (X25519 key agreement, then AES-256-GCM with a separate key and a frame counter
 * for each direction), so a relay in the middle only sees noise and cannot alter or replay
 * frames. The agreement is not tied to an identity, so both ends also get a six-digit
 * {@link #check() check number}: if the two players read the same number, nobody sits in
 * between.
 */
public final class Connection implements AutoCloseable {
    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;
    private javax.crypto.spec.SecretKeySpec sendKey, receiveKey;
    private long sendCount, receiveCount;
    private volatile String check;

    private static final String KEY_GREETING = "MULLIGAN-KEY 1 ";

    /**
     * Agrees keys with the other end; both ends must call this at the same point. From then
     * on frames are encrypted.
     *
     * @param host true on the host's end, false on the joiner's
     * @return false (and the connection is closed) if the other end did not take part
     */
    public boolean secure(boolean host) {
        try {
            java.security.KeyPair mine = java.security.KeyPairGenerator.getInstance("X25519").generateKeyPair();
            byte[] myPublic = mine.getPublic().getEncoded();
            synchronized (this) { writeRaw((KEY_GREETING + java.util.Base64.getEncoder().encodeToString(myPublic)).getBytes(StandardCharsets.UTF_8)); }
            socket.setSoTimeout(15_000);
            byte[] first = readRaw();
            socket.setSoTimeout(0);
            String greeting = new String(first, StandardCharsets.UTF_8);
            if (!greeting.startsWith(KEY_GREETING)) throw new IOException("the other end did not offer a key");
            byte[] theirPublic = java.util.Base64.getDecoder().decode(greeting.substring(KEY_GREETING.length()).strip());
            javax.crypto.KeyAgreement ka = javax.crypto.KeyAgreement.getInstance("X25519");
            ka.init(mine.getPrivate());
            ka.doPhase(java.security.KeyFactory.getInstance("X25519").generatePublic(new java.security.spec.X509EncodedKeySpec(theirPublic)), true);
            byte[] hostPublic = host ? myPublic : theirPublic, joinerPublic = host ? theirPublic : myPublic;
            byte[] salt = new byte[hostPublic.length + joinerPublic.length];
            System.arraycopy(hostPublic, 0, salt, 0, hostPublic.length);
            System.arraycopy(joinerPublic, 0, salt, hostPublic.length, joinerPublic.length);
            byte[] root = hmac(salt, ka.generateSecret());
            byte[] toHost = hmac(root, "mulligan to host".getBytes(StandardCharsets.UTF_8));
            byte[] toJoiner = hmac(root, "mulligan to joiner".getBytes(StandardCharsets.UTF_8));
            byte[] c = hmac(root, "mulligan check".getBytes(StandardCharsets.UTF_8));
            int n = (((c[0] & 0x7f) << 24) | ((c[1] & 0xff) << 16) | ((c[2] & 0xff) << 8) | (c[3] & 0xff)) % 1_000_000;
            synchronized (this) {
                sendKey = new javax.crypto.spec.SecretKeySpec(host ? toJoiner : toHost, "AES");
                receiveKey = new javax.crypto.spec.SecretKeySpec(host ? toHost : toJoiner, "AES");
            }
            check = String.format("%03d %03d", n / 1000, n % 1000);
            return true;
        } catch (IOException | java.security.GeneralSecurityException | IllegalArgumentException e) {
            close();
            return false;
        }
    }

    /** The first frame the other end sent if it was not a key offer is lost; old versions are told to update by the caller. */
    public boolean secured() { return check != null; }

    /** Six digits that are the same on both ends only if nobody is in between. Null before {@link #secure}. */
    public String check() { return check; }

    private static byte[] hmac(byte[] key, byte[] data) throws java.security.GeneralSecurityException {
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    private static byte[] seal(int mode, javax.crypto.spec.SecretKeySpec key, long counter, byte[] data) throws java.security.GeneralSecurityException {
        byte[] nonce = new byte[12];
        for (int i = 0; i < 8; i++) nonce[11 - i] = (byte) (counter >>> (8 * i));
        javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new javax.crypto.spec.GCMParameterSpec(128, nonce));
        return cipher.doFinal(data);
    }

    private void writeRaw(byte[] bytes) throws IOException {
        out.writeInt(bytes.length);
        out.write(bytes);
        out.flush();
    }

    private byte[] readRaw() throws IOException {
        int len = in.readInt();
        if (len < 0 || len > Protocol.MAX_FRAME_BYTES + 64) throw new IOException("bad frame length " + len);
        byte[] bytes = new byte[len];
        in.readFully(bytes);
        return bytes;
    }

    public Connection(Socket socket) throws IOException {
        this.socket = socket;
        socket.setTcpNoDelay(true);
        this.in = new DataInputStream(socket.getInputStream());
        this.out = new DataOutputStream(socket.getOutputStream());
    }

    /** Sends one frame. Returns false if the connection is gone. */
    public synchronized boolean send(String text) {
        try {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            if (bytes.length > Protocol.MAX_FRAME_BYTES) throw new IOException("frame too large");
            if (sendKey != null) bytes = seal(javax.crypto.Cipher.ENCRYPT_MODE, sendKey, sendCount++, bytes);
            writeRaw(bytes);
            return true;
        } catch (IOException | java.security.GeneralSecurityException e) {
            close();
            return false;
        }
    }

    /** Waits for one frame. Returns null once the connection is closed or misbehaves. */
    public String receive() {
        try {
            byte[] bytes = readRaw();
            javax.crypto.spec.SecretKeySpec key;
            synchronized (this) { key = receiveKey; }
            if (key != null) bytes = seal(javax.crypto.Cipher.DECRYPT_MODE, key, receiveCount++, bytes);   // fails if altered, replayed or out of order
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (EOFException e) {
            close();
            return null;
        } catch (IOException | java.security.GeneralSecurityException e) {
            close();
            return null;
        }
    }

    /** As {@link #receive()}, but gives up (and closes) after this long. Later reads wait without limit again. */
    public String receive(int timeoutMillis) {
        try {
            socket.setSoTimeout(timeoutMillis);
            String frame = receive();
            if (frame != null) socket.setSoTimeout(0);
            return frame;
        } catch (IOException e) {
            close();
            return null;
        }
    }

    public boolean open() { return !socket.isClosed(); }

    public String remote() { return String.valueOf(socket.getRemoteSocketAddress()); }

    @Override public void close() {
        try { socket.close(); } catch (IOException e) { /* already gone */ }
    }
}
