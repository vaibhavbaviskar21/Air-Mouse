package org.jadoo.airmouse;

import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;

import java.util.Collection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;

final class NearbyComputers implements NsdManager.DiscoveryListener {
    private final NsdManager manager;
    private final Executor ui;
    private final BiConsumer<Collection<String>, Boolean> update;
    private final LinkedHashMap<String, String> names = new LinkedHashMap<>();
    private boolean active;

    NearbyComputers(NsdManager manager, Executor ui, BiConsumer<Collection<String>, Boolean> update) {
        this.manager = manager;
        this.ui = ui;
        this.update = update;
    }

    void start() {
        if (manager == null) {
            update.accept(Collections.emptyList(), false);
            return;
        }
        active = true;
        try {
            manager.discoverServices("_airmouse._udp.", NsdManager.PROTOCOL_DNS_SD, this);
        } catch (IllegalArgumentException | IllegalStateException | SecurityException failure) {
            failed();
        }
    }

    void close() {
        if (!active) return;
        active = false;
        try {
            manager.stopServiceDiscovery(this);
        } catch (IllegalArgumentException | IllegalStateException alreadyStopped) {
            // Service discovery has stopped at the system level.
        }
    }

    @Override public void onDiscoveryStarted(String type) { }
    @Override public void onDiscoveryStopped(String type) { }
    @Override public void onStartDiscoveryFailed(String type, int code) { ui.execute(this::failed); }
    @Override public void onStopDiscoveryFailed(String type, int code) { }

    @Override public void onServiceFound(NsdServiceInfo service) {
        ui.execute(() -> {
            if (!active) return;
            String name = service.getServiceName();
            if (name == null || name.trim().isEmpty()) return;
            names.put(name, name);
            update.accept(new ArrayList<>(names.values()), true);
        });
    }

    @Override public void onServiceLost(NsdServiceInfo service) {
        ui.execute(() -> {
            if (!active) return;
            names.remove(service.getServiceName());
            update.accept(new ArrayList<>(names.values()), true);
        });
    }

    private void failed() {
        if (!active) return;
        active = false;
        update.accept(Collections.emptyList(), false);
    }
}
