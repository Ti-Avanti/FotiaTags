package gg.fotia.tags;

import gg.fotia.tags.command.TagCommand;
import gg.fotia.tags.core.ConfigManager;
import gg.fotia.tags.core.MessageManager;
import gg.fotia.tags.display.PlayerDisplayManager;
import gg.fotia.tags.gui.CustomTagManager;
import gg.fotia.tags.gui.MenuManager;
import gg.fotia.tags.gui.PlayerTagAdminManager;
import gg.fotia.tags.gui.TagEditorManager;
import gg.fotia.tags.gradient.GradientManager;
import gg.fotia.tags.gradient.gui.GradientMenuManager;
import gg.fotia.tags.hook.PaymentManager;
import gg.fotia.tags.hook.PlaceholderAPIHook;
import gg.fotia.tags.hook.placeholders.TargetTagService;
import gg.fotia.tags.particle.ParticleManager;
import gg.fotia.tags.storage.DatabaseManager;
import gg.fotia.tags.storage.MySQLManager;
import gg.fotia.tags.storage.SQLiteManager;
import gg.fotia.tags.tag.TagManager;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

public class FotiaTags extends JavaPlugin {

    private static FotiaTags instance;
    private AutoCloseable levelRewards;
    private TargetTagService targetTagService;
    private ConfigManager configManager;
    private MessageManager messageManager;
    private DatabaseManager databaseManager;
    private TagManager tagManager;
    private GradientManager gradientManager;
    private GradientMenuManager gradientMenuManager;
    private PlayerDisplayManager playerDisplayManager;
    private PaymentManager paymentManager;
    private CustomTagManager customTagManager;
    private ParticleManager particleManager;
    private MenuManager menuManager;
    private TagEditorManager tagEditorManager;
    private PlayerTagAdminManager playerTagAdminManager;
    private gg.fotia.tags.gui.TagMenuBridge futureMenus = gg.fotia.tags.gui.TagMenuBridge.NONE;

    @Override
    public void onEnable() {
        instance = this;

        // 初始化配置管理器
        this.configManager = new ConfigManager(this);
        this.configManager.loadConfigs();

        // 初始化消息管理器
        this.messageManager = new MessageManager(this);

        // 初始化数据库
        initDatabase();

        // 初始化称号管理器
        this.tagManager = new TagManager(this);
        this.particleManager = new ParticleManager(this);
        this.particleManager.reload();
        this.tagManager.loadTags();

        // 初始化动态渐变效果管理器
        this.gradientManager = new GradientManager(this);

        // 初始化玩家显示管理器
        this.playerDisplayManager = new PlayerDisplayManager(this);

        // 初始化支付与自定义称号管理器
        this.paymentManager = new PaymentManager(this);
        this.customTagManager = new CustomTagManager(this);
        this.gradientMenuManager = new GradientMenuManager(this);

        // 初始化菜单管理器
        this.menuManager = new MenuManager(this);
        this.menuManager.loadMenus();

        // 初始化称号编辑器
        this.tagEditorManager = new TagEditorManager(this);
        this.playerTagAdminManager = new PlayerTagAdminManager(this);
        loadFutureMenus();

        // 注册命令
        TagCommand tagCommand = new TagCommand(this);
        getCommand("fotiatags").setExecutor(tagCommand);
        getCommand("fotiatags").setTabCompleter(tagCommand);

        // 注册PlaceholderAPI扩展
        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            targetTagService = new TargetTagService(this);
            if (new PlaceholderAPIHook(this).register()) getLogger().info("PlaceholderAPI hook registered!");
        }

