package com.example.wasmtest.computer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * In-memory radio medium shared by {@link RadioDevice}s. Devices subscribed to the same
 * channel hear each other's packets; other channels are isolated. This is the simulated
 * "airwaves" for the mod: it models in-world radio traffic between computers without any
 * network stack. A single {@link #GLOBAL} instance serves computers in one JVM/world.
 */
public final class RadioBus {
    /** Shared bus for all radio devices created with the convenience constructors. */
    public static final RadioBus GLOBAL = new RadioBus();

    private final Map<Integer, Set<RadioDevice>> subscribersByChannel = new HashMap<>();

    public synchronized void register(RadioDevice device) {
        subscribersByChannel.computeIfAbsent(device.channel(), channel -> new HashSet<>()).add(device);
    }

    public synchronized void unregister(RadioDevice device) {
        Set<RadioDevice> subscribers = subscribersByChannel.get(device.channel());
        if (subscribers != null) {
            subscribers.remove(device);
            if (subscribers.isEmpty()) {
                subscribersByChannel.remove(device.channel());
            }
        }
    }

    /** Moves a device subscription after its channel changed. */
    synchronized void move(RadioDevice device, int fromChannel, int toChannel) {
        unregisterFromChannel(device, fromChannel);
        subscribersByChannel.computeIfAbsent(toChannel, channel -> new HashSet<>()).add(device);
    }

    private void unregisterFromChannel(RadioDevice device, int channel) {
        Set<RadioDevice> subscribers = subscribersByChannel.get(channel);
        if (subscribers != null) {
            subscribers.remove(device);
            if (subscribers.isEmpty()) {
                subscribersByChannel.remove(channel);
            }
        }
    }

    /** Delivers a packet to every other device currently subscribed to {@code channel}. */
    public void broadcast(RadioDevice sender, int channel, byte[] payload) {
        List<RadioDevice> targets;
        synchronized (this) {
            Set<RadioDevice> subscribers = subscribersByChannel.get(channel);
            if (subscribers == null || subscribers.isEmpty()) {
                return;
            }
            targets = new ArrayList<>(subscribers);
        }
        for (RadioDevice target : targets) {
            if (target != sender) {
                target.receive(payload);
            }
        }
    }

    public synchronized int subscriberCount(int channel) {
        Set<RadioDevice> subscribers = subscribersByChannel.get(channel);
        return subscribers == null ? 0 : subscribers.size();
    }
}
