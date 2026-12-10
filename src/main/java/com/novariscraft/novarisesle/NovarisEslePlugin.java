package com.novariscraft.novarisesle;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Iterator;
import java.util.Map;

public final class NovarisEslePlugin extends JavaPlugin {

    private static final long CODE_TTL_MS = 10L * 60L * 1000L;
    private static final String PREFIX = ChatColor.AQUA + "" + ChatColor.BOLD + "NOVARIS CRAFT "
            + ChatColor.DARK_GRAY + "» " + ChatColor.GRAY;

    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private final SecureRandom random = new SecureRandom();
    private File codesFile;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        String customPath = getConfig().getString("codes-file", "").trim();
        if (!customPath.isEmpty()) {
            this.codesFile = new File(customPath);
        } else {
            this.codesFile = new File(getDataFolder(), "mc_codes.json");
        }
        if (this.codesFile.getParentFile() != null) {
            this.codesFile.getParentFile().mkdirs();
        }
        ensureJsonFile();
        getLogger().info("NovarisEsle aktif. Kod dosyasi: " + this.codesFile.getAbsolutePath());
    }

    private void ensureJsonFile() {
        if (!codesFile.exists()) {
            writeCodes(new JsonObject());
        }
    }

    private synchronized JsonObject readCodes() {
        ensureJsonFile();
        try (Reader reader = new FileReader(codesFile, StandardCharsets.UTF_8)) {
            JsonObject obj = JsonParser.parseReader(reader).getAsJsonObject();
            cleanExpired(obj);
            return obj;
        } catch (Exception e) {
            getLogger().warning("mc_codes.json okunamadi: " + e.getMessage());
            return new JsonObject();
        }
    }

    private synchronized void writeCodes(JsonObject obj) {
        try (Writer writer = new FileWriter(codesFile, StandardCharsets.UTF_8)) {
            gson.toJson(obj, writer);
        } catch (Exception e) {
            getLogger().warning("mc_codes.json yazilamadi: " + e.getMessage());
        }
    }

    private void cleanExpired(JsonObject root) {
        long now = System.currentTimeMillis();
        Iterator> it = root.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, JsonElement> entry = it.next();
            if (entry.getValue().isJsonObject()) {
                JsonObject item = entry.getValue().getAsJsonObject();
                long exp = item.has("expiresAt") ? item.get("expiresAt").getAsLong() : 0L;
                if (exp > 0 && now > exp) {
                    it.remove();
                }
            }
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equalsIgnoreCase("eşle")) {
            return false;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage(ChatColor.RED + "Bu komut sadece oyuncular icindir.");
            return true;
        }

        JsonObject root = readCodes();
        String code;
        do {
            code = String.format("%06d", random.nextInt(1_000_000));
        } while (root.has(code));

        long expiresAt = System.currentTimeMillis() + CODE_TTL_MS;
        JsonObject entry = new JsonObject();
        entry.addProperty("mcName", player.getName());
        entry.addProperty("uuid", player.getUniqueId().toString());
        entry.addProperty("expiresAt", expiresAt);
        root.add(code, entry);
        writeCodes(root);

        player.sendMessage(PREFIX + "6 haneli eşleme kodun: " + ChatColor.YELLOW + ChatColor.BOLD + code);
        player.sendMessage(PREFIX + "Discord'daki " + ChatColor.AQUA + "Hesabı Eşle "
                + ChatColor.GRAY + "butonuna basıp bu kodu gir. " + ChatColor.RED + "(10 dakika geçerli)");
        return true;
    }
}
