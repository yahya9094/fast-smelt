package com.example;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * ماد FastSmelt - افزایش سرعت پخت و ذوب در Furnace، Blast Furnace و Smoker (نسخه 26.3 فابریک)
 */
public class FastSmeltMod implements ModInitializer {

    private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir().resolve("fastsmelt.properties");

    // وضعیت فعال بودن ماد و ضریب سرعت پخت (پیش‌فرض: ۵ برابر سریع‌تر)
    private static volatile boolean modEnabled = true;
    private static volatile int speedMultiplier = 5;

    // نگهداری کوره‌های لودشده در هر دنیا برای اجرای سریع و بدون لگ
    private static final Map<ServerLevel, Set<AbstractFurnaceBlockEntity>> TRACKED_FURNACES = new HashMap<>();

    @Override
    public void onInitialize() {
        loadConfig();

        // همگام‌سازی مجدد تنظیمات هنگام ورود به دنیا (در صورت تغییر در منوی اصلی بازی یا My Mod)
        ServerLifecycleEvents.SERVER_STARTING.register(server -> loadConfig());

        // ثبت دستورات /fastsmelt در چت برای روشن/خاموش کردن و تغییر سرعت پخت
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            dispatcher.register(Commands.literal("fastsmelt")
                    .then(Commands.literal("on").executes(ctx -> {
                        modEnabled = true;
                        saveConfig();
                        ctx.getSource().sendSuccess(() -> Component.literal("ماد FastSmelt روشن شد (سرعت: " + speedMultiplier + "x).")
                                .withStyle(ChatFormatting.GREEN), false);
                        return 1;
                    }))
                    .then(Commands.literal("off").executes(ctx -> {
                        modEnabled = false;
                        saveConfig();
                        ctx.getSource().sendSuccess(() -> Component.literal("ماد FastSmelt خاموش شد.")
                                .withStyle(ChatFormatting.RED), false);
                        return 1;
                    }))
                    .then(Commands.literal("speed")
                            .then(Commands.argument("multiplier", IntegerArgumentType.integer(2, 20))
                                    .executes(ctx -> {
                                        speedMultiplier = IntegerArgumentType.getInteger(ctx, "multiplier");
                                        modEnabled = true;
                                        saveConfig();
                                        ctx.getSource().sendSuccess(() -> Component.literal("سرعت پخت روی " + speedMultiplier + " برابر تنظیم شد.")
                                                .withStyle(ChatFormatting.GOLD), false);
                                        return 1;
                                    })))
                    .executes(ctx -> {
                        modEnabled = !modEnabled;
                        saveConfig();
                        ctx.getSource().sendSuccess(() -> Component.literal(
                                        modEnabled ? "ماد FastSmelt روشن است (سرعت: " + speedMultiplier + "x)." : "ماد FastSmelt خاموش شد.")
                                .withStyle(modEnabled ? ChatFormatting.GREEN : ChatFormatting.RED), false);
                        return 1;
                    }));
        });

        // ثبت کوره هنگام لود شدن یا قرار گرفتن در دنیا
        ServerBlockEntityEvents.BLOCK_ENTITY_LOAD.register((blockEntity, level) -> {
            if (blockEntity instanceof AbstractFurnaceBlockEntity furnace) {
                TRACKED_FURNACES.computeIfAbsent(level, k -> new HashSet<>()).add(furnace);
            }
        });

        // حذف کوره از لیست هنگام کنده شدن یا آنلود شدن چانک
        ServerBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((blockEntity, level) -> {
            if (blockEntity instanceof AbstractFurnaceBlockEntity furnace) {
                Set<AbstractFurnaceBlockEntity> set = TRACKED_FURNACES.get(level);
                if (set != null) {
                    set.remove(furnace);
                }
            }
        });

        // پاکسازی حافظه هنگام بسته شدن دنیا
        ServerLevelEvents.UNLOAD.register((server, level) -> TRACKED_FURNACES.remove(level));

        // اجرای تیک‌های اضافه روی کوره‌هایی که ماده خام داخلشان قرار دارد
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (!modEnabled || speedMultiplier <= 1) {
                return;
            }

            int extraTicks = speedMultiplier - 1;

            for (Map.Entry<ServerLevel, Set<AbstractFurnaceBlockEntity>> entry : TRACKED_FURNACES.entrySet()) {
                ServerLevel level = entry.getKey();
                Set<AbstractFurnaceBlockEntity> furnaces = entry.getValue();
                if (furnaces.isEmpty()) {
                    continue;
                }

                List<AbstractFurnaceBlockEntity> snapshot = new ArrayList<>(furnaces);
                for (AbstractFurnaceBlockEntity furnace : snapshot) {
                    if (furnace.isRemoved()) {
                        furnaces.remove(furnace);
                        continue;
                    }

                    // اگر خانه مواد خام (Slot 0) خالی است، نیازی به پردازش اضافه نیست
                    if (furnace.getItem(0).isEmpty()) {
                        continue;
                    }

                    BlockPos pos = furnace.getBlockPos();
                    if (!level.isLoaded(pos)) {
                        continue;
                    }

                    for (int i = 0; i < extraTicks; i++) {
                        if (furnace.isRemoved() || furnace.getItem(0).isEmpty()) {
                            break;
                        }
                        BlockState currentState = level.getBlockState(pos);
                        AbstractFurnaceBlockEntity.serverTick(level, pos, currentState, furnace);
                    }
                }
            }
        });
    }

    private static void loadConfig() {
        try {
            if (Files.exists(CONFIG_PATH)) {
                Properties props = new Properties();
                try (InputStream in = Files.newInputStream(CONFIG_PATH)) {
                    props.load(in);
                }
                modEnabled = Boolean.parseBoolean(props.getProperty("enabled", "true"));
                int loadedSpeed = Integer.parseInt(props.getProperty("speed", "5"));
                speedMultiplier = Math.max(2, Math.min(20, loadedSpeed));
            } else {
                saveConfig();
            }
        } catch (Exception ignored) {
        }
    }

    private static void saveConfig() {
        try {
            Files.createDirectories(CONFIG_PATH.getParent());
            Properties props = new Properties();
            props.setProperty("enabled", Boolean.toString(modEnabled));
            props.setProperty("speed", Integer.toString(speedMultiplier));
            try (OutputStream out = Files.newOutputStream(CONFIG_PATH)) {
                props.store(out, "FastSmelt Configuration");
            }
        } catch (Exception ignored) {
        }
    }
}
