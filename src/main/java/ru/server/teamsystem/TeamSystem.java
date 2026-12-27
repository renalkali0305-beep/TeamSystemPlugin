package ru.server.teamsystem;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.java.JavaPlugin;

import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Projectile;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerJoinEvent;

import java.util.*;
import java.util.stream.Collectors;

public final class TeamSystem extends JavaPlugin implements CommandExecutor, TabCompleter, Listener {
    private static final int MAX_MEMBERS = 5;
    // Очки клана
    private static final int PLAYER_KILL_POINTS = 15;
    private static final int ADVANCEMENT_POINTS = 5;
    private static final Map<EntityType, Integer> MOB_POINTS = Map.ofEntries(
            Map.entry(EntityType.ZOMBIE, 1), Map.entry(EntityType.SKELETON, 1),
            Map.entry(EntityType.SPIDER, 1), Map.entry(EntityType.CREEPER, 2),
            Map.entry(EntityType.ENDERMAN, 3), Map.entry(EntityType.WITCH, 3),
            Map.entry(EntityType.BLAZE, 3), Map.entry(EntityType.WITHER_SKELETON, 4),
            Map.entry(EntityType.PIGLIN_BRUTE, 6), Map.entry(EntityType.EVOKER, 8),
            Map.entry(EntityType.RAVAGER, 10), Map.entry(EntityType.ELDER_GUARDIAN, 25),
            Map.entry(EntityType.WARDEN, 60), Map.entry(EntityType.WITHER, 75),
            Map.entry(EntityType.ENDER_DRAGON, 100));
    // защита от накрутки: за одного и того же игрока очки раз в 10 минут
    private final Map<String, Long> recentKills = new HashMap<>();
    private boolean pointsChanged = false;
    private final Map<String, Team> teams = new HashMap<>();
    private final Map<UUID, String> playerTeams = new HashMap<>();
    private final Map<UUID, String> pendingInvites = new HashMap<>();

