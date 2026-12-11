package com.novariscraft.esle;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class NovarisEslePlugin extends JavaPlugin {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String DISCORD_API_BASE = "https://discord.com/api/v10";

    private final Map<String, String> notifiedLinks = new ConcurrentHashMap<>();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private File codesFile;
    private File linksFile;
    private String discordToken;
    private String linkChannelId;
    private int codeDigits;
    private long codeExpireMillis;
    private List<String> rewardCommands;
    private List<String> unlinkCommands;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        reloadPluginConfig();

        Bukkit.getScheduler().runTaskTimerAsynchronously(this, this::pollCompletedLinks, 40L, 60L);
        getLogger().info("NovarisEsle aktif edildi.");
    }

    @Override
    public void onDisable() {
        getLogger().info("NovarisEsle kapatildi.");
    }

    private void reloadPluginConfig() {
        String configuredDir = getConfig().getString("bot-directory", "").trim();
        File baseDir = configuredDir.isEmpty() ? getDataFolder() : new File(configuredDir);
        if (!baseDir.exists() && !baseDir.mkdirs()) {
            getLogger().warning("Klasor olusturulamadi: " + baseDir.getAbsolutePath());
        }

        this.codesFile = new File(baseDir, "link_codes.json");
        this.linksFile = new File(baseDir, "links.json");
        this.discordToken = getConfig().getString("discord-token", "").trim();
        this.linkChannelId = getConfig().getString("link-channel-id", "").trim();
        this.codeDigits = Math.max(4, Math.min(10, getConfig().getInt("code-digits", 6)));
        this.codeExpireMillis = Math.max(30, getConfig().getInt("code-expire-seconds", 300)) * 1000L;
        this.rewardCommands = getConfig().getStringList("reward-commands");
        this.unlinkCommands = getConfig().getStringList("unlink-commands");

        ensureJsonFile(codesFile, "{}");
        ensureJsonFile(linksFile, "{\"byDiscord\":{},\"byMinecraft\":{}}");
    }

    private void ensureJsonFile(File file, String fallback) {
        if (file.exists()) return;
        try {
            if (file.getParentFile() != null) {
                file.getParentFile().mkdirs();
            }
            Files.writeString(file.toPath(), fallback, StandardCharsets.UTF_8);
        } catch (IOException e) {
            getLogger().warning("JSON dosyasi olusturulamadi (" + file.getName() + "): " + e.getMessage());
        }
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender,
                             @NotNull Command command,
                             @NotNull String label,
                             @NotNull String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Component.text("Bu komut sadece oyuncular tarafindan kullanilabilir.", NamedTextColor.RED));
            return true;
        }

        if (!player.hasPermission("novarisesle.use")) {
            player.sendMessage(Component.text("Bu komutu kullanma yetkin yok.", NamedTextColor.RED));
            return true;
        }

        String name = command.getName().toLowerCase();
        if (name.equals("esle")) {
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> handleLinkCommand(player));
            return true;
        }
        if (name.equals("eslakaldir")) {
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> handleUnlinkCommand(player));
            return true;
        }
        return false;
    }

    private synchronized void handleLinkCommand(Player player) {
        JsonObject linksObj = readJsonObject(linksFile, "{\"byDiscord\":{},\"byMinecraft\":{}}");
        String mcKey = player.getName().toLowerCase();
        if (linksObj.has("byMinecraft") && linksObj.get("byMinecraft").isJsonObject()) {
            JsonObject byMinecraft = linksObj.getAsJsonObject("byMinecraft");
            if (byMinecraft.has(mcKey)) {
                Bukkit.getScheduler().runTask(this, () -> {
                    if (!player.isOnline()) return;
                    player.sendMessage(Component.text("Hesabin zaten bir Discord hesabi ile eslenmis.", NamedTextColor.YELLOW));
                    player.sendMessage(Component.text("Kaldirmak icin /eslakaldir komutunu kullanabilirsin.", NamedTextColor.GRAY));
                });
                return;
            }
        }

        JsonObject codesObj = readJsonObject(codesFile, "{}");
        long now = System.currentTimeMillis();

        Set<String> toRemove = new HashSet<>();
        for (Map.Entry<String, JsonElement> entry : codesObj.entrySet()) {
            if (!entry.getValue().isJsonObject()) {
                toRemove.add(entry.getKey());
                continue;
            }
            JsonObject obj = entry.getValue().getAsJsonObject();
            long createdAt = obj.has("createdAt") && obj.get("createdAt").isJsonPrimitive()
                    ? obj.get("createdAt").getAsLong()
                    : 0L;
            String existingPlayer = obj.has("mcName") && obj.get("mcName").isJsonPrimitive()
                    ? obj.get("mcName").getAsString()
                    : "";

            if (now - createdAt > codeExpireMillis || existingPlayer.equalsIgnoreCase(player.getName())) {
                toRemove.add(entry.getKey());
            }
        }
        for (String key : toRemove) {
            codesObj.remove(key);
        }

        String code = generateNumericCode(codesObj, codeDigits);
        String uuidStr = player.getUniqueId().toString();
        JsonObject codeEntry = new JsonObject();
        codeEntry.addProperty("mcName", player.getName());
        codeEntry.addProperty("uuid", uuidStr);
        codeEntry.addProperty("createdAt", now);
        codesObj.add(code, codeEntry);

        writeJsonObject(codesFile, codesObj);
        publishCodeToDiscordChannel(code, player.getName(), uuidStr, now);

        Bukkit.getScheduler().runTask(this, () -> {
            if (!player.isOnline()) return;
            player.sendMessage(Component.text("========================================", NamedTextColor.AQUA));
            player.sendMessage(Component.text("NovarisCraft • Hesap Esleme Kodu", NamedTextColor.GOLD));
            player.sendMessage(Component.text("Kodun: ", NamedTextColor.GRAY)
                    .append(Component.text(code, NamedTextColor.GREEN)));
            player.sendMessage(Component.text("Discord'da 'Hesabi Esle' butonuna tiklayip bu kodu gir.", NamedTextColor.YELLOW));
            player.sendMessage(Component.text("========================================", NamedTextColor.AQUA));
        });
    }

    private synchronized void handleUnlinkCommand(Player player) {
        JsonObject linksObj = readJsonObject(linksFile, "{\"byDiscord\":{},\"byMinecraft\":{}}");
        JsonObject byMinecraft = linksObj.has("byMinecraft") && linksObj.get("byMinecraft").isJsonObject()
                ? linksObj.getAsJsonObject("byMinecraft")
                : new JsonObject();
        JsonObject byDiscord = linksObj.has("byDiscord") && linksObj.get("byDiscord").isJsonObject()
                ? linksObj.getAsJsonObject("byDiscord")
                : new JsonObject();

        String mcKey = player.getName().toLowerCase();
        String linkedDiscordId = null;

        if (byMinecraft.has(mcKey) && byMinecraft.get(mcKey).isJsonPrimitive()) {
            linkedDiscordId = byMinecraft.get(mcKey).getAsString();
            byMinecraft.remove(mcKey);
        }

        Set<String> discordKeysToRemove = new HashSet<>();
        for (Map.Entry<String, JsonElement> entry : byDiscord.entrySet()) {
            if (!entry.getValue().isJsonObject()) continue;
            JsonObject dObj = entry.getValue().getAsJsonObject();
            String dMcKey = dObj.has("mcKey") && dObj.get("mcKey").isJsonPrimitive()
                    ? dObj.get("mcKey").getAsString().toLowerCase()
                    : "";
            String dMcName = dObj.has("mcName") && dObj.get("mcName").isJsonPrimitive()
                    ? dObj.get("mcName").getAsString().toLowerCase()
                    : "";
            if (dMcKey.equals(mcKey) || dMcName.equals(mcKey) || entry.getKey().equals(linkedDiscordId)) {
                if (linkedDiscordId == null) linkedDiscordId = entry.getKey();
                discordKeysToRemove.add(entry.getKey());
            }
        }
        for (String dKey : discordKeysToRemove) {
            byDiscord.remove(dKey);
        }

        JsonObject codesObj = readJsonObject(codesFile, "{}");
        Set<String> codesToRemove = new HashSet<>();
        for (Map.Entry<String, JsonElement> entry : codesObj.entrySet()) {
            if (!entry.getValue().isJsonObject()) continue;
            JsonObject obj = entry.getValue().getAsJsonObject();
            String cName = obj.has("mcName") && obj.get("mcName").isJsonPrimitive()
                    ? obj.get("mcName").getAsString()
                    : "";
            if (cName.equalsIgnoreCase(player.getName())) {
                codesToRemove.add(entry.getKey());
            }
        }
        boolean removedPendingCode = !codesToRemove.isEmpty();
        if (removedPendingCode) {
            for (String key : codesToRemove) {
                codesObj.remove(key);
            }
            writeJsonObject(codesFile, codesObj);
        }

        deletePlayerLinkMessagesInDiscord(player.getName());

        if (linkedDiscordId == null && !removedPendingCode) {
            Bukkit.getScheduler().runTask(this, () -> {
                if (!player.isOnline()) return;
                player.sendMessage(Component.text("Eslesmis bir Discord hesabin veya bekleyen kodun bulunmuyor.", NamedTextColor.RED));
            });
            return;
        }

        linksObj.add("byDiscord", byDiscord);
        linksObj.add("byMinecraft", byMinecraft);
        writeJsonObject(linksFile, linksObj);
        notifiedLinks.remove(mcKey);

        final boolean hadLink = linkedDiscordId != null;
        final String finalDiscordId = linkedDiscordId != null ? linkedDiscordId : "";
        final String finalPlayerName = player.getName();

        Bukkit.getScheduler().runTask(this, () -> {
            if (player.isOnline()) {
                player.sendMessage(Component.text("Discord hesap eslemen basariyla kaldirildi.", NamedTextColor.GREEN));
            }
            if (hadLink && unlinkCommands != null) {
                for (String rawCmd : unlinkCommands) {
                    if (rawCmd == null || rawCmd.isBlank()) continue;
                    String cmd = rawCmd
                            .replace("%player%", finalPlayerName)
                            .replace("%discord_id%", finalDiscordId)
                            .trim();
                    if (cmd.startsWith("/")) cmd = cmd.substring(1);
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
                }
            }
        });
    }

    private void publishCodeToDiscordChannel(String code, String mcName, String uuid, long createdAt) {
        if (discordToken.isEmpty() || linkChannelId.isEmpty()) {
            return;
        }
        try {
            JsonObject payloadObj = new JsonObject();
            payloadObj.addProperty("code", code);
            payloadObj.addProperty("mcName", mcName);
            payloadObj.addProperty("uuid", uuid);
            payloadObj.addProperty("createdAt", createdAt);

            String content = "[NOVARIS_LINK] `" + GSON.toJson(payloadObj).replace("\n", "").replace("\r", "") + "`";
            JsonObject body = new JsonObject();
            body.addProperty("content", content);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(DISCORD_API_BASE + "/channels/" + linkChannelId + "/messages"))
                    .header("Authorization", "Bot " + discordToken)
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(10))
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                getLogger().warning("Discord kanalina kod gonderilemedi (HTTP " + response.statusCode() + "): " + response.body());
            }
        } catch (Exception e) {
            getLogger().warning("Discord API kod gonderim hatasi: " + e.getMessage());
        }
    }

    private void deletePlayerLinkMessagesInDiscord(String mcName) {
        if (discordToken.isEmpty() || linkChannelId.isEmpty()) {
            return;
        }
        try {
            HttpRequest getReq = HttpRequest.newBuilder()
                    .uri(URI.create(DISCORD_API_BASE + "/channels/" + linkChannelId + "/messages?limit=50"))
                    .header("Authorization", "Bot " + discordToken)
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();

            HttpResponse<String> getRes = httpClient.send(getReq, HttpResponse.BodyHandlers.ofString());
            if (getRes.statusCode() < 200 || getRes.statusCode() >= 300) {
                return;
            }

            JsonElement parsed = JsonParser.parseString(getRes.body());
            if (!parsed.isJsonArray()) return;
            JsonArray messages = parsed.getAsJsonArray();

            for (JsonElement el : messages) {
                if (!el.isJsonObject()) continue;
                JsonObject msgObj = el.getAsJsonObject();
                String msgId = msgObj.has("id") ? msgObj.get("id").getAsString() : "";
                String content = msgObj.has("content") ? msgObj.get("content").getAsString() : "";
                if (msgId.isEmpty() || (!content.startsWith("[NOVARIS_LINK]") && !content.startsWith("[NOVARIS_LINKED]"))) {
                    continue;
                }

                if (content.toLowerCase().contains("\"mcname\":\"" + mcName.toLowerCase() + "\"")) {
                    deleteDiscordMessage(msgId);
                }
            }
        } catch (Exception e) {
            getLogger().warning("Discord kanal mesaj silme hatasi: " + e.getMessage());
        }
    }

    private void deleteDiscordMessage(String msgId) {
        if (discordToken.isEmpty() || linkChannelId.isEmpty() || msgId == null || msgId.isEmpty()) {
            return;
        }
        try {
            HttpRequest delReq = HttpRequest.newBuilder()
                    .uri(URI.create(DISCORD_API_BASE + "/channels/" + linkChannelId + "/messages/" + msgId))
                    .header("Authorization", "Bot " + discordToken)
                    .timeout(Duration.ofSeconds(10))
                    .DELETE()
                    .build();
            httpClient.send(delReq, HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) {
        }
    }

    private void syncCompletedLinksFromDiscordChannel(JsonObject linksObj) {
        if (discordToken.isEmpty() || linkChannelId.isEmpty()) {
            return;
        }
        try {
            HttpRequest getReq = HttpRequest.newBuilder()
                    .uri(URI.create(DISCORD_API_BASE + "/channels/" + linkChannelId + "/messages?limit=50"))
                    .header("Authorization", "Bot " + discordToken)
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();

            HttpResponse<String> getRes = httpClient.send(getReq, HttpResponse.BodyHandlers.ofString());
            if (getRes.statusCode() < 200 || getRes.statusCode() >= 300) {
                getLogger().warning("Discord kanal mesajlari okunamadi (HTTP " + getRes.statusCode() + "): " + getRes.body());
                return;
            }

            JsonElement parsed = JsonParser.parseString(getRes.body());
            if (!parsed.isJsonArray()) return;
            JsonArray messages = parsed.getAsJsonArray();

            JsonObject byMinecraft = linksObj.has("byMinecraft") && linksObj.get("byMinecraft").isJsonObject()
                    ? linksObj.getAsJsonObject("byMinecraft")
                    : new JsonObject();
            JsonObject byDiscord = linksObj.has("byDiscord") && linksObj.get("byDiscord").isJsonObject()
                    ? linksObj.getAsJsonObject("byDiscord")
                    : new JsonObject();

            boolean changed = false;

            for (JsonElement el : messages) {
                if (!el.isJsonObject()) continue;
                JsonObject msgObj = el.getAsJsonObject();
                String msgId = msgObj.has("id") ? msgObj.get("id").getAsString() : "";
                String content = msgObj.has("content") ? msgObj.get("content").getAsString() : "";
                if (!content.startsWith("[NOVARIS_LINKED]")) continue;

                int firstTick = content.indexOf('`');
                int lastTick = content.lastIndexOf('`');
                if (firstTick < 0 || lastTick <= firstTick) continue;

                String rawJson = content.substring(firstTick + 1, lastTick);
                JsonObject payload = JsonParser.parseString(rawJson).getAsJsonObject();

                String mcName = payload.has("mcName") ? payload.get("mcName").getAsString().trim() : "";
                String discordId = payload.has("discordId") ? payload.get("discordId").getAsString().trim() : "";
                long linkedAt = payload.has("linkedAt") && payload.get("linkedAt").isJsonPrimitive()
                        ? payload.get("linkedAt").getAsLong()
                        : System.currentTimeMillis();
                String uuidVal = payload.has("uuid") ? payload.get("uuid").getAsString() : "";

                if (mcName.isEmpty() || discordId.isEmpty()) continue;

                String mcKey = mcName.toLowerCase();
                byMinecraft.addProperty(mcKey, discordId);

                JsonObject dObj = new JsonObject();
                dObj.addProperty("mcName", mcName);
                dObj.addProperty("mcKey", mcKey);
                dObj.addProperty("uuid", uuidVal);
                dObj.addProperty("linkedAt", linkedAt);
                byDiscord.add(discordId, dObj);

                linksObj.add("byMinecraft", byMinecraft);
                linksObj.add("byDiscord", byDiscord);
                changed = true;

                Player onlinePlayer = Bukkit.getPlayerExact(mcName);
                if (onlinePlayer != null && onlinePlayer.isOnline()) {
                    deleteDiscordMessage(msgId);
                }
            }

            if (changed) {
                writeJsonObject(linksFile, linksObj);
            }
        } catch (Exception e) {
            getLogger().warning("Discord kanal esleme okuma hatasi: " + e.getMessage());
        }
    }

    private String generateNumericCode(JsonObject existing, int digits) {
        int max = (int) Math.pow(10, digits);
        int min = (int) Math.pow(10, digits - 1);
        for (int attempt = 0; attempt < 50; attempt++) {
            int num = min + RANDOM.nextInt(max - min);
            String candidate = String.valueOf(num);
            if (!existing.has(candidate)) {
                return candidate;
            }
        }
        return String.valueOf(min + RANDOM.nextInt(max - min));
    }

    private synchronized void pollCompletedLinks() {
        JsonObject linksObj = readJsonObject(linksFile, "{\"byDiscord\":{},\"byMinecraft\":{}}");
        syncCompletedLinksFromDiscordChannel(linksObj);

        if (!linksObj.has("byMinecraft") || !linksObj.get("byMinecraft").isJsonObject()) {
            return;
        }
        JsonObject byMinecraft = linksObj.getAsJsonObject("byMinecraft");
        JsonObject byDiscord = linksObj.has("byDiscord") && linksObj.get("byDiscord").isJsonObject()
                ? linksObj.getAsJsonObject("byDiscord")
                : new JsonObject();

        for (Map.Entry<String, JsonElement> entry : byMinecraft.entrySet()) {
            String mcKey = entry.getKey().toLowerCase();
            if (!entry.getValue().isJsonPrimitive()) continue;
            String discordId = entry.getValue().getAsString();

            String mcDisplayName = mcKey;
            long linkedAt = 0L;
            if (byDiscord.has(discordId) && byDiscord.get(discordId).isJsonObject()) {
                JsonObject dObj = byDiscord.getAsJsonObject(discordId);
                if (dObj.has("mcName")) mcDisplayName = dObj.get("mcName").getAsString();
                if (dObj.has("linkedAt")) linkedAt = dObj.get("linkedAt").getAsLong();
            }

            String uniqueMarker = discordId + ":" + linkedAt;
            if (uniqueMarker.equals(notifiedLinks.get(mcKey))) {
                continue;
            }

            Player onlinePlayer = Bukkit.getPlayerExact(mcDisplayName);
            if (onlinePlayer != null && onlinePlayer.isOnline()) {
                notifiedLinks.put(mcKey, uniqueMarker);
                String finalName = onlinePlayer.getName();
                Bukkit.getScheduler().runTask(this, () -> {
                    if (!onlinePlayer.isOnline()) return;
                    onlinePlayer.sendMessage(Component.text("Discord hesabin basariyla eslendi!", NamedTextColor.GREEN));
                    if (rewardCommands != null) {
                        for (String rawCmd : rewardCommands) {
                            if (rawCmd == null || rawCmd.isBlank()) continue;
                            String cmd = rawCmd
                                    .replace("%player%", finalName)
                                    .replace("%discord_id%", discordId)
                                    .trim();
                            if (cmd.startsWith("/")) cmd = cmd.substring(1);
                            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
                        }
                    }
                });
            }
        }
    }

    private JsonObject readJsonObject(File file, String fallback) {
        try {
            if (!file.exists()) {
                return JsonParser.parseString(fallback).getAsJsonObject();
            }
            Path path = file.toPath();
            String content = Files.readString(path, StandardCharsets.UTF_8).trim();
            if (content.isEmpty()) {
                return JsonParser.parseString(fallback).getAsJsonObject();
            }
            JsonElement el = JsonParser.parseString(content);
            return el.isJsonObject() ? el.getAsJsonObject() : JsonParser.parseString(fallback).getAsJsonObject();
        } catch (Exception e) {
            getLogger().warning("JSON okuma hatasi (" + file.getName() + "): " + e.getMessage());
            return JsonParser.parseString(fallback).getAsJsonObject();
        }
    }

    private void writeJsonObject(File file, JsonObject obj) {
        try {
            if (file.getParentFile() != null) {
                file.getParentFile().mkdirs();
            }
            Files.writeString(file.toPath(), GSON.toJson(obj), StandardCharsets.UTF_8);
        } catch (IOException e) {
            getLogger().warning("JSON yazma hatasi (" + file.getName() + "): " + e.getMessage());
        }
    }
}
