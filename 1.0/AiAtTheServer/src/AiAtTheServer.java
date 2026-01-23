import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.logging.Level;

public class AiAtTheServer extends JavaPlugin implements Listener, CommandExecutor {

    private final Set<UUID> aiEnabledPlayers = new HashSet<>();
    private boolean globalAiEnabled = true;
    private FileConfiguration messagesConfig;
    private File messagesFile;

    @Override
    public void onEnable() {
        // 1. Load Config
        saveDefaultConfig();
        
        // 2. Load Messages
        loadMessages();

        // 3. Register Commands & Events
        getCommand("ai").setExecutor(this);
        getCommand("aia").setExecutor(this);
        getServer().getPluginManager().registerEvents(this, this);

        getLogger().info("AiAtTheServer has been enabled!");
    }

    @Override
    public void onDisable() {
        getLogger().info("AiAtTheServer has been disabled.");
    }

    // --- Message Loading Logic ---
    private void loadMessages() {
        String lang = getConfig().getString("language", "en");
        File messagesDir = new File(getDataFolder(), "messages");
        if (!messagesDir.exists()) {
            messagesDir.mkdirs();
            // Create default files if they don't exist
            saveResourceToFolder("messages/en.yml", messagesDir);
            saveResourceToFolder("messages/ua.yml", messagesDir);
            saveResourceToFolder("messages/de.yml", messagesDir);
        }

        messagesFile = new File(messagesDir, lang + ".yml");
        if (!messagesFile.exists()) {
            getLogger().warning("Language file " + lang + ".yml not found! Fallback to en.yml");
            messagesFile = new File(messagesDir, "en.yml");
        }
        messagesConfig = YamlConfiguration.loadConfiguration(messagesFile);
    }

    private void saveResourceToFolder(String resourcePath, File outDir) {
        File outFile = new File(getDataFolder(), resourcePath);
        if (!outFile.exists()) {
            saveResource(resourcePath, false);
        }
    }

    private String getMsg(String key) {
        if (messagesConfig == null) return key;
        String msg = messagesConfig.getString(key);
        return msg == null ? key : ChatColor.translateAlternateColorCodes('&', msg);
    }

    // --- Commands ---
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("ai")) {
            if (!(sender instanceof Player)) {
                sender.sendMessage("Only players can use this command.");
                return true;
            }
            Player player = (Player) sender;

            if (args.length > 0) {
                if (args[0].equalsIgnoreCase("on")) {
                    if (!globalAiEnabled) {
                        player.sendMessage(getMsg("admin_disabled_global"));
                        return true;
                    }
                    aiEnabledPlayers.add(player.getUniqueId());
                    player.sendMessage(getMsg("ai_enabled"));
                    return true;
                } else if (args[0].equalsIgnoreCase("off")) {
                    aiEnabledPlayers.remove(player.getUniqueId());
                    player.sendMessage(getMsg("ai_disabled"));
                    return true;
                }
            }
            return false;
        }

        if (command.getName().equalsIgnoreCase("aia")) {
            if (!sender.hasPermission("ai.admin")) {
                sender.sendMessage(getMsg("no_permission"));
                return true;
            }
            if (args.length > 0) {
                if (args[0].equalsIgnoreCase("disable")) {
                    globalAiEnabled = false;
                    aiEnabledPlayers.clear(); // Force disable for everyone
                    Bukkit.broadcastMessage(getMsg("admin_global_off"));
                    return true;
                } else if (args[0].equalsIgnoreCase("allow")) {
                    globalAiEnabled = true;
                    Bukkit.broadcastMessage(getMsg("admin_global_on"));
                    return true;
                }
            }
        }
        return false;
    }

    // --- Event Listeners ---

    @EventHandler
    public void onChat(AsyncPlayerChatEvent event) {
        Player player = event.getPlayer();
        
        // If AI mode is enabled for this player
        if (aiEnabledPlayers.contains(player.getUniqueId())) {
            event.setCancelled(true); // Hide chat from others
            
            String userMessage = event.getMessage();
            player.sendMessage(ChatColor.GREEN + "[You -> AI]: " + ChatColor.WHITE + userMessage);

            // Send to AI Asynchronously
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
                String response = getAiResponse(userMessage);
                // Send back to player on main thread (though sendMessage is thread safe, it's good practice)
                player.sendMessage(ChatColor.AQUA + "[AI]: " + ChatColor.WHITE + response);
            });
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (!getConfig().getBoolean("auto-enable-single-player")) return;
        if (!globalAiEnabled) return;

        int onlineCount = Bukkit.getOnlinePlayers().size();

        // Scenario: Someone joined, making the count 2. Disable AI for the existing player.
        if (onlineCount == 2) {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (!p.getUniqueId().equals(event.getPlayer().getUniqueId())) {
                    if (aiEnabledPlayers.contains(p.getUniqueId())) {
                        aiEnabledPlayers.remove(p.getUniqueId());
                        p.sendMessage(getMsg("auto_disabled_multiplayer"));
                    }
                }
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        aiEnabledPlayers.remove(event.getPlayer().getUniqueId());

        if (!getConfig().getBoolean("auto-enable-single-player")) return;
        if (!globalAiEnabled) return;

        // Wait a tick to ensure the player list is updated, or calculate manually
        // Logic: If count drops to 1
        int remainingPlayers = Bukkit.getOnlinePlayers().size() - 1;
        
        if (remainingPlayers == 1) {
            Player lastPlayer = null;
            for(Player p : Bukkit.getOnlinePlayers()) {
                if(!p.getUniqueId().equals(event.getPlayer().getUniqueId())) {
                    lastPlayer = p;
                    break;
                }
            }
            
            if (lastPlayer != null) {
                aiEnabledPlayers.add(lastPlayer.getUniqueId());
                lastPlayer.sendMessage(getMsg("auto_enabled_singleplayer"));
            }
        }
    }

    // --- Pollinations.AI Connection ---
    private String getAiResponse(String userText) {
        try {
            String systemPrompt = getConfig().getString("ai-system-prompt", "You are a helpful Minecraft assistant.");
            String combinedPrompt = systemPrompt + "\nUser says: " + userText;
            
            // Pollinations works well with GET request to text.pollinations.ai/PROMPT
            String encodedPrompt = URLEncoder.encode(combinedPrompt, StandardCharsets.UTF_8.toString());
            String urlString = "https://text.pollinations.ai/" + encodedPrompt;
            
            URL url = new URL(urlString);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);

            int responseCode = conn.getResponseCode();
            if (responseCode == 200) {
                BufferedReader in = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                StringBuilder response = new StringBuilder();
                String inputLine;
                while ((inputLine = in.readLine()) != null) {
                    response.append(inputLine);
                }
                in.close();
                return response.toString();
            } else {
                return "Error connecting to AI (Code: " + responseCode + ")";
            }

        } catch (Exception e) {
            getLogger().log(Level.SEVERE, "AI Error", e);
            return "Error: " + e.getMessage();
        }
    }
}