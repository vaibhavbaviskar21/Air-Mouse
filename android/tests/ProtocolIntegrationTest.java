package org.jadoo.airmouse;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.util.concurrent.TimeUnit;

public final class ProtocolIntegrationTest {
    public static void main(String[] args) throws Exception {
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 43160;
        Process agent = new ProcessBuilder(args[0], "127.0.0.1:" + port).redirectErrorStream(true).start();
        try {
            var log = new BufferedReader(new InputStreamReader(agent.getInputStream()));
            String listening = log.readLine();
            require(listening != null && listening.startsWith("Listening on"), "receiver did not bind loopback");
            var wire = new Wire(log.readLine().substring("One-time connection code: ".length()));
            var keys = new KeyCommands();
            var target = Wire.littleEndian(new byte[Wire.SIZE + 1]);
            try (DatagramSocket phone = new DatagramSocket()) {
                phone.connect(wire.address);
                phone.setSoTimeout(750);
                int sequence = 1;
                byte[] tampered = wire.encode(Wire.PING, sequence, new int[4], 0).array().clone();
                tampered[Wire.SIZE - 1] ^= 1;
                send(phone, tampered);
                silence(phone, target);

                byte[] hello = null;
                ByteBuffer pong = null;
                for (int attempt = 1; attempt <= 3; attempt++) {
                    int probe = ++sequence;
                    hello = wire.encode(Wire.PING, probe, new int[4], 0).array().clone();
                    send(phone, hello);
                    try {
                        pong = wire.reply(receive(phone, target), Wire.PONG, probe);
                        if (pong != null) break;
                        System.out.printf("Ignored an unrelated pong while establishing the UDP session (probe %d)%n", attempt);
                    } catch (SocketTimeoutException timeout) {
                        System.out.printf("UDP session probe %d received no pong%n", attempt);
                    }
                }
                require(pong != null && pong.get(0) == 0 && pong.get(1) == 1, "missing authenticated keyboard capability");
                send(phone, hello);
                silence(phone, target);

                keys.enqueue(KeyCommands.RELEASE);
                int commandSequence = ++sequence;
                byte[] command = wire.encodeBody(Wire.COMMAND, commandSequence,
                        keys.packet(commandSequence, 0)).array().clone();
                send(phone, command);
                ByteBuffer ack = wire.reply(receive(phone, target), Wire.ACK, commandSequence);
                require(ack != null && ack.getInt(0) == 1 && ack.get(4) == 1, "release command was not acknowledged");
                int retrySequence = ++sequence;
                send(phone, wire.encodeBody(Wire.COMMAND, retrySequence, keys.packet(retrySequence, 35_000_000)).array());
                ByteBuffer retry = wire.reply(receive(phone, target), Wire.ACK, retrySequence);
                require(retry != null && retry.getInt(0) == 1 && retry.get(4) == 1,
                        "receiver did not acknowledge a retried command");
                send(phone, wire.encode(Wire.REPORT, ++sequence, new int[]{1_100, 4_400, 6, 0}, 0).array());
                int finalProbe = ++sequence;
                send(phone, wire.encode(Wire.PING, finalProbe, new int[4], 0).array());
                require(wire.isPong(receive(phone, target), finalProbe), "report disrupted the pointer channel");
            }
            System.out.println("Java/Rust pairing, authentication, replay rejection, command ACK and telemetry passed");
        } finally {
            agent.destroyForcibly();
            agent.waitFor(3, TimeUnit.SECONDS);
        }
    }

    private static void send(DatagramSocket socket, byte[] data) throws Exception {
        socket.send(new DatagramPacket(data, data.length));
    }

    private static ByteBuffer receive(DatagramSocket socket, ByteBuffer destination) throws Exception {
        var packet = new DatagramPacket(destination.array(), destination.capacity());
        socket.receive(packet);
        return destination.position(0).limit(packet.getLength());
    }

    private static void silence(DatagramSocket socket, ByteBuffer target) throws Exception {
        try {
            receive(socket, target);
            throw new AssertionError("receiver answered a tampered or stale packet");
        } catch (SocketTimeoutException expected) { }
    }

    private static void require(boolean good, String message) {
        if (!good) throw new AssertionError(message);
    }
}
