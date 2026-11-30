package org.jadoo.airmouse;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public final class TransportSnapshotTest {
    public static void main(String[] args) throws Exception {
        try (var receiver = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {
            receiver.setSoTimeout(2000);
            byte[] pairing = new byte[38];
            Wire.littleEndian(pairing).put(new byte[]{127, 0, 0, 1}).putShort((short) receiver.getLocalPort());
            var wire = new Wire(Base64.getUrlEncoder().withoutPadding().encodeToString(pairing));
            var transport = new Transport(wire, new Transport.Listener() {
                @Override public void status(boolean connected, String message) { }
                @Override public void ended() { }
            });
            Thread worker = new Thread(transport, "snapshot-test");
            worker.start();
            try {
                Snapshot initial = receive(receiver);
                check(initial.buttons == 0, "first snapshot had a held button");
                Thread motion = new Thread(() -> {
                    for (int i = 0; i < 400; i++) transport.move(0, .25f, .5f);
                });
                motion.start();
                for (int i = 0; i < 80; i++) transport.move(2, -.25f, 1f);
                transport.button(1, true);
                motion.join();
                Snapshot sent = await(receiver, new int[]{25600, 51200, -5120, 20480}, 1);
                check(sent.sequence > initial.sequence, "motion did not advance the packet sequence");
                transport.close();
                Snapshot released = await(receiver, sent.totals, 0);
                check(released.sequence > sent.sequence, "close did not publish a final release");
            } finally {
                transport.close();
                worker.join(3000);
                check(!worker.isAlive(), "UDP worker did not stop");
            }
        }
        System.out.println("Transport coalescing and final release passed");
    }

    private static Snapshot await(DatagramSocket socket, int[] totals, int buttons) throws Exception {
        long limit = System.nanoTime() + 2_000_000_000L;
        while (System.nanoTime() < limit) {
            Snapshot snapshot = receive(socket);
            if (snapshot.buttons == buttons && Arrays.equals(snapshot.totals, totals)) return snapshot;
        }
        throw new AssertionError("the latest complete snapshot was not received");
    }

    private static Snapshot receive(DatagramSocket socket) throws Exception {
        byte[] data = new byte[Wire.SIZE];
        var packet = new DatagramPacket(data, data.length);
        socket.receive(packet);
        check(packet.getLength() == Wire.SIZE, "unexpected datagram size");
        ByteBuffer header = Wire.littleEndian(data);
        int sequence = header.getInt(8);
        ByteBuffer nonce = Wire.littleEndian(new byte[12]);
        nonce.putInt(header.getInt(4)).putInt(header.getInt(12)).putInt(sequence);
        var cipher = Cipher.getInstance("ChaCha20-Poly1305");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(new byte[32], "ChaCha20"),
                new IvParameterSpec(nonce.array()));
        cipher.updateAAD(data, 0, 16);
        ByteBuffer contents = Wire.littleEndian(cipher.doFinal(data, 16, 34));
        return new Snapshot(sequence, new int[]{contents.getInt(), contents.getInt(), contents.getInt(), contents.getInt()},
                contents.get());
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private record Snapshot(int sequence, int[] totals, int buttons) { }
}