    @Override public void onEnable() {
        loadTeams();
        Objects.requireNonNull(getCommand("team")).setExecutor(this);
        Objects.requireNonNull(getCommand("team")).setTabCompleter(this);
        Objects.requireNonNull(getCommand("delete")).setExecutor(this);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, () -> { if (pointsChanged) saveTeams(); }, 600L, 600L);
        Bukkit.getOnlinePlayers().forEach(pl -> refreshTab(pl.getUniqueId()));
        getLogger().info("TeamSystem enabled.");
    }

    @Override public void onDisable() { saveTeams(); }

    private String color(String s) { return ChatColor.translateAlternateColorCodes('&', s); }
    private void msg(CommandSender s, String text) { s.sendMessage(color("&8[&aTeam&8] &f" + text)); }
    private Team teamOf(UUID id) { String key = playerTeams.get(id); return key == null ? null : teams.get(key); }
    private boolean isOwner(Team t, UUID id) { return t != null && t.owner.equals(id); }
    private String key(String name) { return name.toLowerCase(Locale.ROOT); }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) { sender.sendMessage("This command is for players."); return true; }
        if (command.getName().equalsIgnoreCase("delete")) { deleteTeam(p); return true; }
        if (args.length == 0) { help(p); return true; }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "create" -> create(p, args);
            case "invite" -> invite(p, args);
            case "accept" -> accept(p);
            case "kick" -> kick(p, args);
            case "leave" -> leave(p);
            case "delete" -> {
                if (args.length > 1 && p.hasPermission("teamsystem.admin")) {
                    Team other = teams.get(key(String.join(" ", Arrays.copyOfRange(args, 1, args.length))));
                    if (other == null) msg(p, "&cТакой тимы нет."); else removeTeam(p, other);
                } else deleteTeam(p);
            }
            case "chat" -> teamChat(p, args);
            case "info" -> showInfo(p);
            case "list" -> showList(p, 0);
            case "top" -> showTop(p);
            case "pvp" -> togglePvp(p);
            default -> help(p);
        }
        return true;
    }

    private void help(Player p) {
        msg(p, "&e/team create <название> &7— создать тиму");
        msg(p, "&e/team invite <игрок> &7— пригласить");
        msg(p, "&e/team accept &7— принять приглашение");
        msg(p, "&e/team kick <игрок> &7— исключить участника");
        msg(p, "&e/team leave &7— покинуть тиму");
        msg(p, "&e/team delete &7или &e/delete &7— удалить тиму");
        msg(p, "&e/team chat <сообщение> &7— чат тимы");
        msg(p, "&e/team info &7— меню участников");
        msg(p, "&e/team list &7— все команды");
        msg(p, "&e/team top &7— топ команд");
        msg(p, "&e/team pvp &7— пвп между тимейтами");
    }

    private void create(Player p, String[] a) {
        if (a.length < 2) { msg(p, "&cИспользование: /team create <название>"); return; }
        if (teamOf(p.getUniqueId()) != null) { msg(p, "&cТы уже состоишь в тиме."); return; }
        String name = String.join(" ", Arrays.copyOfRange(a, 1, a.length)).trim();
        if (name.length() < 2 || name.length() > 10) { msg(p, "&cНазвание должно быть от 2 до 10 символов."); return; }
        if (!name.matches("[\\p{L}\\p{N}_ -]+")) { msg(p, "&cВ названии можно только буквы, цифры, пробел, _ и -."); return; }
        String k = key(name);
        if (teams.containsKey(k)) { msg(p, "&cТима с таким названием уже существует."); return; }
        Team t = new Team(name, p.getUniqueId(), p.getName());
        teams.put(k, t); playerTeams.put(p.getUniqueId(), k);
        saveTeams(); refreshTab(p.getUniqueId()); msg(p, "&aТима &f" + name + " &aсоздана!"); 
    }

    private void invite(Player p, String[] a) {
        Team t = teamOf(p.getUniqueId());
        if (t == null) { msg(p, "&cТы не состоишь в тиме."); return; }
        if (!isOwner(t, p.getUniqueId())) { msg(p, "&cПриглашать может только создатель тимы."); return; }
        if (t.members.size() >= MAX_MEMBERS) { msg(p, "&cВ тиме уже максимум 5 игроков."); return; }
        if (a.length < 2) { msg(p, "&cИспользование: /team invite <игрок>"); return; }
        Player target = Bukkit.getPlayerExact(a[1]);
        if (target == null) { msg(p, "&cИгрок должен быть онлайн."); return; }
        if (teamOf(target.getUniqueId()) != null) { msg(p, "&cЭтот игрок уже состоит в тиме."); return; }
        pendingInvites.put(target.getUniqueId(), key(t.name));
        msg(p, "&aПриглашение отправлено игроку &f" + target.getName());
        msg(target, "&aТебя пригласили в тиму &f" + t.name + "&a. Напиши &e/team accept&a, чтобы вступить.");
    }

    private void accept(Player p) {
        String k = pendingInvites.get(p.getUniqueId());
        if (k == null || !teams.containsKey(k)) { msg(p, "&cУ тебя нет приглашений."); return; }
        if (teamOf(p.getUniqueId()) != null) { msg(p, "&cТы уже в тиме."); return; }
        Team t = teams.get(k);
        if (t.members.size() >= MAX_MEMBERS) { pendingInvites.remove(p.getUniqueId()); msg(p, "&cВ тиме уже нет мест."); return; }
        t.members.put(p.getUniqueId(), p.getName()); playerTeams.put(p.getUniqueId(), k);
        pendingInvites.remove(p.getUniqueId()); saveTeams(); refreshTab(p.getUniqueId());
        broadcast(t, "&aИгрок &f" + p.getName() + " &aвступил в тиму.");
    }

    private void kick(Player p, String[] a) {
        Team t = teamOf(p.getUniqueId());
        if (t == null) { msg(p, "&cТы не состоишь в тиме."); return; }
        if (!isOwner(t, p.getUniqueId())) { msg(p, "&cИсключать может только создатель тимы."); return; }
        if (a.length < 2) { msg(p, "&cИспользование: /team kick <игрок>"); return; }
        UUID targetId = t.members.entrySet().stream().filter(e -> e.getValue().equalsIgnoreCase(a[1])).map(Map.Entry::getKey).findFirst().orElse(null);
        if (targetId == null || targetId.equals(t.owner)) { msg(p, "&cИгрок не найден или это владелец."); return; }
        String targetName = t.members.remove(targetId); playerTeams.remove(targetId); saveTeams(); refreshTab(targetId);
        Player target = Bukkit.getPlayer(targetId); if (target != null) msg(target, "&cТебя исключили из тимы &f" + t.name);
        broadcast(t, "&eИгрок &f" + targetName + " &eисключён из тимы.");
    }

    private void leave(Player p) {
        Team t = teamOf(p.getUniqueId());
        if (t == null) { msg(p, "&cТы не состоишь в тиме."); return; }
        if (isOwner(t, p.getUniqueId())) { msg(p, "&cСоздатель не может покинуть тиму. Используй /team delete."); return; }
        t.members.remove(p.getUniqueId()); playerTeams.remove(p.getUniqueId()); saveTeams(); refreshTab(p.getUniqueId());
        broadcast(t, "&eИгрок &f" + p.getName() + " &eпокинул тиму."); msg(p, "&aТы покинул тиму.");
    }

    private void deleteTeam(Player p) {
        Team t = teamOf(p.getUniqueId());
        if (t == null) { msg(p, "&cТы не состоишь в тиме."); return; }
        if (!isOwner(t, p.getUniqueId())) { msg(p, "&cУдалить тиму может только создатель."); return; }
        removeTeam(p, t);
    }

    private void removeTeam(Player p, Team t) {
        for (UUID id : t.members.keySet()) {
            playerTeams.remove(id); refreshTab(id); Player online = Bukkit.getPlayer(id);
            if (online != null) msg(online, "&cТима &f" + t.name + " &cудалена.");
        }
        teams.remove(key(t.name)); pendingInvites.values().removeIf(v -> v.equals(key(t.name)));
        saveTeams(); msg(p, "&aТима удалена.");
    }

    private void teamChat(Player p, String[] a) {
        Team t = teamOf(p.getUniqueId());
        if (t == null) { msg(p, "&cТы не состоишь в тиме."); return; }
        if (a.length < 2) { msg(p, "&cИспользование: /team chat <сообщение>"); return; }
        broadcast(t, "&8[&bЧат&8] &f" + p.getName() + "&7: &f" + String.join(" ", Arrays.copyOfRange(a, 1, a.length)));
    }

    private void broadcast(Team t, String text) {
        for (UUID id : t.members.keySet()) { Player pl = Bukkit.getPlayer(id); if (pl != null) msg(pl, text); }
    }

    private void showInfo(Player p) {
        Team t = teamOf(p.getUniqueId());
        if (t == null) { msg(p, "&cТы не состоишь в тиме."); return; }
        Inventory inv = Bukkit.createInventory(new Menu(), 27, color("&8Тима: &a" + t.name));
        ItemStack pane = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta pm = pane.getItemMeta(); pm.setDisplayName(" "); pane.setItemMeta(pm);
        for (int i=0;i<27;i++) inv.setItem(i, pane);
        ItemStack info = new ItemStack(Material.BOOK);
        ItemMeta im = info.getItemMeta(); im.setDisplayName(color("&a" + t.name));
        im.setLore(List.of(color("&7Участников: &f" + t.members.size() + "&7/&f" + MAX_MEMBERS),
                color("&7Создатель: &f" + t.ownerName), color("&7Состав команды")));
        info.setItemMeta(im); inv.setItem(4, info);
        int[] slots = {10,11,12,13,14};
        int i=0;
        for (Map.Entry<UUID,String> member : t.members.entrySet()) {
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta sm = (SkullMeta) head.getItemMeta();
            OfflinePlayer op = Bukkit.getOfflinePlayer(member.getKey());
            sm.setOwningPlayer(op); sm.setDisplayName(color((member.getKey().equals(t.owner) ? "&6★ &f" : "&b") + member.getValue()));
            sm.setLore(List.of(color(member.getKey().equals(t.owner) ? "&6Создатель тимы" : "&7Участник")));
            head.setItemMeta(sm); inv.setItem(slots[i++], head);
        }
        p.openInventory(inv);
    }

    @EventHandler public void onInventoryClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        e.setCancelled(true);
        if (menu.page < 0 || !(e.getWhoClicked() instanceof Player p)) return;
        ItemStack clicked = e.getCurrentItem();
        if (clicked == null || clicked.getType() != Material.ARROW) return;
        int page = e.getRawSlot() == 45 ? menu.page - 1 : menu.page + 1;
        getServer().getScheduler().runTask(this, () -> showList(p, page));
    }
    @EventHandler public void onInventoryDrag(org.bukkit.event.inventory.InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }
    private static final class Menu implements org.bukkit.inventory.InventoryHolder {
        final int page; // номер страницы списка, -1 для остальных меню
        Menu() { this(-1); }
        Menu(int page) { this.page = page; }
        @Override public Inventory getInventory() { return null; }
    }
    @EventHandler public void onQuit(PlayerQuitEvent e) { pendingInvites.remove(e.getPlayer().getUniqueId()); }

    private void refreshTab(UUID id) {
        Player pl = Bukkit.getPlayer(id);
        if (pl == null) return;
        Team t = teamOf(id);
        pl.setPlayerListName(t == null ? null : pl.getName() + color(" &7[&a" + t.name + "&7]"));
    }

    @EventHandler public void onJoin(PlayerJoinEvent e) { refreshTab(e.getPlayer().getUniqueId()); }

    private void togglePvp(Player p) {
        Team t = teamOf(p.getUniqueId());
        if (t == null) { msg(p, "&cТы не состоишь в тиме."); return; }
        if (!isOwner(t, p.getUniqueId())) { msg(p, "&cПвп переключает только создатель тимы."); return; }
        t.pvp = !t.pvp;
        saveTeams();
        broadcast(t, t.pvp ? "&cПвп между тимейтами включено." : "&aПвп между тимейтами выключено.");
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) return;
        Entity damager = e.getDamager();
        if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Player shooter) damager = shooter;
        if (!(damager instanceof Player attacker) || attacker.equals(victim)) return;
        Team t = teamOf(attacker.getUniqueId());
        if (t != null && !t.pvp && t == teamOf(victim.getUniqueId())) e.setCancelled(true);
    }

    private void addPoints(Player p, int points) {
        Team t = teamOf(p.getUniqueId());
        if (t == null || points <= 0) return;
        t.points += points;
        pointsChanged = true;
    }

    @EventHandler public void onDeath(EntityDeathEvent e) {
        Player killer = e.getEntity().getKiller();
        if (killer == null || killer.equals(e.getEntity())) return;
        if (e.getEntity() instanceof Player victim) {
            Team t = teamOf(killer.getUniqueId());
            if (t == null || t == teamOf(victim.getUniqueId())) return;
            String pair = killer.getUniqueId() + ":" + victim.getUniqueId();
            long now = System.currentTimeMillis();
            if (now - recentKills.getOrDefault(pair, 0L) < 600_000L) return;
            recentKills.put(pair, now);
            addPoints(killer, PLAYER_KILL_POINTS);
        } else {
            addPoints(killer, MOB_POINTS.getOrDefault(e.getEntityType(), 0));
        }
    }

    @EventHandler public void onAdvancement(PlayerAdvancementDoneEvent e) {
        // рецепты и скрытые технические достижения не считаются
        if (e.getAdvancement().getDisplay() == null) return;
        addPoints(e.getPlayer(), ADVANCEMENT_POINTS);
    }

    private ItemStack icon(Material material, String name, String... lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(color(name));
        meta.setLore(Arrays.stream(lore).map(this::color).collect(Collectors.toList()));
        item.setItemMeta(meta);
        return item;
    }

    private List<Team> ranking() {
        List<Team> list = new ArrayList<>(teams.values());
        list.sort(Comparator.comparingInt((Team t) -> t.points).reversed().thenComparing(t -> t.name));
        return list;
    }

    private void showList(Player p, int page) {
        List<Team> list = ranking();
        Inventory inv = Bukkit.createInventory(new Menu(page), 54, color("&8Все команды"));
        for (int i = 0; i < 45 && page * 45 + i < list.size(); i++) {
            Team t = list.get(page * 45 + i);
            inv.setItem(i, icon(Material.SHIELD, "&a" + t.name, "&7Создатель: &f" + t.ownerName,
                    "&7Участников: &f" + t.members.size() + "/" + MAX_MEMBERS, "&7Очки: &e" + t.points));
        }
        if (page > 0) inv.setItem(45, icon(Material.ARROW, "&eНазад"));
        if ((page + 1) * 45 < list.size()) inv.setItem(53, icon(Material.ARROW, "&eДальше"));
        p.openInventory(inv);
    }

    private void showTop(Player p) {
        List<Team> list = ranking();
        Inventory inv = Bukkit.createInventory(new Menu(), 27, color("&8Топ команд"));
        int[] slots = {13, 12, 14};
        Material[] blocks = {Material.GOLD_BLOCK, Material.IRON_BLOCK, Material.COPPER_BLOCK};
        for (int i = 0; i < 3; i++) {
            if (i < list.size()) {
                inv.setItem(slots[i], icon(blocks[i], "&6" + (i + 1) + " место: &a" + list.get(i).name, "&7Очки: &e" + list.get(i).points));
            } else {
                inv.setItem(slots[i], icon(blocks[i], "&6" + (i + 1) + " место", "&7Пока свободно"));
            }
        }
        Team own = teamOf(p.getUniqueId());
        inv.setItem(18, own == null ? icon(Material.BARRIER, "&cУ тебя нет команды")
                : icon(Material.SHIELD, "&aТвоя команда: &f" + own.name,
                "&7Место: &f" + (list.indexOf(own) + 1), "&7Очки: &e" + own.points));
        p.openInventory(inv);
    }

    private void loadTeams() {
        var section = getConfig().getConfigurationSection("teams");
        if (section == null) return;
        for (String k : section.getKeys(false)) {
            String name = getConfig().getString("teams."+k+".name", k);
            UUID owner;
            try { owner = UUID.fromString(getConfig().getString("teams."+k+".owner")); } catch (Exception ex) { continue; }
            String ownerName = getConfig().getString("teams."+k+".owner-name", "Owner");
            Team t = new Team(name, owner, ownerName);
            t.points = getConfig().getInt("teams."+k+".points", 0);
            t.pvp = getConfig().getBoolean("teams."+k+".pvp", false);
            for (String entry : getConfig().getStringList("teams."+k+".members")) {
                String[] parts = entry.split("\\|", 2);
                if (parts.length != 2) continue;
                try { UUID id = UUID.fromString(parts[0]); t.members.put(id, parts[1]); playerTeams.put(id, k); } catch (Exception ignored) {}
            }
            if (!t.members.containsKey(owner)) t.members.put(owner, ownerName);
            teams.put(k, t);
        }
    }

    private void saveTeams() {
        getConfig().set("teams", null);
        for (Team t : teams.values()) {
            String k = key(t.name);
            getConfig().set("teams."+k+".name", t.name);
            getConfig().set("teams."+k+".points", t.points);
            getConfig().set("teams."+k+".pvp", t.pvp);
            getConfig().set("teams."+k+".owner", t.owner.toString());
            getConfig().set("teams."+k+".owner-name", t.ownerName);
            getConfig().set("teams."+k+".members", t.members.entrySet().stream().map(e -> e.getKey()+"|"+e.getValue()).collect(Collectors.toList()));
        }
        saveConfig();
        pointsChanged = false;
    }

    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (command.getName().equalsIgnoreCase("delete")) return List.of();
        if (args.length == 1) return Arrays.asList("create","invite","accept","kick","leave","delete","chat","info","list","top","pvp").stream()
                .filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT))).collect(Collectors.toList());
        if (args.length == 2 && args[0].equalsIgnoreCase("kick") && sender instanceof Player p) {
            Team t = teamOf(p.getUniqueId());
            if (t == null) return List.of();
            return t.members.values().stream().filter(n -> n.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))).collect(Collectors.toList());
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("invite") || args[0].equalsIgnoreCase("kick")))
            return Bukkit.getOnlinePlayers().stream().map(Player::getName).filter(n -> n.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))).collect(Collectors.toList());
        return List.of();
    }

    private static final class Team {
        final String name; final UUID owner; final String ownerName;
        int points; boolean pvp;
        final LinkedHashMap<UUID,String> members = new LinkedHashMap<>();
        Team(String name, UUID owner, String ownerName) {
            this.name=name; this.owner=owner; this.ownerName=ownerName; members.put(owner, ownerName);
        }
    }
}
