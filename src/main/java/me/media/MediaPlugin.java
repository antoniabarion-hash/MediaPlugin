package me.media;

import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.*;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.*;

/**
 * /media <nick> <dias|remover>
 * O ícone vem do resource pack (fonte media:icons, caractere U+E000).
 * Adventure/Scoreboard são chamados por reflexão pra funcionar em qualquer versão do Paper.
 */
public class MediaPlugin extends JavaPlugin implements Listener, TabExecutor {

    private static final String TEAM = "a_media";
    private static final String ICON_MM = "<font:media:icons>\uE000</font> ";

    private final Map<UUID, Long> expiry = new HashMap<>();
    private File dataFile;
    private Object mm, icon, colon;
    private Class<?> compClass, mmClass;

    // ---------- reflexão ----------
    private static Object call(Class<?> type, Object target, String name, Object... args) {
        try {
            for (Method m : type.getMethods()) {
                if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
                Class<?>[] p = m.getParameterTypes();
                boolean ok = true;
                for (int i = 0; i < p.length; i++) {
                    if (args[i] != null && !p[i].isInstance(args[i])) { ok = false; break; }
                }
                if (ok) return m.invoke(target, args);
            }
            throw new NoSuchMethodException(type.getName() + "#" + name);
        } catch (RuntimeException e) { throw e; }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    private Object mmParse(String s) { return call(mmClass, mm, "deserialize", s); }
    private Object append(Object a, Object b) { return call(compClass, a, "append", b); }

    // ---------- ciclo de vida ----------
    @Override
    public void onEnable() {
        try {
            compClass = Class.forName("net.kyori.adventure.text.Component");
            mmClass = Class.forName("net.kyori.adventure.text.minimessage.MiniMessage");
            mm = mmClass.getMethod("miniMessage").invoke(null);
            icon = mmParse(ICON_MM);
            colon = mmParse("<gray>: </gray>");
        } catch (Exception e) {
            throw new RuntimeException("Falha ao iniciar MediaPlugin", e);
        }
        dataFile = new File(getDataFolder(), "data.properties");
        load();
        Bukkit.getPluginManager().registerEvents(this, this);
        getCommand("media").setExecutor(this);
        getCommand("media").setTabCompleter(this);
        Bukkit.getScheduler().runTaskTimer(this, this::checkExpired, 600L, 600L);
        Bukkit.getScheduler().runTask(this, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) refresh(p);
        });
    }

    private void load() {
        if (!dataFile.exists()) return;
        Properties pr = new Properties();
        try (FileInputStream in = new FileInputStream(dataFile)) { pr.load(in); } catch (IOException e) { return; }
        for (String k : pr.stringPropertyNames()) {
            try { expiry.put(UUID.fromString(k), Long.parseLong(pr.getProperty(k))); } catch (Exception ignored) {}
        }
    }

    private void save() {
        Properties pr = new Properties();
        expiry.forEach((u, t) -> pr.setProperty(u.toString(), Long.toString(t)));
        try {
            getDataFolder().mkdirs();
            try (FileOutputStream out = new FileOutputStream(dataFile)) { pr.store(out, "MediaPlugin"); }
        } catch (IOException e) { e.printStackTrace(); }
    }

    private boolean isMedia(UUID id) {
        Long t = expiry.get(id);
        return t != null && t > System.currentTimeMillis();
    }

    // ---------- time (nome na cabeça + tab) ----------
    private Object team() throws Exception {
        Class<?> sbmClass = Class.forName("org.bukkit.scoreboard.ScoreboardManager");
        Class<?> sbClass = Class.forName("org.bukkit.scoreboard.Scoreboard");
        Class<?> teamClass = Class.forName("org.bukkit.scoreboard.Team");
        Object sbm = call(Bukkit.class, null, "getScoreboardManager");
        Object sb = call(sbmClass, sbm, "getMainScoreboard");
        Object t = call(sbClass, sb, "getTeam", TEAM);
        if (t == null) t = call(sbClass, sb, "registerNewTeam", TEAM);
        call(teamClass, t, "prefix", icon);
        return t;
    }

    private void refresh(Player p) {
        try {
            Class<?> teamClass = Class.forName("org.bukkit.scoreboard.Team");
            Object t = team();
            if (isMedia(p.getUniqueId())) {
                call(teamClass, t, "addEntry", p.getName());
            } else if ((Boolean) call(teamClass, t, "hasEntry", p.getName())) {
                call(teamClass, t, "removeEntry", p.getName());
            }
        } catch (Exception e) { e.printStackTrace(); }
    }

    private void checkExpired() {
        boolean changed = false;
        Iterator<Map.Entry<UUID, Long>> it = expiry.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Long> e = it.next();
            if (e.getValue() <= System.currentTimeMillis()) {
                it.remove(); changed = true;
                Player p = Bukkit.getPlayer(e.getKey());
                if (p != null) refresh(p);
            }
        }
        if (changed) save();
    }

    // ---------- eventos ----------
    @EventHandler
    public void onJoin(PlayerJoinEvent e) { refresh(e.getPlayer()); }

    @EventHandler
    public void onChat(AsyncChatEvent e) {
        if (!isMedia(e.getPlayer().getUniqueId())) return;
        try {
            Class<?> cr = Class.forName("io.papermc.paper.chat.ChatRenderer");
            Object renderer = Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{cr},
                (InvocationHandler) (proxy, m, a) -> {
                    if (m.getName().equals("render") && a != null && a.length == 4) {
                        Object out = append(icon, a[1]);   // nome
                        out = append(out, colon);          // ": "
                        return append(out, a[2]);          // mensagem
                    }
                    if (m.isDefault()) return InvocationHandler.invokeDefault(proxy, m, a);
                    switch (m.getName()) {
                        case "hashCode": return System.identityHashCode(proxy);
                        case "equals": return proxy == a[0];
                        case "toString": return "MediaRenderer";
                        default: return null;
                    }
                });
            call(e.getClass(), e, "renderer", renderer);
        } catch (Exception ex) { ex.printStackTrace(); }
    }

    // ---------- comando ----------
    @Override
    public boolean onCommand(CommandSender s, Command c, String l, String[] a) {
        if (a.length < 2) { s.sendMessage("§cUso: /media <nick> <dias|remover>"); return true; }
        @SuppressWarnings("deprecation")
        OfflinePlayer op = Bukkit.getOfflinePlayer(a[0]);
        UUID id = op.getUniqueId();

        if (a[1].equalsIgnoreCase("remover")) {
            expiry.remove(id); save();
            if (op.getPlayer() != null) refresh(op.getPlayer());
            s.sendMessage("§eMEDIA removido de " + a[0]);
            return true;
        }
        int days;
        try { days = Integer.parseInt(a[1]); if (days <= 0) throw new NumberFormatException(); }
        catch (NumberFormatException ex) { s.sendMessage("§cDias inválido."); return true; }

        long base = Math.max(System.currentTimeMillis(), expiry.getOrDefault(id, 0L));
        expiry.put(id, base + days * 86_400_000L);
        save();
        if (op.getPlayer() != null) {
            refresh(op.getPlayer());
            op.getPlayer().sendMessage("§dVocê recebeu MEDIA por " + days + " dias!");
        }
        s.sendMessage("§a" + a[0] + " agora é MEDIA por mais " + days + " dias.");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        if (a.length == 2) return Arrays.asList("7", "15", "25", "30", "remover");
        return Collections.emptyList();
    }
}
