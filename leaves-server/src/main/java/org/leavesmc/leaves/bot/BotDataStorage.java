package org.leavesmc.leaves.bot;

import com.mojang.logging.LogUtils;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.ValueInput;
import org.jetbrains.annotations.NotNull;
import org.leavesmc.leaves.util.TagUtil;
import org.slf4j.Logger;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.UUID;

public class BotDataStorage implements IPlayerDataStorage {

    private static final LevelResource BOT_DATA_DIR = new LevelResource("fakeplayerdata");
    private static final LevelResource BOT_LIST_FILE = new LevelResource("fakeplayer.dat");

    private static final Logger LOGGER = LogUtils.getLogger();
    private final File botDir;
    private final File botListFile;

    private CompoundTag savedBotList;

    public BotDataStorage(LevelStorageSource.@NotNull LevelStorageAccess session) {
        this.botDir = session.getLevelPath(BOT_DATA_DIR).toFile();
        this.botListFile = session.getLevelPath(BOT_LIST_FILE).toFile();
        this.botDir.mkdirs();

        this.savedBotList = new CompoundTag();
        if (this.botListFile.exists() && this.botListFile.isFile()) {
            try {
                Optional.of(NbtIo.readCompressed(this.botListFile.toPath(), NbtAccounter.create(64L << 20))).ifPresent(tag -> this.savedBotList = tag);
            } catch (Exception exception) {
                BotDataStorage.LOGGER.warn("Failed to load player data list");
            }
        }
    }

    @Override
    public void save(Player player) {
        if (!(player instanceof ServerBot bot) || !saveBot(bot)) {
            throw new IllegalStateException("Could not persist fakeplayer");
        }
    }

    private static void replace(Path target, CompoundTag data) throws IOException {
        Path temporary = Files.createTempFile(target.getParent(), "bot-", ".tmp");
        try {
            NbtIo.writeCompressed(data, temporary);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    boolean saveBot(ServerBot bot) {
        String raw = bot.createState.realName();
        if (!BotUtil.getBotUUID(raw).equals(bot.getUUID())) return false;
        try {
            CompoundTag entry = new CompoundTag();
            entry.putString("name", bot.createState.name());
            entry.store("uuid", UUIDUtil.CODEC, bot.getUUID());
            entry.putBoolean("resume", bot.resume);
            CompoundTag updated = this.savedBotList.copy();
            updated.put(raw, entry);
            replace(this.botDir.toPath().resolve(bot.getStringUUID() + ".dat"), TagUtil.saveEntityWithoutId(bot));
            replace(this.botListFile.toPath(), updated);
            this.savedBotList = updated;
            return true;
        } catch (Exception exception) {
            LOGGER.warn("Failed to save fakeplayer data for {}", raw, exception);
            return false;
        }
    }

    @Override
    public Optional<ValueInput> load(Player player, ProblemReporter reporter) {
        if (!(player instanceof ServerBot)) return Optional.empty();
        String raw = player.getScoreboardName();
        UUID expected = BotUtil.getBotUUID(raw);
        if (!expected.equals(player.getUUID())) return Optional.empty();
        CompoundTag entry = this.savedBotList.getCompound(raw).orElse(null);
        if (entry == null || !entry.read("uuid", UUIDUtil.CODEC).filter(expected::equals).isPresent()) return Optional.empty();
        return this.read(expected.toString()).flatMap(nbt -> {
            CompoundTag status = nbt.getCompound("createStatus").orElse(null);
            if (status == null || !raw.equals(status.getStringOr("realName", ""))
                || !entry.getStringOr("name", "").equals(status.getStringOr("name", ""))
                || nbt.read("UUID", UUIDUtil.CODEC).filter(expected::equals).isEmpty()) {
                LOGGER.warn("Refusing inconsistent fakeplayer data for {}", raw);
                return Optional.empty();
            }
            status.putString("name", BotUtil.getFullName(raw));
            ValueInput valueInput = TagValueInput.create(reporter, player.registryAccess(), nbt);
            player.load(valueInput);
            return Optional.of(valueInput);
        });
    }

    boolean reserved(String raw) {
        return this.savedBotList.contains(raw) || Files.exists(this.botDir.toPath().resolve(BotUtil.getBotUUID(raw) + ".dat"));
    }

    void consume(String raw) {
        CompoundTag updated = this.savedBotList.copy();
        updated.remove(raw);
        try {
            replace(this.botListFile.toPath(), updated);
            this.savedBotList = updated;
            Files.deleteIfExists(this.botDir.toPath().resolve(BotUtil.getBotUUID(raw) + ".dat"));
        } catch (IOException error) {
            LOGGER.warn("Failed to retire restored fakeplayer data for {}", raw, error);
        }
    }

    public Optional<CompoundTag> read(String uuid) {
        File file = new File(this.botDir, uuid + ".dat");
        if (file.exists() && file.isFile()) {
            try {
                return Optional.of(NbtIo.readCompressed(file.toPath(), NbtAccounter.create(64L << 20)));
            } catch (Exception exception) {
                BotDataStorage.LOGGER.warn("Failed to read fakeplayer data for {}", uuid);
            }
        }
        return Optional.empty();
    }

    public CompoundTag getSavedBotList() {
        return savedBotList;
    }
}