        if (Bukkit.getPluginManager().isPluginEnabled("BasicTool")) {
            levelRewards = gg.fotia.tags.hook.LevelRewards.register(this);
            gg.fotia.tags.hook.ProfileTitleMenu.register(this);
        }
        getLogger().info("FotiaTags has been enabled!");
    }

    @Override
    public void onDisable() {
        if (paymentManager != null) paymentManager.shutdown();
        if (targetTagService != null) targetTagService.close();
        if (levelRewards != null) try { levelRewards.close(); } catch (Exception error) { getLogger().warning(error.getClass().getSimpleName()); }
        futureMenus.close();
        if (gradientManager != null) {
            gradientManager.shutdown();
        }

        if (particleManager != null) {
            particleManager.shutdown();
        }

        if (playerDisplayManager != null) {
            playerDisplayManager.shutdown();
        }

        // 保存所有玩家数据
        if (tagManager != null) {
            tagManager.shutdown();
        }

        if (databaseManager != null) {
            databaseManager.close();
        }
        getLogger().info("FotiaTags has been disabled!");
    }

    private void initDatabase() {
        String type = configManager.getConfig().getString("database.type", "sqlite").toLowerCase();

        if (type.equals("mysql")) {
            String host = configManager.getConfig().getString("database.mysql.host", "localhost");
            int port = configManager.getConfig().getInt("database.mysql.port", 3306);
            String database = configManager.getConfig().getString("database.mysql.database", "fotiatags");
            String username = configManager.getConfig().getString("database.mysql.username", "root");
            String password = configManager.getConfig().getString("database.mysql.password", "");

            this.databaseManager = new MySQLManager(this, host, port, database, username, password);
        } else {
            this.databaseManager = new SQLiteManager(this);
        }

        this.databaseManager.initialize();
    }

    public void reload() {
        futureMenus.close();
        futureMenus = gg.fotia.tags.gui.TagMenuBridge.NONE;
        configManager.loadConfigs();
        messageManager.reload();
        paymentManager.reload();
        customTagManager.reload();
        gradientMenuManager.reload();
        particleManager.reload();
        tagManager.loadTags();
        gradientManager.reload();
        playerDisplayManager.reload();
        menuManager.loadMenus();
        tagEditorManager.reload();
        playerTagAdminManager.reload();
        if (targetTagService != null) targetTagService.reload();
        loadFutureMenus();
    }

    /** 获取通用目标玩家称号查询服务，仅在 PlaceholderAPI 启用时存在。 */
    public TargetTagService getTargetTagService() {
        return targetTagService;
    }

    private void loadFutureMenus() {
        try {
            var settings = gg.fotia.tags.gui.TagMenuSettings.load(this);
            if (Bukkit.getPluginManager().isPluginEnabled("FutureUI"))
                futureMenus = new gg.fotia.tags.gui.futureui.FutureTagMenu(this, settings);
        } catch (RuntimeException | LinkageError error) {
            getLogger().warning("FutureUI 称号菜单不可用: " + error.getMessage());
        }
    }

    public gg.fotia.tags.gui.TagMenuBridge getFutureMenus() { return futureMenus; }

    public boolean openVisionMenu(org.bukkit.entity.Player player, String screen, String... arguments) {
        return getServer().getPluginManager().isPluginEnabled("FotiaVision")
                && gg.fotia.vision.api.FotiaVisionMenus.tryOpen(this, player, screen, arguments);
    }

    public boolean openExternalMenu(org.bukkit.entity.Player player, String screen, int page, String target) {
        return openVisionMenu(player, screen, Integer.toString(page), target)
                || futureMenus.open(player, screen, page, target);
    }

    public static FotiaTags getInstance() {
        return instance;
    }

    public ConfigManager getConfigManager() {
        return configManager;
    }

    public MessageManager getMessageManager() {
        return messageManager;
    }

    public DatabaseManager getDatabaseManager() {
        return databaseManager;
    }

    public TagManager getTagManager() {
        return tagManager;
    }

    public GradientManager getGradientManager() {
        return gradientManager;
    }

    public GradientMenuManager getGradientMenuManager() {
        return gradientMenuManager;
    }

    public PlayerDisplayManager getPlayerDisplayManager() {
        return playerDisplayManager;
    }

    public PaymentManager getPaymentManager() {
        return paymentManager;
    }

    public CustomTagManager getCustomTagManager() {
        return customTagManager;
    }

    public ParticleManager getParticleManager() {
        return particleManager;
    }

    public MenuManager getMenuManager() {
        return menuManager;
    }

    public TagEditorManager getTagEditorManager() {
        return tagEditorManager;
    }

    public PlayerTagAdminManager getPlayerTagAdminManager() {
        return playerTagAdminManager;
    }
}
