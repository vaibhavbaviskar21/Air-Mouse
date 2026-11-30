package org.jadoo.airmouse;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class Wire {
    static final int SIZE = 50;
    static final int MOTION = 1;
    static final int PING = 2;
    static final int REPORT = 4;
    static final int COMMAND = 5;
    static final int ACK = 6;
    static final int LAST_SEQUENCE = 0x7fffffff;
    static final int PONG = 3;
    private static final int HEADER = 16;
    private static final int BODY = 18;

    final InetSocketAddress address;
    private final long salt = new SecureRandom().nextLong();
    private final SecretKeySpec key;
    private final Cipher encrypt;
    private final Cipher decrypt;
    private final ByteBuffer packet = littleEndian(new byte[SIZE]);
    private final ByteBuffer body = littleEndian(new byte[BODY]);
    private final ByteBuffer nonce = littleEndian(new byte[12]);

    Wire(String code) throws GeneralSecurityException {
        byte[] bytes = Base64.getUrlDecoder().decode(code.trim());
        if (bytes.length != 38) {
            throw new IllegalArgumentException("Enter the connection code shown on the PC.");
        }
        ByteBuffer data = littleEndian(bytes);
        byte[] ip = new byte[4];
        data.get(ip);
        int port = Short.toUnsignedInt(data.getShort());
        key = new SecretKeySpec(bytes, 6, 32, "ChaCha20");
        try {
            InetAddress host = InetAddress.getByAddress(ip);
            if (port == 0 || !(host.isSiteLocalAddress() || host.isLoopbackAddress())) {
                throw new IllegalArgumentException("The PC address must be a private IPv4 address.");
            }
            address = new InetSocketAddress(host, port);
        } catch (UnknownHostException impossible) {
            throw new IllegalArgumentException(impossible);
        }
        String algorithm = "ChaCha20/Poly1305/NoPadding";
        try {
            Cipher.getInstance(algorithm);
        } catch (GeneralSecurityException unsupported) {
            algorithm = "ChaCha20-Poly1305";
        }
        encrypt = Cipher.getInstance(algorithm);
        decrypt = Cipher.getInstance(algorithm);
    }

    ByteBuffer encode(int type, int sequence, int[] totals, int buttons)
            throws GeneralSecurityException {
        body.clear();
        for (int total : totals) body.putInt(total);
        body.put((byte) buttons).put((byte) 0);
        return encodeBody(type, sequence, body.array());
    }

    ByteBuffer encodeBody(int type, int sequence, byte[] payload) throws GeneralSecurityException {
        packet.clear();
        packet.put((byte) 0xa5).put((byte) 1).put((byte) type).put((byte) 0)
                .putInt((int) salt).putInt(sequence).putInt((int) (salt >>> 32));
        init(encrypt, Cipher.ENCRYPT_MODE, sequence, false);
        encrypt.updateAAD(packet.array(), 0, HEADER);
        encrypt.doFinal(payload, 0, BODY, packet.array(), HEADER);
        packet.position(0);
        packet.limit(SIZE);
        return packet;
    }

    boolean isPong(ByteBuffer received, int sequence) {
        return reply(received, PONG, sequence) != null;
    }

    ByteBuffer reply(ByteBuffer received, int type, int sequence) {
        if (received.remaining() != SIZE || received.getInt(0) != (type << 16 | 0x01a5)
                || received.getInt(4) != (int) salt || received.getInt(8) != sequence
                || received.getInt(12) != (int) (salt >>> 32)) {
            return null;
        }
        try {
            init(decrypt, Cipher.DECRYPT_MODE, sequence, true);
            decrypt.updateAAD(received.array(), 0, HEADER);
            decrypt.doFinal(received.array(), HEADER, BODY + 16, body.array(), 0);
            body.clear();
            return body;
        } catch (GeneralSecurityException rejected) {
            return null;
        }
    }

    private void init(Cipher cipher, int mode, int sequence, boolean reply)
            throws GeneralSecurityException {
        nonce.putLong(0, salt).putInt(8, reply ? sequence | Integer.MIN_VALUE : sequence);
        cipher.init(mode, key, new IvParameterSpec(nonce.array()));
    }

    static ByteBuffer littleEndian(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }
}
