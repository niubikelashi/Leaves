package org.leavesmc.leaves.entity.photographer;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.craftbukkit.CraftWorld;
import org.leavesmc.leaves.LeavesLogger;
import org.leavesmc.leaves.replay.BukkitRecorderOption;
import org.leavesmc.leaves.replay.RecorderOption;
import org.leavesmc.leaves.replay.ServerPhotographer;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.CompletableFuture;

public final class CraftPhotographerManager implements PhotographerManager {
    public static final CraftPhotographerManager INSTANCE = new CraftPhotographerManager();
    private final Map<UUID, ServerPhotographer> cameras = new LinkedHashMap<>();
    private final Set<CompletableFuture<Void>> pending = new HashSet<>();
    private boolean closing;

    private CraftPhotographerManager() {}

    public static void checkThread() {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException("Camera lifecycle requires the server thread");
    }

    public boolean active() { return !cameras.isEmpty(); }

    @Override public Photographer getPhotographer(UUID uuid) {
        var camera = cameras.get(uuid);
        return camera == null ? null : camera.getBukkitEntity();
    }

    @Override public Photographer getPhotographer(String id) {
        for (var camera : cameras.values()) if (camera.cameraId.equalsIgnoreCase(id)) return camera.getBukkitEntity();
        return null;
    }

    @Override public Collection<Photographer> getPhotographers() {
        return cameras.values().stream().<Photographer>map(ServerPhotographer::getBukkitEntity).toList();
    }

    @Override public Photographer createPhotographer(String id, Location location) {
        return createPhotographer(id, location, new BukkitRecorderOption());
    }

    @Override public Photographer createPhotographer(String id, Location location, BukkitRecorderOption options) {
        checkThread();
        if (closing || !id.matches("[a-zA-Z0-9_]{1,16}") || !location.isWorldLoaded() || getPhotographer(id) != null
            || Bukkit.getPlayerExact(id) != null || options.serverName == null) return null;
        location.checkFinite();
        ServerPhotographer camera = null;
        try {
            camera = new ServerPhotographer(((CraftWorld) location.getWorld()).getHandle(), id, RecorderOption.createFromBukkit(options));
            cameras.put(camera.getUUID(), camera);
            camera.start(location);
            return camera.getBukkitEntity();
        } catch (IOException | RuntimeException ex) {
            LeavesLogger.LOGGER.error("Could not start camera {}", id, ex);
            if (camera != null) camera.remove(false, false);
            return null;
        }
    }

    @Override public void removePhotographer(UUID uuid) {
        checkThread();
        var p = getPhotographer(uuid);
        if (p != null) p.stopRecording();
    }

    @Override public void removePhotographer(String id) {
        checkThread();
        var p = getPhotographer(id);
        if (p != null) p.stopRecording();
    }

    @Override public void removeAllPhotographers() {
        checkThread();
        for (var camera : List.copyOf(cameras.values())) camera.remove(true, true);
    }

    public void removeIn(net.minecraft.server.level.ServerLevel level) {
        checkThread();
        for (var camera : List.copyOf(cameras.values())) {
            if (camera.level() == level) camera.remove(true, true);
        }
    }

    public void detach(ServerPhotographer camera, Runnable finish, boolean async) {
        cameras.remove(camera.getUUID(), camera);
        if (!async) {
            finish.run();
            return;
        }
        pending.add(CompletableFuture.runAsync(finish, Thread::startVirtualThread).exceptionally(error -> {
            LeavesLogger.LOGGER.error("Failed to save replay {}", camera.cameraId, error);
            return null;
        }));
    }

    public void tick() {
        pending.removeIf(CompletableFuture::isDone);
        if (active()) for (var camera : List.copyOf(cameras.values())) camera.cameraTick();
    }

    public void shutdown() {
        closing = true;
        if (active()) removeAllPhotographers();
        pending.forEach(CompletableFuture::join);
        pending.clear();
    }
}
